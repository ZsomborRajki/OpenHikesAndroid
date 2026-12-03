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
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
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

@Singleton
@Suppress("LongParameterList", "TooManyFunctions")
internal class HttpTrailCellDataSource @Inject constructor(
    @TileOkHttpClient private val httpClient: OkHttpClient,
    private val archivesManager: VectorTileArchivesManager,
    private val tileNetworkPolicy: TileNetworkPolicy,
    private val clock: OpenHikesClock,
    @TrailCellsDir private val cacheDir: File,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    @ApplicationScope private val applicationScope: CoroutineScope
) : TrailCellDataSource {
    private val inFlight = ConcurrentHashMap<CellFetchKey, Deferred<CellHttpAnswer>>()
    private val rateLimitedUntilEpochMillis = AtomicLong(0L)
    private val requestGate = Semaphore(CONCURRENT_REQUESTS)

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
        if (!firstRound.values.any { it is CellHttpAnswer.Retired }) {
            return finalizeBatch(cached, missing, firstRound)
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
            else -> finalizeBatch(cached, missing, fetchMissingFromArchive(missing, refreshed))
        }
    }

    private suspend fun fetchMissingFromArchive(
        missing: List<TrailCell>,
        archive: TrailsArchiveSource
    ): Map<TrailCell, CellHttpAnswer> = coroutineScope {
        missing.map { cell ->
            async { cell to fetchCellCoalesced(cell, archive) }
        }.awaitAll().toMap()
    }

    private suspend fun fetchCellCoalesced(cell: TrailCell, archive: TrailsArchiveSource): CellHttpAnswer {
        currentBlockOutage()?.let { return CellHttpAnswer.Failed(it) }
        val key = CellFetchKey(archiveName = archive.archiveName, cell = cell)
        val existing = inFlight[key]
        val active = if (existing != null) {
            existing
        } else {
            val created = applicationScope.async(ioDispatcher, start = CoroutineStart.LAZY) {
                requestGate.withPermit {
                    currentBlockOutage()?.let { CellHttpAnswer.Failed(it) }
                        ?: fetchCellHttp(archive.squareTileUrl(cell))
                }
            }
            val winner = inFlight.putIfAbsent(key, created)
            if (winner != null) {
                created.cancel()
                winner
            } else {
                created.invokeOnCompletion { inFlight.remove(key, created) }
                created.start()
                created
            }
        }
        return active.await()
    }

    private suspend fun finalizeBatch(
        cached: Map<TrailCell, TrailCellFile>,
        missing: List<TrailCell>,
        answers: Map<TrailCell, CellHttpAnswer>
    ): TrailCellsBatchAnswer {
        val result = LinkedHashMap<TrailCell, TrailCellFile>(cached.size + missing.size).apply { putAll(cached) }
        val toCache = ArrayList<Pair<String, ByteArray>>(missing.size)
        var firstOutage: CuratedTrailOutage? = null
        for (cell in missing) {
            val outage = mergeCellAnswer(cell, answers[cell], result, toCache)
            if (firstOutage == null) firstOutage = outage
        }
        if (toCache.isNotEmpty()) {
            withContext(ioDispatcher) {
                toCache.forEach { (name, bytes) -> writeCachedFile(name, bytes) }
                trimCache()
            }
        }
        return when {
            firstOutage == null -> TrailCellsBatchAnswer.Complete(result)
            result.isNotEmpty() -> TrailCellsBatchAnswer.Partial(result, firstOutage)
            else -> TrailCellsBatchAnswer.Unreachable(firstOutage)
        }
    }

    private fun mergeCellAnswer(
        cell: TrailCell,
        answer: CellHttpAnswer?,
        result: MutableMap<TrailCell, TrailCellFile>,
        toCache: MutableList<Pair<String, ByteArray>>
    ): CuratedTrailOutage? {
        val name = TrailCellGrid.recordName(cell)
        return when (answer) {
            is CellHttpAnswer.Bytes -> {
                val decoded = runCatching { TrailCellFile.decode(answer.payload) }.getOrNull()
                if (decoded != null) {
                    result[cell] = decoded
                    toCache.add(name to answer.payload)
                    null
                } else {
                    CuratedTrailOutage.UNAVAILABLE
                }
            }
            CellHttpAnswer.Empty -> {
                result[cell] = TrailCellFile.EMPTY
                toCache.add(name to ByteArray(0))
                null
            }
            is CellHttpAnswer.Failed -> answer.outage
            CellHttpAnswer.Retired, null -> CuratedTrailOutage.UNAVAILABLE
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
        val name = TrailCellGrid.recordName(cell)
        val file = safeCellFile(name)?.takeIf { it.isFile }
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

    private fun writeCachedFile(cellName: String, bytes: ByteArray) {
        val target = safeCellFile(cellName) ?: return
        var tempFile: File? = null
        runCatching {
            if (!cacheDir.exists()) cacheDir.mkdirs()
            val uniqueTmp = Files.createTempFile(cacheDir.toPath(), "${target.name}.", ".tmp").toFile()
            tempFile = uniqueTmp
            FileOutputStream(uniqueTmp).use { out ->
                out.write(bytes)
                out.flush()
            }
            uniqueTmp.setLastModified(clock.nowEpochMillis())
            try {
                Files.move(
                    uniqueTmp.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(uniqueTmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            tempFile = null
        }.onFailure {
            tempFile?.delete()
        }
    }

    private fun trimCache() {
        val files = cacheDir.listFiles { f -> f.isFile && f.name.endsWith(FILE_EXTENSION) } ?: return
        if (files.size <= MAX_CACHED_FILES) return
        files.sortedBy { it.lastModified() }
            .take(files.size - MAX_CACHED_FILES)
            .forEach { it.delete() }
    }

    private fun safeCellFile(cellName: String): File? {
        if (TrailCellGrid.cellNamed(cellName) == null) return null
        return File(cacheDir, "$cellName$FILE_EXTENSION")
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
