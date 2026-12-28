package app.openhikes.core.network

import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.places.PlaceSquareFile
import app.openhikes.core.model.NearestTrailPoints
import app.openhikes.core.model.PlaceSearchArea
import app.openhikes.core.model.PlaceSearchBox
import app.openhikes.core.model.PlaceSearchOutage
import app.openhikes.core.model.PlaceSquare
import app.openhikes.core.model.PlaceSquareGrid
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.model.TrailPointQuery
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

/**
 * Result of reading pre-built `OHPS` v2 OpenStreetMap place squares for a search region.
 */
sealed interface PlaceSquaresAnswer {
    /** A search may succeed entirely or partly from stored squares, without an outage. */
    data class Places(val places: List<TrailPoint>, val cachedIds: Set<String> = emptySet()) : PlaceSquaresAnswer

    data object Uncovered : PlaceSquaresAnswer

    data class Unreachable(val outage: PlaceSearchOutage) : PlaceSquaresAnswer
}

/**
 * Reads pre-built `OHPS` v2 places squares from a downloaded offline area first, then from its disk
 * cache, then fetches and caches them (`places-<build>/9/<col>/<row>.bin`) from `tiles.openhikes.app`.
 */
interface PlaceSquareDataSource {
    suspend fun placesInBoxes(boxes: List<PlaceSearchBox>, symbols: Set<TrailPlaceSymbol>): PlaceSquaresAnswer

    /**
     * The places of [symbols] within [area] that a downloaded area's squares or the kept squares
     * hold, nearest its center and at most [limit], with no request; see `CachedPlaceStandIn`.
     */
    suspend fun cachedPlacesNear(area: PlaceSearchArea, symbols: Set<TrailPlaceSymbol>, limit: Int): List<TrailPoint>
}

@Singleton
@Suppress("LongParameterList")
internal class HttpPlaceSquareDataSource @Inject constructor(
    @TileOkHttpClient httpClient: OkHttpClient,
    archivesManager: VectorTileArchivesManager,
    tileNetworkPolicy: TileNetworkPolicy,
    private val clock: OpenHikesClock,
    @PlaceSquaresDir cacheDir: File,
    private val downloadedSquares: DownloadedPlaceSquares,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    @ApplicationScope private val applicationScope: CoroutineScope
) : PlaceSquareDataSource {
    private val inFlight = ConcurrentHashMap<PlaceSquare, Deferred<SquareAnswer<PlaceSquareFile>>>()
    private val server = SquareArchiveServer(httpClient, archivesManager, tileNetworkPolicy, clock)
    private val directory = CacheDirectory(cacheDir, FILE_EXTENSION, clock)

    override suspend fun placesInBoxes(
        boxes: List<PlaceSearchBox>,
        symbols: Set<TrailPlaceSymbol>
    ): PlaceSquaresAnswer {
        val squares = boxes.flatMap(PlaceSquareGrid::squaresCovering).distinct()
        val searchable = squares.isNotEmpty() && squares.size <= TrailPointQuery.MAXIMUM_SQUARES_PER_SEARCH
        val downloaded = if (searchable) readDownloadedSquares(squares) else emptyMap()
        val decoded = SearchSquares(downloaded.values)
        val remaining = squares.filter { it !in downloaded }
        var failure: PlaceSquaresAnswer? = if (searchable) null else PlaceSquaresAnswer.Uncovered
        var index = 0
        while (failure == null && index < remaining.size) {
            when (val result = readSquare(remaining[index])) {
                is SquareAnswer.Found -> decoded.add(result)
                SquareAnswer.Uncovered -> failure = PlaceSquaresAnswer.Uncovered
                is SquareAnswer.Failed ->
                    failure = PlaceSquaresAnswer.Unreachable(result.outage.toPlaceSearchOutage())
            }
            index += 1
        }
        return failure ?: decoded.answer(boxes, symbols)
    }

    override suspend fun cachedPlacesNear(
        area: PlaceSearchArea,
        symbols: Set<TrailPlaceSymbol>,
        limit: Int
    ): List<TrailPoint> = withContext(ioDispatcher) {
        val boxes = TrailPointQuery.searchBoxes(area)
        val squares = boxes.flatMap(PlaceSquareGrid::squaresCovering).distinct()
        val searchable = squares.isNotEmpty() && squares.size <= TrailPointQuery.MAXIMUM_SQUARES_PER_SEARCH
        if (!searchable || limit <= 0 || symbols.isEmpty()) return@withContext emptyList()
        val downloaded = readDownloadedSquares(squares)
        val nearest = NearestTrailPoints(area.center, limit)
        val seen = HashSet<String>()
        for (square in squares) {
            // A changed filter cancels the search that asked; stop between squares rather than
            // decoding the rest of a dense area for an answer nobody will draw.
            ensureActive()
            val file = downloaded[square] ?: readCachedSquare(PlaceSquareGrid.recordName(square)) ?: continue
            PlaceSquareFile.offerNearest(file, symbols, seen, nearest) { pin, ground ->
                val overlapsBox = boxes.any { box -> box.overlaps(ground) }
                if (area.bounds != null) overlapsBox else area.contains(pin) && overlapsBox
            }
        }
        nearest.nearestFirst()
    }

    /**
     * The squares a downloaded area holds, decoded; a square whose bytes this build cannot read is
     * left to the cache and the server as if no download held it.
     */
    private suspend fun readDownloadedSquares(squares: List<PlaceSquare>): Map<PlaceSquare, PlaceSquareFile> =
        withContext(ioDispatcher) {
            // Inflating up to a search's worth of whole squares is no work for the caller's thread,
            // which may be Main, so decoding stays here with the read, as the cache and server paths do.
            val raw = downloadedSquares.placeSquares(squares)
            val decoded = LinkedHashMap<PlaceSquare, PlaceSquareFile>(raw.size)
            for ((square, bytes) in raw) {
                runCatching { PlaceSquareFile.decode(bytes) }.getOrNull()?.let { decoded[square] = it }
            }
            decoded
        }

    private suspend fun readSquare(square: PlaceSquare): SquareAnswer<PlaceSquareFile> =
        inFlight.joinOrStartSharedFetch(square) {
            applicationScope.async(ioDispatcher, start = CoroutineStart.LAZY) {
                loadOrFetchSquare(square)
            }
        }.await()

    private suspend fun loadOrFetchSquare(square: PlaceSquare): SquareAnswer<PlaceSquareFile> {
        val name = PlaceSquareGrid.recordName(square)
        readCachedSquare(name)?.let { return SquareAnswer.Found(it, fromCache = true) }
        return server.square(
            format = FORMAT,
            purpose = TileNetworkPurpose.INTERACTIVE,
            keep = { fetched -> writeCachedFile(name, fetched) }
        ) { source -> source.places?.squareTileUrl(square) }
    }

    private fun readCachedSquare(squareName: String): PlaceSquareFile? = readCachedBytes(squareName)?.let(FORMAT::read)

    private fun readCachedBytes(squareName: String): ByteArray? {
        directory.open()
        val file = safeSquareFile(squareName)?.takeIf { it.isFile }
        val fresh = file?.takeIf { (clock.nowEpochMillis() - it.lastModified()) in 0L..CACHE_LIFETIME_MILLIS }
        return fresh?.let { runCatching { it.readBytes() }.getOrNull() }
    }

    private fun writeCachedFile(squareName: String, bytes: ByteArray) {
        if (safeSquareFile(squareName) == null) return
        directory.write(squareName, bytes)
        directory.trim(MAX_CACHED_FILES)
    }

    private fun safeSquareFile(squareName: String): File? {
        if (PlaceSquareGrid.squareNamed(squareName) == null) return null
        return directory.file(squareName)
    }

    private fun SquareOutage.toPlaceSearchOutage(): PlaceSearchOutage = when (this) {
        SquareOutage.OFFLINE -> PlaceSearchOutage.OFFLINE
        SquareOutage.DATA_SAVER -> PlaceSearchOutage.DATA_SAVER
        SquareOutage.RATE_LIMITED -> PlaceSearchOutage.RATE_LIMITED
        SquareOutage.UNAVAILABLE -> PlaceSearchOutage.UNAVAILABLE
    }

    companion object {
        const val CACHE_DIR_NAME = "place_squares"
        private const val FILE_EXTENSION = ".ohps"
        private const val MAX_CACHED_FILES = 100
        private const val CACHE_LIFETIME_MILLIS = 30L * 24L * 60L * 60L * 1000L
        private val FORMAT = SquareFormat(empty = PlaceSquareFile(emptyList()), decode = PlaceSquareFile::decode)
    }
}

/** A single ask can straddle a downloaded area, disk cache and a newly fetched square. */
private class SearchSquares(downloaded: Collection<PlaceSquareFile>) {
    private val stored = downloaded.toMutableList()
    private val fetched = mutableListOf<PlaceSquareFile>()

    fun add(answer: SquareAnswer.Found<PlaceSquareFile>) {
        if (answer.fromCache) stored.add(answer.square) else fetched.add(answer.square)
    }

    fun answer(boxes: List<PlaceSearchBox>, symbols: Set<TrailPlaceSymbol>): PlaceSquaresAnswer.Places {
        fun extract(files: List<PlaceSquareFile>) = PlaceSquareFile.extractPlaces(files, symbols) { _, ground ->
            boxes.any { box -> box.overlaps(ground) }
        }

        // An element can cross a square boundary. Prefer its fetched copy regardless of square order.
        val fresh = extract(fetched)
        if (stored.isEmpty()) return PlaceSquaresAnswer.Places(fresh)
        val fetchedIds = fresh.mapTo(mutableSetOf()) { it.id }
        val cached = extract(stored).filterNot { it.id in fetchedIds }
        return PlaceSquaresAnswer.Places(fresh + cached, cached.mapTo(mutableSetOf()) { it.id })
    }
}
