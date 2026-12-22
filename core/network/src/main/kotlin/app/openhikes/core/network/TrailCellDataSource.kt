package app.openhikes.core.network

import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.community.TrailCellFile
import app.openhikes.core.model.CuratedTrailOutage
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.model.TrailCell
import app.openhikes.core.model.TrailCellGrid
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

/**
 * Batch answer from reading pre-built `OHTC` v1 curated OSM hiking trail cells.
 */
sealed interface TrailCellsBatchAnswer {
    /**
     * Every requested cell resolved cleanly (missing tiles on the server are [TrailCellFile.EMPTY]).
     */
    data class Complete(val cells: Map<TrailCell, TrailCellFile>) : TrailCellsBatchAnswer

    /**
     * Some requested cells resolved and were cached, while at least one could not be fetched.
     */
    data class Partial(val cells: Map<TrailCell, TrailCellFile>, val outage: CuratedTrailOutage) : TrailCellsBatchAnswer

    data object Uncovered : TrailCellsBatchAnswer

    data class Unreachable(val outage: CuratedTrailOutage) : TrailCellsBatchAnswer
}

/**
 * Fetches and caches pre-built `OHTC` v1 curated trail squares (`trails-<build>/11/<col>/<row>.bin`)
 * from `tiles.openhikes.app`.
 */
interface TrailCellDataSource {
    suspend fun readCachedCells(cells: List<TrailCell>): Map<TrailCell, TrailCellFile>

    suspend fun readCells(cells: List<TrailCell>): TrailCellsBatchAnswer
}

/**
 * Reads cells from its disk cache, then from the network, sharing one download of a cell between
 * every reader that asks for it meanwhile.
 *
 * The shared download runs in [applicationScope], not in any reader, so cancelling a reader (the
 * hiker pans away, a screen closes) never stops it, and it writes the cell to the disk cache
 * itself before it completes, once the cell decodes. A cell therefore stays in flight until it is
 * on disk: a reader that comes after the only waiting reader was cancelled finds the cell on disk
 * instead of downloading it again. A reader that missed the disk just before the write and the
 * shared download just after it ended starts a new one, which reads the disk again before it asks
 * the network. Readers never write, so no cell is written twice. The cache is trimmed once per
 * batch of cells, after the batch's downloads end, not once per cell.
 *
 * Hilt uses the secondary constructor; tests pass the primary one a [CacheDisk] that counts what
 * the cache's sweep and trim do on disk.
 */
@Singleton
@Suppress("LongParameterList", "TooManyFunctions")
internal class HttpTrailCellDataSource(
    httpClient: OkHttpClient,
    archivesManager: VectorTileArchivesManager,
    tileNetworkPolicy: TileNetworkPolicy,
    private val clock: OpenHikesClock,
    cacheDir: File,
    private val ioDispatcher: CoroutineDispatcher,
    private val applicationScope: CoroutineScope,
    cacheDisk: CacheDisk
) : TrailCellDataSource {
    @Inject constructor(
        @TileOkHttpClient httpClient: OkHttpClient,
        archivesManager: VectorTileArchivesManager,
        tileNetworkPolicy: TileNetworkPolicy,
        clock: OpenHikesClock,
        @TrailCellsDir cacheDir: File,
        @IoDispatcher ioDispatcher: CoroutineDispatcher,
        @ApplicationScope applicationScope: CoroutineScope
    ) : this(
        httpClient = httpClient,
        archivesManager = archivesManager,
        tileNetworkPolicy = tileNetworkPolicy,
        clock = clock,
        cacheDir = cacheDir,
        ioDispatcher = ioDispatcher,
        applicationScope = applicationScope,
        cacheDisk = SystemCacheDisk
    )

    private val inFlight = ConcurrentHashMap<TrailCell, Deferred<SquareAnswer<TrailCellFile>>>()
    private val server = SquareArchiveServer(httpClient, archivesManager, tileNetworkPolicy, clock)
    private val directory = CacheDirectory(cacheDir, FILE_EXTENSION, clock, disk = cacheDisk)

    override suspend fun readCachedCells(cells: List<TrailCell>): Map<TrailCell, TrailCellFile> =
        withContext(ioDispatcher) {
            val unique = cells.distinct()
            val found = LinkedHashMap<TrailCell, TrailCellFile>()
            for (cell in unique) {
                readCachedCell(cell)?.let { found[cell] = it }
            }
            found
        }

    override suspend fun readCells(cells: List<TrailCell>): TrailCellsBatchAnswer {
        val unique = cells.distinct()
        if (unique.isEmpty()) return TrailCellsBatchAnswer.Complete(emptyMap())
        val cached = readCachedCells(unique)
        val missing = unique.filter { it !in cached }
        return if (missing.isEmpty()) TrailCellsBatchAnswer.Complete(cached) else batchAnswer(cached, ask(missing))
    }

    /** What became of each of [missing], none of them asked for when no request may be sent now. */
    private suspend fun ask(missing: List<TrailCell>): Map<TrailCell, SquareAnswer<TrailCellFile>> {
        val refusal = server.refusal(TileNetworkPurpose.INTERACTIVE) { it.trails?.archiveUrl }
        if (refusal != null) return missing.associateWith { refusal }
        val fetches = missing.associateWith(::sharedFetch)
        trimOnceSettled(fetches.values)
        return fetches.mapValues { (_, fetch) -> fetch.await() }
    }

    /** The shared fetch of [cell], joined or started; it runs whether or not anyone awaits it. */
    private fun sharedFetch(cell: TrailCell): Deferred<SquareAnswer<TrailCellFile>> =
        inFlight.joinOrStartSharedFetch(cell) {
            applicationScope.async(ioDispatcher, start = CoroutineStart.LAZY) {
                fetchAndKeepCell(cell)
            }
        }

    /**
     * Trims the disk cache once a batch's [fetches] have all ended, in [applicationScope], so the
     * trim happens whether or not the batch's reader is still waiting. A batch of cells is written
     * by many shared fetches at once; trimming once per batch, not once per cell, lists the
     * directory once for them all. Every cell a fetch writes is therefore followed by the trim of
     * each batch that waits on that fetch; a trim that finds the cache within its limit only lists
     * it.
     */
    private fun trimOnceSettled(fetches: Collection<Deferred<*>>) {
        applicationScope.launch(ioDispatcher) {
            fetches.forEach { it.join() }
            directory.trim(MAX_CACHED_FILES)
        }
    }

    /**
     * The body of one shared fetch, on [ioDispatcher] in [applicationScope]. It looks at the disk
     * first, for a cell written by a fetch that ended after this fetch's reader missed the disk;
     * then downloads the cell and, before it completes, writes it to the disk cache if it decodes;
     * the batch's [trimOnceSettled] trims the cache after it. Nothing is written once the data
     * source's scope is cancelled; a write already under way is not interrupted, and lands whole
     * through a temporary file renamed into place, so no reader ever opens half a cell.
     */
    private suspend fun fetchAndKeepCell(cell: TrailCell): SquareAnswer<TrailCellFile> =
        readCachedCell(cell)?.let { SquareAnswer.Found(it) } ?: server.square(
            format = FORMAT,
            purpose = TileNetworkPurpose.INTERACTIVE,
            keep = { bytes -> keep(TrailCellGrid.recordName(cell), bytes) }
        ) { source -> source.trails?.squareTileUrl(cell) }

    private fun keep(cellName: String, bytes: ByteArray) {
        if (TrailCellGrid.cellNamed(cellName) != null) directory.write(cellName, bytes)
    }

    /**
     * [cached] with every cell of [answers] that was read, which its fetch has already written to the
     * disk cache: [TrailCellsBatchAnswer.Complete] when every one of them was, or else the first
     * outage met, with whatever cells did come.
     */
    private fun batchAnswer(
        cached: Map<TrailCell, TrailCellFile>,
        answers: Map<TrailCell, SquareAnswer<TrailCellFile>>
    ): TrailCellsBatchAnswer {
        val result = LinkedHashMap(cached)
        var firstOutage: CuratedTrailOutage? = null
        for ((cell, answer) in answers) {
            val outage = when (answer) {
                is SquareAnswer.Found -> {
                    result[cell] = answer.square
                    null
                }
                is SquareAnswer.Failed -> answer.outage.toCuratedTrailOutage()
                SquareAnswer.Uncovered -> CuratedTrailOutage.UNAVAILABLE
            }
            if (firstOutage == null) firstOutage = outage
        }
        return when {
            firstOutage == null -> TrailCellsBatchAnswer.Complete(result)
            result.isNotEmpty() -> TrailCellsBatchAnswer.Partial(result, firstOutage)
            answers.values.any { it == SquareAnswer.Uncovered } -> TrailCellsBatchAnswer.Uncovered
            else -> TrailCellsBatchAnswer.Unreachable(firstOutage)
        }
    }

    private fun SquareOutage.toCuratedTrailOutage(): CuratedTrailOutage = when (this) {
        SquareOutage.OFFLINE -> CuratedTrailOutage.OFFLINE
        SquareOutage.RATE_LIMITED -> CuratedTrailOutage.RATE_LIMITED
        SquareOutage.UNAVAILABLE -> CuratedTrailOutage.UNAVAILABLE
    }

    private fun readCachedCell(cell: TrailCell): TrailCellFile? {
        directory.open()
        val file = directory.file(TrailCellGrid.recordName(cell)).takeIf { it.isFile }
        val age = file?.let { clock.nowEpochMillis() - it.lastModified() }
        val bytes = if (file != null && age != null && age in 0L..CACHE_LIFETIME_MILLIS) {
            runCatching { file.readBytes() }.getOrNull()
        } else {
            null
        }
        return when {
            bytes == null -> null
            bytes.isEmpty() -> TrailCellFile.EMPTY
            else -> runCatching { TrailCellFile.decode(bytes) }.getOrNull()
        }
    }

    companion object {
        const val CACHE_DIR_NAME = "trail_cells"
        const val MAX_CACHED_FILES = 512
        private const val FILE_EXTENSION = ".ohtc"
        private const val CACHE_LIFETIME_MILLIS = 30L * 24L * 60L * 60L * 1000L
        private val FORMAT =
            SquareFormat(empty = TrailCellFile.EMPTY, emptyBytes = ByteArray(0), decode = TrailCellFile::decode)
    }
}
