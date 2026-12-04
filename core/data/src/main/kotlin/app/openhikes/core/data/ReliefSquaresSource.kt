package app.openhikes.core.data

import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.elevation.ElevationSquareFile
import app.openhikes.core.model.ElevationSquare
import app.openhikes.core.model.ElevationSquarePosts
import app.openhikes.core.model.ReliefHeights
import app.openhikes.core.model.TileAddress
import app.openhikes.core.network.ElevationSquareDataSource
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

/**
 * Outcome of resolving a map tile's sampled terrain [ReliefHeights].
 */
sealed interface ReliefHeightsAnswer {
    /** Every elevation square under the tile resolved cleanly. */
    data class Heights(val heights: ReliefHeights) : ReliefHeightsAnswer

    /** Tile is wider than [ReliefHeights.MINIMUM_ZOOM] and intentionally drawn without relief. */
    data object Unshaded : ReliefHeightsAnswer

    /**
     * At least one elevation square under the tile could not be loaded. [partial] carries relief
     * sampled from the squares that were available (`null` if none were available) so tiles along
     * downloaded-country borders still render provisional relief offline.
     */
    data class Unavailable(val partial: ReliefHeights?) : ReliefHeightsAnswer
}

/**
 * Offline-first provider of sampled [ReliefHeights] for OpenHikes Terrain map tiles.
 *
 * Reads installed offline country elevation archives first, then local disk cache, then coalesced
 * remote fetches when network access is permitted, keeping decoded squares and sampled tile grids
 * in bounded LRU caches shared by relief shading, contour lines, and contour elevation figures.
 */
interface ReliefSquaresSource {
    suspend fun heights(tile: TileAddress, allowNetwork: Boolean): ReliefHeightsAnswer

    suspend fun heldHeights(tile: TileAddress): ReliefHeightsAnswer

    suspend fun holdsSquares(tile: TileAddress): Boolean

    companion object {
        const val KEPT_SQUARES = 32
        const val KEPT_TILE_HEIGHTS = 24

        fun shades(tile: TileAddress): Boolean = tile.isValid && tile.z >= ReliefHeights.MINIMUM_ZOOM
    }
}

@Singleton
internal class DefaultReliefSquaresSource @Inject constructor(
    private val downloadedSquares: DownloadedElevationSquares,
    private val remoteDataSource: ElevationSquareDataSource,
    private val offlineTileArchives: OfflineTileArchiveSource,
    private val launchConfigHolder: LaunchConfigHolder,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher,
    @ApplicationScope private val applicationScope: CoroutineScope
) : ReliefSquaresSource {
    private val cacheLock = Any()
    private var cachedArchiveRevision = -1L
    private val keptSquares = object : LinkedHashMap<ElevationSquare, SquareEntry>(
        ReliefSquaresSource.KEPT_SQUARES + 1,
        CACHE_LOAD_FACTOR,
        true
    ) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<ElevationSquare, SquareEntry>?): Boolean =
            size > ReliefSquaresSource.KEPT_SQUARES
    }
    private val keptTiles = object : LinkedHashMap<TileAddress, ReliefHeightsAnswer.Heights>(
        ReliefSquaresSource.KEPT_TILE_HEIGHTS + 1,
        CACHE_LOAD_FACTOR,
        true
    ) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<TileAddress, ReliefHeightsAnswer.Heights>?
        ): Boolean = size > ReliefSquaresSource.KEPT_TILE_HEIGHTS
    }
    private val inFlightSquares = ConcurrentHashMap<ElevationSquare, Deferred<SquareFetchResult>>()

    override suspend fun heights(tile: TileAddress, allowNetwork: Boolean): ReliefHeightsAnswer {
        val result = if (!ReliefSquaresSource.shades(tile)) {
            ReliefHeightsAnswer.Unshaded
        } else {
            syncArchiveRevision()
            cachedWholeTile(tile) ?: loadHeightsUncached(tile, allowNetwork)
        }
        return result
    }

    override suspend fun heldHeights(tile: TileAddress): ReliefHeightsAnswer {
        val result = if (!ReliefSquaresSource.shades(tile)) {
            ReliefHeightsAnswer.Unshaded
        } else {
            syncArchiveRevision()
            cachedWholeTile(tile) ?: run {
                val needed = ReliefHeights.squaresUnder(tile)
                sampleAndCache(tile, needed, readHeldSquares(needed))
            }
        }
        return result
    }

    private suspend fun loadHeightsUncached(tile: TileAddress, allowNetwork: Boolean): ReliefHeightsAnswer {
        val needed = ReliefHeights.squaresUnder(tile)
        val read = LinkedHashMap<ElevationSquare, ElevationSquarePosts?>(needed.size)
        read.putAll(readHeldSquares(needed))
        val missing = needed.filter { it !in read }
        val networkPermitted = allowNetwork && !launchConfigHolder.current.value.isUiTesting
        if (missing.isNotEmpty() && networkPermitted) {
            val fetched = coroutineScope {
                missing.map { square -> async { square to fetchSquareCoalesced(square) } }.awaitAll()
            }
            for ((square, outcome) in fetched) {
                if (outcome is SquareFetchResult.Available) {
                    read[square] = outcome.file
                }
            }
        }
        return sampleAndCache(tile, needed, read)
    }

    override suspend fun holdsSquares(tile: TileAddress): Boolean {
        if (!ReliefSquaresSource.shades(tile)) return false
        syncArchiveRevision()
        val needed = ReliefHeights.squaresUnder(tile)
        return readHeldSquares(needed).size == needed.size
    }

    private suspend fun readHeldSquares(squares: List<ElevationSquare>): Map<ElevationSquare, ElevationSquarePosts?> {
        val found = LinkedHashMap<ElevationSquare, ElevationSquarePosts?>(squares.size)
        synchronized(cacheLock) {
            for (square in squares) {
                keptSquares[square]?.let { entry -> found[square] = entry.file }
            }
        }
        val missingAfterMemory = squares.filter { it !in found }
        if (missingAfterMemory.isEmpty()) return found

        val downloadedRaw = withContext(ioDispatcher) { downloadedSquares.elevationSquares(missingAfterMemory) }
        val newlyLoaded = LinkedHashMap<ElevationSquare, ElevationSquareFile?>()
        for ((square, bytes) in downloadedRaw) {
            ElevationSquareLibrary.decodeValidated(bytes, square)?.let { file ->
                found[square] = file
                newlyLoaded[square] = file
            }
        }
        val missingAfterDownload = missingAfterMemory.filter { it !in found }
        if (missingAfterDownload.isNotEmpty()) {
            val diskCached = remoteDataSource.readCachedSquares(missingAfterDownload)
            for ((square, file) in diskCached) {
                found[square] = file
                newlyLoaded[square] = file
            }
        }
        if (newlyLoaded.isNotEmpty()) {
            synchronized(cacheLock) {
                for ((square, file) in newlyLoaded) {
                    keptSquares[square] = SquareEntry(file)
                }
            }
        }
        return found
    }

    private suspend fun fetchSquareCoalesced(square: ElevationSquare): SquareFetchResult {
        val existing = inFlightSquares[square]
        val active = if (existing != null) {
            existing
        } else {
            val created = applicationScope.async(ioDispatcher, start = CoroutineStart.LAZY) {
                val loaded = remoteDataSource.fetchAvailableSquares(listOf(square))
                if (square in loaded) {
                    val file = loaded[square]
                    synchronized(cacheLock) {
                        keptSquares[square] = SquareEntry(file)
                    }
                    SquareFetchResult.Available(file)
                } else {
                    SquareFetchResult.Unavailable
                }
            }
            val winner = inFlightSquares.putIfAbsent(square, created)
            if (winner != null) {
                created.cancel()
                winner
            } else {
                created.invokeOnCompletion { inFlightSquares.remove(square, created) }
                created.start()
                created
            }
        }
        return active.await()
    }

    private suspend fun sampleAndCache(
        tile: TileAddress,
        needed: List<ElevationSquare>,
        read: Map<ElevationSquare, ElevationSquarePosts?>
    ): ReliefHeightsAnswer = withContext(defaultDispatcher) {
        if (read.size == needed.size) {
            val whole = ReliefHeights.sample(tile = tile, squares = read, leavingMissingUnknown = false)
            if (whole != null) {
                val answer = ReliefHeightsAnswer.Heights(whole)
                synchronized(cacheLock) { keptTiles[tile] = answer }
                answer
            } else {
                ReliefHeightsAnswer.Unavailable(partial = null)
            }
        } else if (read.isEmpty()) {
            ReliefHeightsAnswer.Unavailable(partial = null)
        } else {
            val partial = ReliefHeights.sample(tile = tile, squares = read, leavingMissingUnknown = true)
            ReliefHeightsAnswer.Unavailable(partial = partial)
        }
    }

    private fun syncArchiveRevision() {
        val currentRevision = offlineTileArchives.archiveRevision.value
        synchronized(cacheLock) {
            if (cachedArchiveRevision != currentRevision) {
                cachedArchiveRevision = currentRevision
                keptSquares.clear()
                keptTiles.clear()
            }
        }
    }

    private fun cachedWholeTile(tile: TileAddress): ReliefHeightsAnswer.Heights? = synchronized(cacheLock) {
        keptTiles[tile]
    }

    private data class SquareEntry(val file: ElevationSquareFile?)

    private sealed interface SquareFetchResult {
        data class Available(val file: ElevationSquareFile?) : SquareFetchResult

        data object Unavailable : SquareFetchResult
    }

    private companion object {
        const val CACHE_LOAD_FACTOR = 0.75f
    }
}
