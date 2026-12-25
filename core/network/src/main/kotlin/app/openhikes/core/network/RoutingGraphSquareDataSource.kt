package app.openhikes.core.network

import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.routing.TrailGraphSquareFile
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.model.TrailGraph
import app.openhikes.core.model.TrailGraphRegion
import app.openhikes.core.model.TrailGraphSquareGrid
import app.openhikes.core.model.TrailLegOutage
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

/**
 * Result of reading one z12 routing graph square from cache or `tiles.openhikes.app`.
 */
sealed interface RoutingSquareReadResult {
    data class Graph(val graph: TrailGraph) : RoutingSquareReadResult

    data class Failed(val outage: TrailLegOutage) : RoutingSquareReadResult
}

/**
 * Reads pre-built `OHGS` OSM routing squares from a downloaded offline area first, then from its
 * disk cache, then fetches and caches them (`routing-<build>/12/<x>/<y>.bin`) from
 * `tiles.openhikes.app` ([SquareArchiveServer]), with caller-independent coalescing of in-flight reads.
 */
interface RoutingGraphSquareDataSource {
    suspend fun readRegion(
        region: TrailGraphRegion,
        purpose: TileNetworkPurpose = TileNetworkPurpose.INTERACTIVE
    ): RoutingSquareReadResult

    /**
     * Reads [region] from a downloaded offline area or the on-disk square cache only, returning
     * `null` when neither holds it (or the cached copy expired) without issuing any network request.
     */
    suspend fun readCachedRegion(region: TrailGraphRegion): TrailGraph? = null
}

@Singleton
@Suppress("LongParameterList")
internal class HttpRoutingGraphSquareDataSource @Inject constructor(
    @TileOkHttpClient httpClient: OkHttpClient,
    archivesManager: VectorTileArchivesManager,
    private val tileNetworkPolicy: TileNetworkPolicy,
    private val clock: OpenHikesClock,
    @RoutingSquaresDir cacheDir: File,
    private val downloadedSquares: DownloadedTrailGraphSquares,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    @ApplicationScope private val applicationScope: CoroutineScope
) : RoutingGraphSquareDataSource {
    private val inFlight = ConcurrentHashMap<TrailGraphRegion, Deferred<RoutingSquareReadResult>>()
    private val server = SquareArchiveServer(httpClient, archivesManager, tileNetworkPolicy, clock)
    private val directory = CacheDirectory(cacheDir, FILE_EXTENSION, clock)

    override suspend fun readRegion(region: TrailGraphRegion, purpose: TileNetworkPurpose): RoutingSquareReadResult {
        if (region.zoom != TrailGraphSquareGrid.REGION_ZOOM) {
            return RoutingSquareReadResult.Graph(TrailGraph.Empty)
        }
        val held = withContext(ioDispatcher) {
            readDownloadedGraph(region) ?: readCachedGraph(TrailGraphSquareGrid.squareName(region), region)
        }
        return held?.let(RoutingSquareReadResult::Graph)
            ?: networkRefusal(purpose)
            ?: joinOrStartFetch(region, purpose).await()
    }

    /** What the network policy holds the server's square back for now, or `null` when it may be asked for. */
    private fun networkRefusal(purpose: TileNetworkPurpose): RoutingSquareReadResult.Failed? =
        tileNetworkPolicy.decide(purpose).denialReason
            ?.let { RoutingSquareReadResult.Failed(it.toSquareOutage().toTrailLegOutage()) }

    private fun joinOrStartFetch(
        region: TrailGraphRegion,
        purpose: TileNetworkPurpose
    ): Deferred<RoutingSquareReadResult> = inFlight.joinOrStartSharedFetch(region) {
        applicationScope.async(ioDispatcher, start = CoroutineStart.LAZY) {
            loadOrFetch(region, purpose)
        }
    }

    override suspend fun readCachedRegion(region: TrailGraphRegion): TrailGraph? = withContext(ioDispatcher) {
        if (region.zoom != TrailGraphSquareGrid.REGION_ZOOM) return@withContext null
        readDownloadedGraph(region) ?: readCachedGraph(TrailGraphSquareGrid.squareName(region), region)
    }

    /**
     * The region out of a downloaded area, or `null` where none holds it or its bytes are not a
     * square this build reads, which the cache and the server then answer as without a download.
     */
    private suspend fun readDownloadedGraph(region: TrailGraphRegion): TrailGraph? {
        val square = downloadedSquares.trailGraphSquare(region)?.let { bytes ->
            runCatching { TrailGraphSquareFile.decode(bytes) }.getOrNull()
        }
        return square?.toTrailGraphCrossing(region.toGeoBoundingBox())
    }

    private suspend fun loadOrFetch(region: TrailGraphRegion, purpose: TileNetworkPurpose): RoutingSquareReadResult {
        val squareName = TrailGraphSquareGrid.squareName(region)
        readCachedGraph(squareName, region)?.let { return RoutingSquareReadResult.Graph(it) }
        val answer = server.square(
            format = FORMAT,
            purpose = purpose,
            keep = { bytes -> writeCachedFile(squareName, bytes) }
        ) { source -> source.routing?.squareTileUrl(region) }
        return when (answer) {
            is SquareAnswer.Found ->
                RoutingSquareReadResult.Graph(answer.square.toTrailGraphCrossing(region.toGeoBoundingBox()))
            SquareAnswer.Uncovered -> RoutingSquareReadResult.Failed(TrailLegOutage.UNAVAILABLE)
            is SquareAnswer.Failed -> RoutingSquareReadResult.Failed(answer.outage.toTrailLegOutage())
        }
    }

    private fun SquareOutage.toTrailLegOutage(): TrailLegOutage = when (this) {
        SquareOutage.OFFLINE -> TrailLegOutage.OFFLINE
        SquareOutage.DATA_SAVER -> TrailLegOutage.DATA_SAVER
        SquareOutage.RATE_LIMITED -> TrailLegOutage.RATE_LIMITED
        SquareOutage.UNAVAILABLE -> TrailLegOutage.UNAVAILABLE
    }

    private fun readCachedGraph(squareName: String, region: TrailGraphRegion): TrailGraph? {
        directory.open()
        val file = safeSquareFile(squareName)?.takeIf { it.isFile }
        val ageMillis = file?.let { clock.nowEpochMillis() - it.lastModified() }
        val freshFile = if (file != null && ageMillis != null && ageMillis in 0L..CACHE_LIFETIME_MILLIS) {
            file
        } else {
            null
        }
        val square = freshFile?.let { f -> runCatching { f.readBytes() }.getOrNull() }?.let(FORMAT::read)
        return square?.toTrailGraphCrossing(region.toGeoBoundingBox())
    }

    private fun writeCachedFile(squareName: String, bytes: ByteArray) {
        if (safeSquareFile(squareName) == null) return
        directory.write(squareName, bytes)
        directory.trim(MAX_CACHED_FILES)
    }

    private fun safeSquareFile(squareName: String): File? {
        if (TrailGraphSquareGrid.regionFromSquareName(squareName) == null) return null
        return directory.file(squareName)
    }

    companion object {
        const val CACHE_DIR_NAME = "routing_graph_squares"
        private const val FILE_EXTENSION = ".ohgs"
        private const val MAX_CACHED_FILES = 32
        private const val CACHE_LIFETIME_MILLIS = 30L * 24L * 60L * 60L * 1000L
        private val FORMAT =
            SquareFormat(empty = TrailGraphSquareFile(emptyList()), decode = TrailGraphSquareFile::decode)
    }
}
