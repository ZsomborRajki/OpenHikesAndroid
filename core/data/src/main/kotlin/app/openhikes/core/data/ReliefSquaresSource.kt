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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.emptyFlow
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
     * downloaded-country borders still render provisional relief offline. [pausedForMillis] is how
     * long the server was still to be left alone, when that is why it was not asked for the rest.
     */
    data class Unavailable(val partial: ReliefHeights?, val pausedForMillis: Long? = null) : ReliefHeightsAnswer
}

/**
 * Offline-first provider of sampled [ReliefHeights] for OpenHikes Terrain map tiles.
 *
 * Reads installed offline country elevation archives first, then local disk cache, then coalesced
 * remote fetches when network access is permitted, keeping decoded squares and sampled tile grids
 * in bounded LRU caches shared by relief shading, contour lines, and contour elevation figures.
 */
interface ReliefSquaresSource {
    /** Emits elevation squares as remote fetches succeed so incomplete contour tiles can invalidate immediately. */
    val availableSquares: Flow<Set<ElevationSquare>>
        get() = emptyFlow()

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
    private val inFlightSquares = ConcurrentHashMap<InFlightSquareKey, Deferred<SquareFetchResult>>()
    private val _availableSquares = MutableSharedFlow<Set<ElevationSquare>>(
        extraBufferCapacity = AVAILABLE_SQUARES_BUFFER
    )
    override val availableSquares: Flow<Set<ElevationSquare>> = _availableSquares.asSharedFlow()

    override suspend fun heights(tile: TileAddress, allowNetwork: Boolean): ReliefHeightsAnswer =
        if (!ReliefSquaresSource.shades(tile)) {
            ReliefHeightsAnswer.Unshaded
        } else {
            val revision = syncArchiveRevision()
            cachedWholeTile(tile, revision) ?: loadHeightsUncached(tile, allowNetwork, revision)
        }

    override suspend fun heldHeights(tile: TileAddress): ReliefHeightsAnswer = if (!ReliefSquaresSource.shades(tile)) {
        ReliefHeightsAnswer.Unshaded
    } else {
        val revision = syncArchiveRevision()
        cachedWholeTile(tile, revision) ?: run {
            val needed = ReliefHeights.squaresUnder(tile)
            sampleAndCache(tile, needed, readHeldSquares(needed, revision), revision)
        }
    }

    private suspend fun loadHeightsUncached(
        tile: TileAddress,
        allowNetwork: Boolean,
        revision: Long
    ): ReliefHeightsAnswer {
        val needed = ReliefHeights.squaresUnder(tile)
        val read = LinkedHashMap<ElevationSquare, ElevationSquarePosts?>(needed.size)
        read.putAll(readHeldSquares(needed, revision))
        val missing = needed.filter { it !in read }
        val networkPermitted = allowNetwork && !launchConfigHolder.current.value.isUiTesting
        var pausedForMillis: Long? = null
        if (missing.isNotEmpty() && networkPermitted) {
            pausedForMillis = remoteDataSource.pauseRemainingMillis().takeIf { it > 0L }
            val fetched = coroutineScope {
                missing.map { square -> async { square to fetchSquareCoalesced(square, revision) } }.awaitAll()
            }
            for ((square, outcome) in fetched) {
                if (outcome is SquareFetchResult.Available) {
                    read[square] = outcome.file
                }
            }
        }
        val answer = sampleAndCache(tile, needed, read, revision)
        return if (answer is ReliefHeightsAnswer.Unavailable) {
            answer.copy(pausedForMillis = pausedForMillis)
        } else {
            answer
        }
    }

    override suspend fun holdsSquares(tile: TileAddress): Boolean {
        if (!ReliefSquaresSource.shades(tile)) return false
        val revision = syncArchiveRevision()
        val needed = ReliefHeights.squaresUnder(tile)
        return readHeldSquares(needed, revision).size == needed.size
    }

    private suspend fun readHeldSquares(
        squares: List<ElevationSquare>,
        revision: Long
    ): Map<ElevationSquare, ElevationSquarePosts?> {
        val found = LinkedHashMap<ElevationSquare, ElevationSquarePosts?>(squares.size)
        synchronized(cacheLock) {
            if (isCurrentRevisionLocked(revision)) {
                for (square in squares) {
                    keptSquares[square]?.let { entry -> found[square] = entry.file }
                }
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
                if (isCurrentRevisionLocked(revision)) {
                    for ((square, file) in newlyLoaded) {
                        keptSquares[square] = SquareEntry(file)
                    }
                }
            }
        }
        return found
    }

    private suspend fun fetchSquareCoalesced(square: ElevationSquare, revision: Long): SquareFetchResult {
        val key = InFlightSquareKey(square = square, revision = revision)
        val existing = inFlightSquares[key]
        val active = if (existing != null) {
            existing
        } else {
            val created = applicationScope.async(ioDispatcher, start = CoroutineStart.LAZY) {
                val loaded = remoteDataSource.fetchAvailableSquares(listOf(square))
                if (square in loaded) {
                    val file = loaded[square]
                    val cached = synchronized(cacheLock) {
                        if (isCurrentRevisionLocked(revision)) {
                            keptSquares[square] = SquareEntry(file)
                            true
                        } else {
                            false
                        }
                    }
                    if (cached) {
                        _availableSquares.tryEmit(setOf(square))
                    }
                    SquareFetchResult.Available(file)
                } else {
                    SquareFetchResult.Unavailable
                }
            }
            val winner = inFlightSquares.putIfAbsent(key, created)
            if (winner != null) {
                created.cancel()
                winner
            } else {
                created.invokeOnCompletion { inFlightSquares.remove(key, created) }
                created.start()
                created
            }
        }
        return active.await()
    }

    private suspend fun sampleAndCache(
        tile: TileAddress,
        needed: List<ElevationSquare>,
        read: Map<ElevationSquare, ElevationSquarePosts?>,
        revision: Long
    ): ReliefHeightsAnswer = withContext(defaultDispatcher) {
        if (read.size == needed.size) {
            val whole = ReliefHeights.sample(tile = tile, squares = read, leavingMissingUnknown = false)
            if (whole != null) {
                val answer = ReliefHeightsAnswer.Heights(whole)
                synchronized(cacheLock) {
                    if (isCurrentRevisionLocked(revision)) {
                        keptTiles[tile] = answer
                    }
                }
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

    private fun syncArchiveRevision(): Long {
        val currentRevision = offlineTileArchives.archiveRevision.value
        synchronized(cacheLock) {
            if (cachedArchiveRevision != currentRevision) {
                cachedArchiveRevision = currentRevision
                keptSquares.clear()
                keptTiles.clear()
            }
            return cachedArchiveRevision
        }
    }

    private fun cachedWholeTile(tile: TileAddress, revision: Long): ReliefHeightsAnswer.Heights? =
        synchronized(cacheLock) {
            if (isCurrentRevisionLocked(revision)) keptTiles[tile] else null
        }

    private fun isCurrentRevisionLocked(revision: Long): Boolean =
        cachedArchiveRevision == revision && offlineTileArchives.archiveRevision.value == revision

    private data class InFlightSquareKey(val square: ElevationSquare, val revision: Long)

    private data class SquareEntry(val file: ElevationSquareFile?)

    private sealed interface SquareFetchResult {
        data class Available(val file: ElevationSquareFile?) : SquareFetchResult

        data object Unavailable : SquareFetchResult
    }

    private companion object {
        const val CACHE_LOAD_FACTOR = 0.75f
        const val AVAILABLE_SQUARES_BUFFER = 64
    }
}
