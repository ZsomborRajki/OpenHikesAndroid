package app.openhikes.core.network

import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.community.TrailCellFile
import app.openhikes.core.model.CuratedTrailOutage
import app.openhikes.core.model.RetryAfterParser
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.model.TrailCell
import app.openhikes.core.model.TrailCellGrid
import app.openhikes.core.model.TrailsArchiveSource
import app.openhikes.core.model.VectorTileSource
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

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
    private val httpClient: OkHttpClient,
    private val archivesManager: VectorTileArchivesManager,
    private val tileNetworkPolicy: TileNetworkPolicy,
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

    private val inFlight = ConcurrentHashMap<CellFetchKey, Deferred<CellAnswer>>()
    private val rateLimitedUntilEpochMillis = AtomicLong(0L)
    private val requestGate = Semaphore(CONCURRENT_REQUESTS)
    private val directory = CacheDirectory(cacheDir, FILE_EXTENSION, clock, disk = cacheDisk)

    /** Whether a cell was written since the last trim began; see [trimOnceSettled]. */
    private val untrimmedWrites = AtomicBoolean(false)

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
        val currentSource = archivesManager.activeSource.value
        val archive = currentSource?.trails
        val blockedOutage = currentBlockOutage()
        return when {
            missing.isEmpty() -> TrailCellsBatchAnswer.Complete(cached)
            archive == null -> if (cached.isNotEmpty()) {
                TrailCellsBatchAnswer.Partial(cached, CuratedTrailOutage.UNAVAILABLE)
            } else {
                TrailCellsBatchAnswer.Uncovered
            }
            blockedOutage != null -> if (cached.isNotEmpty()) {
                TrailCellsBatchAnswer.Partial(cached, blockedOutage)
            } else {
                TrailCellsBatchAnswer.Unreachable(blockedOutage)
            }
            else -> fetchBatchWithRetirementRetry(cached, missing, currentSource, archive)
        }
    }

    private suspend fun fetchBatchWithRetirementRetry(
        cached: Map<TrailCell, TrailCellFile>,
        missing: List<TrailCell>,
        currentSource: VectorTileSource,
        archive: TrailsArchiveSource
    ): TrailCellsBatchAnswer {
        val firstRound = fetchMissingFromArchive(missing, archive)
        if (!firstRound.values.any { it is CellAnswer.Retired }) {
            return batchAnswer(cached, missing, firstRound)
        }
        val moved = archivesManager.movedFrom(retiredSource = currentSource)
        val refreshed = if (moved) archivesManager.activeSource.value?.trails else null
        val blockedOutage = currentBlockOutage()
        return when {
            refreshed == null -> if (cached.isNotEmpty()) {
                TrailCellsBatchAnswer.Partial(cached, CuratedTrailOutage.UNAVAILABLE)
            } else {
                TrailCellsBatchAnswer.Uncovered
            }
            blockedOutage != null -> if (cached.isNotEmpty()) {
                TrailCellsBatchAnswer.Partial(cached, blockedOutage)
            } else {
                TrailCellsBatchAnswer.Unreachable(blockedOutage)
            }
            else -> batchAnswer(cached, missing, fetchMissingFromArchive(missing, refreshed))
        }
    }

    private suspend fun fetchMissingFromArchive(
        missing: List<TrailCell>,
        archive: TrailsArchiveSource
    ): Map<TrailCell, CellAnswer> {
        val fetches = missing.map { cell -> cell to sharedFetch(cell, archive) }
        trimOnceSettled(fetches.map { (_, fetch) -> fetch })
        return fetches.associate { (cell, fetch) -> cell to fetch.await() }
    }

    /** The shared fetch of [cell] from [archive], joined or started; it runs whether or not anyone awaits it. */
    private fun sharedFetch(cell: TrailCell, archive: TrailsArchiveSource): Deferred<CellAnswer> {
        currentBlockOutage()?.let { return CompletableDeferred(CellAnswer.Failed(it)) }
        val key = CellFetchKey(archiveName = archive.archiveName, cell = cell)
        return inFlight.joinOrStartSharedFetch(key) {
            applicationScope.async(ioDispatcher, start = CoroutineStart.LAZY) {
                fetchAndKeepCell(cell, archive)
            }
        }
    }

    /**
     * Trims the disk cache once a batch's [fetches] have all ended, in [applicationScope], so the
     * trim happens whether or not the batch's reader is still waiting. A batch of cells is written
     * by many shared fetches at once; trimming once per batch, not once per cell, lists the
     * directory once for them all. A trim runs only when a cell was written since the last trim
     * began: a cell writes before [untrimmedWrites] is set, and every trim clears it before it
     * lists the directory, so every written cell is in the listing of some trim after it.
     */
    private fun trimOnceSettled(fetches: List<Deferred<CellAnswer>>) {
        applicationScope.launch(ioDispatcher) {
            fetches.forEach { it.join() }
            if (untrimmedWrites.getAndSet(false)) directory.trim(MAX_CACHED_FILES)
        }
    }

    /**
     * The body of one shared fetch, on [ioDispatcher] in [applicationScope]. It looks at the disk
     * first, for a cell written by a fetch that ended after this fetch's reader missed the disk;
     * then downloads the cell and, before it completes, writes it to the disk cache if it decodes.
     * A cell that does not decode is never written. Nothing is written once the data source's
     * scope is cancelled; a write already under way is not interrupted, and lands whole through a
     * temporary file renamed into place, so no reader ever opens half a cell.
     */
    private suspend fun fetchAndKeepCell(cell: TrailCell, archive: TrailsArchiveSource): CellAnswer {
        readCachedCell(cell)?.let { return CellAnswer.Loaded(it) }
        val downloaded = requestGate.withPermit {
            currentBlockOutage()?.let { CellHttpAnswer.Failed(it) }
                ?: fetchCellHttp(archive.squareTileUrl(cell))
        }
        val name = TrailCellGrid.recordName(cell)
        return when (downloaded) {
            is CellHttpAnswer.Bytes -> runCatching { TrailCellFile.decode(downloaded.payload) }.getOrNull()
                ?.also { keep(name, downloaded.payload) }
                ?.let(CellAnswer::Loaded)
                ?: CellAnswer.Failed(CuratedTrailOutage.UNAVAILABLE)
            CellHttpAnswer.Empty -> CellAnswer.Loaded(TrailCellFile.EMPTY).also { keep(name, ByteArray(0)) }
            CellHttpAnswer.Retired -> CellAnswer.Retired
            is CellHttpAnswer.Failed -> CellAnswer.Failed(downloaded.outage)
        }
    }

    /** Writes the cell; the batch's [trimOnceSettled] trims the cache after it. */
    private suspend fun keep(cellName: String, bytes: ByteArray) {
        currentCoroutineContext().ensureActive()
        if (TrailCellGrid.cellNamed(cellName) == null) return
        if (directory.write(cellName, bytes)) untrimmedWrites.set(true)
    }

    /**
     * [cached] with every cell of [missing] its fetch answered, which the fetch has already written
     * to the disk cache: [TrailCellsBatchAnswer.Complete] when every one of them was answered, or
     * else the first outage met, with whatever cells did come.
     */
    private fun batchAnswer(
        cached: Map<TrailCell, TrailCellFile>,
        missing: List<TrailCell>,
        answers: Map<TrailCell, CellAnswer>
    ): TrailCellsBatchAnswer {
        val result = LinkedHashMap<TrailCell, TrailCellFile>(cached.size + missing.size).apply { putAll(cached) }
        var firstOutage: CuratedTrailOutage? = null
        for (cell in missing) {
            val outage = when (val answer = answers[cell]) {
                is CellAnswer.Loaded -> {
                    result[cell] = answer.file
                    null
                }
                is CellAnswer.Failed -> answer.outage
                CellAnswer.Retired, null -> CuratedTrailOutage.UNAVAILABLE
            }
            if (firstOutage == null) firstOutage = outage
        }
        return when {
            firstOutage == null -> TrailCellsBatchAnswer.Complete(result)
            result.isNotEmpty() -> TrailCellsBatchAnswer.Partial(result, firstOutage)
            else -> TrailCellsBatchAnswer.Unreachable(firstOutage)
        }
    }

    private fun fetchCellHttp(url: String): CellHttpAnswer = try {
        val request = Request.Builder().url(url).get().build()
        httpClient.newCall(request).execute().use { response ->
            when (response.code) {
                HTTP_OK -> {
                    val bytes = response.body.bytes()
                    if (bytes.isEmpty()) CellHttpAnswer.Empty else CellHttpAnswer.Bytes(bytes)
                }
                HTTP_NO_CONTENT -> CellHttpAnswer.Empty
                HTTP_GONE -> CellHttpAnswer.Retired
                RetryAfterParser.HTTP_TOO_MANY_REQUESTS -> {
                    applyRateLimitCooldown(response.header(RETRY_AFTER_HEADER))
                    CellHttpAnswer.Failed(CuratedTrailOutage.RATE_LIMITED)
                }
                else -> CellHttpAnswer.Failed(CuratedTrailOutage.UNAVAILABLE)
            }
        }
    } catch (_: IOException) {
        val outage = if (tileNetworkPolicy.decide(TileNetworkPurpose.INTERACTIVE).isAllowed) {
            CuratedTrailOutage.UNAVAILABLE
        } else {
            CuratedTrailOutage.OFFLINE
        }
        CellHttpAnswer.Failed(outage)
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

    private fun currentBlockOutage(): CuratedTrailOutage? = when {
        !tileNetworkPolicy.decide(TileNetworkPurpose.INTERACTIVE).isAllowed -> CuratedTrailOutage.OFFLINE
        clock.nowEpochMillis() < rateLimitedUntilEpochMillis.get() -> CuratedTrailOutage.RATE_LIMITED
        else -> null
    }

    private fun applyRateLimitCooldown(retryAfterHeader: String?) {
        val now = clock.nowEpochMillis()
        val parsed = RetryAfterParser.parseDelayMillis(
            statusCode = RetryAfterParser.HTTP_TOO_MANY_REQUESTS,
            headerValue = retryAfterHeader,
            nowEpochMillis = now
        )
        val deadline = now + (parsed ?: DEFAULT_RATE_LIMIT_COOLDOWN_MILLIS)
        rateLimitedUntilEpochMillis.accumulateAndGet(deadline, ::maxOf)
    }

    private data class CellFetchKey(val archiveName: String, val cell: TrailCell)

    /**
     * What a shared fetch hands every reader waiting on it: a decoded cell (an empty one where the
     * server has none), or why there is none. A download that does not decode is a [Failed], as a
     * failed request is.
     */
    private sealed interface CellAnswer {
        data class Loaded(val file: TrailCellFile) : CellAnswer

        data object Retired : CellAnswer

        data class Failed(val outage: CuratedTrailOutage) : CellAnswer
    }

    private sealed interface CellHttpAnswer {
        data class Bytes(val payload: ByteArray) : CellHttpAnswer

        data object Empty : CellHttpAnswer

        data object Retired : CellHttpAnswer

        data class Failed(val outage: CuratedTrailOutage) : CellHttpAnswer
    }

    companion object {
        const val CACHE_DIR_NAME = "trail_cells"
        const val MAX_CACHED_FILES = 512
        private const val CONCURRENT_REQUESTS = 8
        private const val FILE_EXTENSION = ".ohtc"
        private const val CACHE_LIFETIME_MILLIS = 30L * 24L * 60L * 60L * 1000L
        private const val DEFAULT_RATE_LIMIT_COOLDOWN_MILLIS = 60_000L
        private const val RETRY_AFTER_HEADER = "Retry-After"
        private const val HTTP_OK = 200
        private const val HTTP_NO_CONTENT = 204
        private const val HTTP_GONE = 410
    }
}
