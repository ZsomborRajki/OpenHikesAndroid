package app.openhikes.core.network

import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.elevation.ElevationSquareFile
import app.openhikes.core.model.ElevationArchiveSource
import app.openhikes.core.model.ElevationSquare
import app.openhikes.core.model.ElevationSquareGrid
import app.openhikes.core.model.RetryAfterParser
import app.openhikes.core.model.TileNetworkPurpose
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
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Result of fetching a batch of pre-built `OHEL` Copernicus DEM elevation squares.
 */
sealed interface ElevationSquaresBatchAnswer {
    /**
     * Every requested square resolved cleanly; a `null` value denotes sea level (`HTTP 204` or
     * empty body in a complete worldwide elevation archive).
     */
    data class Loaded(val squares: Map<ElevationSquare, ElevationSquareFile?>) : ElevationSquaresBatchAnswer

    data object Uncovered : ElevationSquaresBatchAnswer

    data object Unreachable : ElevationSquaresBatchAnswer
}

/**
 * Fetches and caches `OHEL` v1 Copernicus DEM elevation squares
 * (`elevation-<build>/12/<col>/<row>.bin`) from `tiles.openhikes.app`.
 */
interface ElevationSquareDataSource {
    suspend fun readSquares(squares: List<ElevationSquare>): ElevationSquaresBatchAnswer

    /**
     * Reads only locally cached squares from disk without issuing any network requests.
     */
    suspend fun readCachedSquares(squares: List<ElevationSquare>): Map<ElevationSquare, ElevationSquareFile?> =
        emptyMap()

    /**
     * Best-effort fetch returning every square in [squares] that resolves from disk cache or
     * network (`null` value denotes sea level), omitting only squares that fail transiently.
     */
    suspend fun fetchAvailableSquares(squares: List<ElevationSquare>): Map<ElevationSquare, ElevationSquareFile?> =
        when (val batch = readSquares(squares)) {
            is ElevationSquaresBatchAnswer.Loaded -> batch.squares
            ElevationSquaresBatchAnswer.Uncovered,
            ElevationSquaresBatchAnswer.Unreachable -> emptyMap()
        }
}

/**
 * Reads squares from its disk cache, then from the network, sharing one download of a square
 * between every reader that asks for it meanwhile.
 *
 * The shared download runs in [applicationScope], not in any reader, so cancelling a reader (a
 * screen closed, a relief tile no longer on the map) never stops it, and it writes its validated
 * answer to the disk cache itself before it completes. A square therefore stays in flight until
 * it is on disk: a reader that comes after the only waiting reader was cancelled finds the square
 * on disk instead of downloading it again. A reader that missed the disk just before the write
 * and the shared download just after it ended starts a new one, which reads the disk again before
 * it asks the network. Readers never write, so no square is written twice.
 */
@Singleton
@Suppress("LongParameterList")
internal class HttpElevationSquareDataSource @Inject constructor(
    @TileOkHttpClient private val httpClient: OkHttpClient,
    private val archivesManager: VectorTileArchivesManager,
    private val tileNetworkPolicy: TileNetworkPolicy,
    private val clock: OpenHikesClock,
    @ElevationSquaresDir cacheDir: File,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    @ApplicationScope private val applicationScope: CoroutineScope
) : ElevationSquareDataSource {
    private val inFlight = ConcurrentHashMap<SquareFetchKey, Deferred<SquareAnswer>>()
    private val rateLimitedUntilEpochMillis = AtomicLong(0L)
    private val requestGate = Semaphore(CONCURRENT_REQUESTS)
    private val diskCache = ElevationSquareDiskCache(cacheDir = cacheDir, clock = clock)

    override suspend fun readCachedSquares(squares: List<ElevationSquare>): Map<ElevationSquare, ElevationSquareFile?> {
        val unique = squares.distinct()
        if (unique.isEmpty()) return emptyMap()
        return withContext(ioDispatcher) { diskCache.readSquares(unique) }
    }

    override suspend fun fetchAvailableSquares(
        squares: List<ElevationSquare>
    ): Map<ElevationSquare, ElevationSquareFile?> {
        val unique = squares.distinct()
        if (unique.isEmpty()) return emptyMap()
        val cached = withContext(ioDispatcher) { diskCache.readSquares(unique) }
        val missing = unique.filter { it !in cached }
        val currentSource = archivesManager.activeSource.value
        val archive = currentSource?.elevation
        return if (missing.isEmpty() || archive == null || !canIssueNetworkRequest()) {
            cached
        } else {
            val answers = fetchAvailableWithRetirementRetry(missing, currentSource, archive)
            mergeAvailable(cached, missing, answers)
        }
    }

    override suspend fun readSquares(squares: List<ElevationSquare>): ElevationSquaresBatchAnswer {
        val unique = squares.distinct()
        if (unique.isEmpty()) return ElevationSquaresBatchAnswer.Loaded(emptyMap())
        val cached = withContext(ioDispatcher) { diskCache.readSquares(unique) }
        val missing = unique.filter { it !in cached }
        val currentSource = archivesManager.activeSource.value
        val archive = currentSource?.elevation
        return when {
            missing.isEmpty() -> ElevationSquaresBatchAnswer.Loaded(cached)
            archive == null -> ElevationSquaresBatchAnswer.Uncovered
            !canIssueNetworkRequest() -> ElevationSquaresBatchAnswer.Unreachable
            else -> fetchBatchWithRetirementRetry(
                cached = cached,
                missing = missing,
                currentSource = currentSource,
                archive = archive
            )
        }
    }

    private suspend fun fetchAvailableWithRetirementRetry(
        missing: List<ElevationSquare>,
        currentSource: VectorTileSource,
        archive: ElevationArchiveSource
    ): Map<ElevationSquare, SquareAnswer> {
        val firstRound = fetchMissingFromArchive(missing, archive)
        val retiredSquares = firstRound.filterValues { it is SquareAnswer.Retired }.keys.toList()
        if (retiredSquares.isEmpty()) return firstRound
        val moved = archivesManager.movedFrom(retiredSource = currentSource)
        val refreshed = if (moved) archivesManager.activeSource.value?.elevation else null
        return if (refreshed == null || !canIssueNetworkRequest()) {
            firstRound
        } else {
            val secondRound = fetchMissingFromArchive(retiredSquares, refreshed)
            firstRound + secondRound
        }
    }

    /**
     * [cached] with every square of [missing] that its fetch answered (land or sea), leaving out
     * the ones it could not. The fetch has already written each answered square to the disk cache.
     */
    private fun mergeAvailable(
        cached: Map<ElevationSquare, ElevationSquareFile?>,
        missing: List<ElevationSquare>,
        answers: Map<ElevationSquare, SquareAnswer>
    ): Map<ElevationSquare, ElevationSquareFile?> {
        val result = LinkedHashMap<ElevationSquare, ElevationSquareFile?>(cached.size + missing.size)
        result.putAll(cached)
        for (square in missing) {
            when (val answer = answers[square]) {
                is SquareAnswer.Land -> result[square] = answer.file
                SquareAnswer.Sea -> result[square] = null
                SquareAnswer.Retired,
                SquareAnswer.Error,
                null -> Unit
            }
        }
        return result
    }

    private suspend fun fetchBatchWithRetirementRetry(
        cached: Map<ElevationSquare, ElevationSquareFile?>,
        missing: List<ElevationSquare>,
        currentSource: VectorTileSource,
        archive: ElevationArchiveSource
    ): ElevationSquaresBatchAnswer {
        val firstRound = fetchMissingFromArchive(missing, archive)
        if (!firstRound.values.any { it is SquareAnswer.Retired }) {
            return batchAnswer(cached, missing, firstRound)
        }
        val moved = archivesManager.movedFrom(retiredSource = currentSource)
        val refreshed = if (moved) archivesManager.activeSource.value?.elevation else null
        return when {
            refreshed == null -> ElevationSquaresBatchAnswer.Uncovered
            !canIssueNetworkRequest() -> ElevationSquaresBatchAnswer.Unreachable
            else -> batchAnswer(cached, missing, fetchMissingFromArchive(missing, refreshed))
        }
    }

    private suspend fun fetchMissingFromArchive(
        missing: List<ElevationSquare>,
        archive: ElevationArchiveSource
    ): Map<ElevationSquare, SquareAnswer> = coroutineScope {
        missing.map { square ->
            async {
                square to fetchSquareCoalesced(square, archive)
            }
        }.awaitAll().toMap()
    }

    private suspend fun fetchSquareCoalesced(square: ElevationSquare, archive: ElevationArchiveSource): SquareAnswer {
        if (!canIssueNetworkRequest()) return SquareAnswer.Error
        val key = SquareFetchKey(archiveName = archive.archiveName, square = square)
        return inFlight.joinOrStartSharedFetch(key) {
            applicationScope.async(ioDispatcher, start = CoroutineStart.LAZY) {
                fetchAndKeepSquare(square, archive)
            }
        }.await()
    }

    /**
     * The body of one shared fetch, on [ioDispatcher] in [applicationScope]. It looks at the disk
     * first, for a square written by a fetch that ended after this fetch's reader missed the disk;
     * then downloads the square and, before it completes, writes a validated answer to the disk
     * cache. A truncated or wrong-sized square is never written. Nothing is written once the
     * data source's scope is cancelled; a write already under way is not interrupted, and lands
     * whole through a temporary file renamed into place, so no reader ever opens half a square.
     */
    private suspend fun fetchAndKeepSquare(square: ElevationSquare, archive: ElevationArchiveSource): SquareAnswer {
        val onDisk = diskCache.readSquares(listOf(square))
        if (square in onDisk) return onDisk[square]?.let(SquareAnswer::Land) ?: SquareAnswer.Sea
        val name = ElevationSquareGrid.recordName(square)
        val downloaded = requestGate.withPermit {
            if (!canIssueNetworkRequest()) {
                SquareHttpAnswer.Error
            } else {
                fetchSquareHttp(archive.squareTileUrl(square))
            }
        }
        return when (downloaded) {
            is SquareHttpAnswer.Bytes -> decodeValidated(downloaded.payload, square)
                ?.also { keep(name, downloaded.payload) }
                ?.let(SquareAnswer::Land)
                ?: SquareAnswer.Error
            SquareHttpAnswer.Sea -> SquareAnswer.Sea.also { keep(name, ByteArray(0)) }
            SquareHttpAnswer.Retired -> SquareAnswer.Retired
            SquareHttpAnswer.Error -> SquareAnswer.Error
        }
    }

    private suspend fun keep(squareName: String, bytes: ByteArray) {
        currentCoroutineContext().ensureActive()
        diskCache.writeAndTrim(squareName, bytes)
    }

    /**
     * [cached] with every square of [missing], or [ElevationSquaresBatchAnswer.Unreachable] when
     * any of them could not be fetched.
     */
    private fun batchAnswer(
        cached: Map<ElevationSquare, ElevationSquareFile?>,
        missing: List<ElevationSquare>,
        answers: Map<ElevationSquare, SquareAnswer>
    ): ElevationSquaresBatchAnswer {
        val merged = mergeAvailable(cached, missing, answers)
        return if (missing.all { it in merged }) {
            ElevationSquaresBatchAnswer.Loaded(merged)
        } else {
            ElevationSquaresBatchAnswer.Unreachable
        }
    }

    private fun fetchSquareHttp(url: String): SquareHttpAnswer = try {
        val request = Request.Builder().url(url).get().build()
        httpClient.newCall(request).execute().use { response ->
            when (response.code) {
                HTTP_OK -> {
                    val bytes = response.body.bytes()
                    if (bytes.isEmpty()) SquareHttpAnswer.Sea else SquareHttpAnswer.Bytes(bytes)
                }
                HTTP_NO_CONTENT -> SquareHttpAnswer.Sea
                HTTP_GONE -> SquareHttpAnswer.Retired
                RetryAfterParser.HTTP_TOO_MANY_REQUESTS -> {
                    applyRateLimitCooldown(response.header(RETRY_AFTER_HEADER))
                    SquareHttpAnswer.Error
                }
                else -> SquareHttpAnswer.Error
            }
        }
    } catch (_: IOException) {
        SquareHttpAnswer.Error
    }

    private fun canIssueNetworkRequest(): Boolean =
        tileNetworkPolicy.decide(TileNetworkPurpose.INTERACTIVE).isAllowed &&
            clock.nowEpochMillis() >= rateLimitedUntilEpochMillis.get()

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

    private data class SquareFetchKey(val archiveName: String, val square: ElevationSquare)

    /**
     * What a shared fetch hands every reader waiting on it: a validated square, or why there is
     * none. A download that did not decode to a square of the right size is an [Error], as a
     * failed request is.
     */
    private sealed interface SquareAnswer {
        data class Land(val file: ElevationSquareFile) : SquareAnswer

        data object Sea : SquareAnswer

        data object Retired : SquareAnswer

        data object Error : SquareAnswer
    }

    private sealed interface SquareHttpAnswer {
        data class Bytes(val payload: ByteArray) : SquareHttpAnswer

        data object Sea : SquareHttpAnswer

        data object Retired : SquareHttpAnswer

        data object Error : SquareHttpAnswer
    }

    companion object {
        const val CACHE_DIR_NAME = "elevation_squares"
        const val MAX_CACHED_FILES = 256
        private const val CONCURRENT_REQUESTS = 8
        private const val DEFAULT_RATE_LIMIT_COOLDOWN_MILLIS = 60_000L
        private const val RETRY_AFTER_HEADER = "Retry-After"
        private const val HTTP_OK = 200
        private const val HTTP_NO_CONTENT = 204
        private const val HTTP_GONE = 410

        internal fun decodeValidated(bytes: ByteArray, square: ElevationSquare): ElevationSquareFile? {
            val file = runCatching { ElevationSquareFile.decode(bytes) }.getOrNull() ?: return null
            val expectedCols = ElevationSquareGrid.columnsPerSquare(square.row)
            return file.takeIf { it.rows == ElevationSquareGrid.ROWS_PER_SQUARE && it.columns == expectedCols }
        }
    }
}

/**
 * The data source's disk cache of squares, one `<square>.ohel` file each (empty for sea), kept for
 * [CACHE_LIFETIME_MILLIS] and trimmed to the newest [HttpElevationSquareDataSource.MAX_CACHED_FILES].
 *
 * A square is written to a temporary file of its own and renamed into place, so a reader never
 * opens half a square and two writers of one square (two fetches under different archive names,
 * or two caches over one directory) never write into each other's file: the last rename wins
 * whole. [beforeMoveIntoPlace] runs with a written temporary file just before its rename; only
 * tests pass it, to put a second writer exactly there.
 */
internal class ElevationSquareDiskCache(
    private val cacheDir: File,
    private val clock: OpenHikesClock,
    private val beforeMoveIntoPlace: (File) -> Unit = {}
) {
    fun readSquares(squares: List<ElevationSquare>): Map<ElevationSquare, ElevationSquareFile?> {
        val found = LinkedHashMap<ElevationSquare, ElevationSquareFile?>()
        for (square in squares) {
            when (val entry = readSquare(square)) {
                is CachedSquareEntry.Land -> found[square] = entry.file
                CachedSquareEntry.Sea -> found[square] = null
                CachedSquareEntry.Miss -> Unit
            }
        }
        return found
    }

    fun writeAndTrim(squareName: String, bytes: ByteArray) {
        writeFile(squareName, bytes)
        trim()
    }

    private fun readSquare(square: ElevationSquare): CachedSquareEntry {
        val name = ElevationSquareGrid.recordName(square)
        val file = safeSquareFile(name)?.takeIf { it.isFile }
        val age = file?.let { clock.nowEpochMillis() - it.lastModified() }
        val bytes = if (file != null && age != null && age in 0L..CACHE_LIFETIME_MILLIS) {
            runCatching { file.readBytes() }.getOrNull()
        } else {
            null
        }
        return when {
            bytes == null -> CachedSquareEntry.Miss
            bytes.isEmpty() -> CachedSquareEntry.Sea
            else -> HttpElevationSquareDataSource.decodeValidated(bytes, square)
                ?.let(CachedSquareEntry::Land)
                ?: CachedSquareEntry.Miss
        }
    }

    private fun writeFile(squareName: String, bytes: ByteArray) {
        val target = safeSquareFile(squareName) ?: return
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
            beforeMoveIntoPlace(uniqueTmp)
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

    private fun trim() {
        val files = cacheDir.listFiles { f -> f.isFile && f.name.endsWith(FILE_EXTENSION) } ?: return
        if (files.size <= HttpElevationSquareDataSource.MAX_CACHED_FILES) return
        files.sortedBy { it.lastModified() }
            .take(files.size - HttpElevationSquareDataSource.MAX_CACHED_FILES)
            .forEach { it.delete() }
    }

    private fun safeSquareFile(squareName: String): File? {
        if (ElevationSquareGrid.squareNamed(squareName) == null) return null
        return File(cacheDir, "$squareName$FILE_EXTENSION")
    }

    private sealed interface CachedSquareEntry {
        data class Land(val file: ElevationSquareFile) : CachedSquareEntry

        data object Sea : CachedSquareEntry

        data object Miss : CachedSquareEntry
    }

    private companion object {
        const val FILE_EXTENSION = ".ohel"
        const val CACHE_LIFETIME_MILLIS = 30L * 24L * 60L * 60L * 1000L
    }
}
