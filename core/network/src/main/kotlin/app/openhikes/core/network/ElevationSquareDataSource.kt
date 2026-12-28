package app.openhikes.core.network

import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.elevation.ElevationSquareFile
import app.openhikes.core.model.ElevationSquare
import app.openhikes.core.model.ElevationSquareGrid
import app.openhikes.core.model.TileNetworkPurpose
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

    /** How long the server is still left alone, as it asked; 0 when it may be asked for squares. */
    fun pauseRemainingMillis(): Long = 0L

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
    @TileOkHttpClient httpClient: OkHttpClient,
    archivesManager: VectorTileArchivesManager,
    tileNetworkPolicy: TileNetworkPolicy,
    clock: OpenHikesClock,
    @ElevationSquaresDir cacheDir: File,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    @ApplicationScope private val applicationScope: CoroutineScope
) : ElevationSquareDataSource {
    private val inFlight = ConcurrentHashMap<ElevationSquare, Deferred<SquareAnswer<Ground>>>()
    private val server = SquareArchiveServer(httpClient, archivesManager, tileNetworkPolicy, clock)
    private val diskCache = ElevationSquareDiskCache(cacheDir = cacheDir, clock = clock)

    override fun pauseRemainingMillis(): Long = server.pauseRemainingMillis()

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
        return read(unique).squares
    }

    override suspend fun readSquares(squares: List<ElevationSquare>): ElevationSquaresBatchAnswer {
        val unique = squares.distinct()
        if (unique.isEmpty()) return ElevationSquaresBatchAnswer.Loaded(emptyMap())
        val read = read(unique)
        return when {
            unique.all { it in read.squares } -> ElevationSquaresBatchAnswer.Loaded(read.squares)
            read.isUncovered -> ElevationSquaresBatchAnswer.Uncovered
            else -> ElevationSquaresBatchAnswer.Unreachable
        }
    }

    /**
     * Every one of [squares] that is on disk or that its fetch answered (land or sea), leaving out the
     * ones it could not. The fetch has already written each answered square to the disk cache.
     */
    private suspend fun read(squares: List<ElevationSquare>): BatchRead {
        val found = LinkedHashMap(withContext(ioDispatcher) { diskCache.readSquares(squares) })
        val missing = squares.filter { it !in found }
        if (missing.isEmpty()) return BatchRead(found, isUncovered = false)
        val refusal = server.refusal(TileNetworkPurpose.INTERACTIVE) { it.elevation?.archiveUrl }
        val answers = if (refusal != null) missing.associateWith { refusal } else fetchMissing(missing)
        for ((square, answer) in answers) {
            if (answer is SquareAnswer.Found) found[square] = (answer.square as? Ground.Land)?.file
        }
        return BatchRead(found, isUncovered = answers.values.any { it == SquareAnswer.Uncovered })
    }

    private suspend fun fetchMissing(missing: List<ElevationSquare>): Map<ElevationSquare, SquareAnswer<Ground>> =
        server.readAll(missing, urlIn = { source, square -> source.elevation?.squareTileUrl(square) }) { squares ->
            squares.associateWith(::sharedFetch)
        }

    /** The shared fetch of [square], joined or started; it runs whether or not anyone awaits it. */
    private fun sharedFetch(square: ElevationSquare): Deferred<SquareAnswer<Ground>> =
        inFlight.joinOrStartSharedFetch(square) {
            applicationScope.async(ioDispatcher, start = CoroutineStart.LAZY) {
                fetchAndKeepSquare(square)
            }
        }

    /**
     * The body of one shared fetch, on [ioDispatcher] in [applicationScope]. It looks at the disk
     * first, for a square written by a fetch that ended after this fetch's reader missed the disk;
     * then downloads the square and, before it completes, writes a validated answer to the disk
     * cache. A truncated or wrong-sized square is never written. Nothing is written once the
     * data source's scope is cancelled; a write already under way is not interrupted, and lands
     * whole through a temporary file renamed into place, so no reader ever opens half a square.
     */
    private suspend fun fetchAndKeepSquare(square: ElevationSquare): SquareAnswer<Ground> {
        val onDisk = diskCache.readSquares(listOf(square))
        if (square in onDisk) {
            return SquareAnswer.Found(onDisk[square]?.let(Ground::Land) ?: Ground.Sea, fromCache = true)
        }
        val format = SquareFormat(
            empty = Ground.Sea,
            decode = { bytes -> decodeValidated(bytes, square)?.let(Ground::Land) }
        )
        return server.square(
            format = format,
            purpose = TileNetworkPurpose.INTERACTIVE,
            keep = { bytes -> diskCache.writeAndTrim(ElevationSquareGrid.recordName(square), bytes) }
        ) { source -> source.elevation?.squareTileUrl(square) }
    }

    private class BatchRead(val squares: Map<ElevationSquare, ElevationSquareFile?>, val isUncovered: Boolean)

    private sealed interface Ground {
        class Land(val file: ElevationSquareFile) : Ground

        data object Sea : Ground
    }

    companion object {
        const val CACHE_DIR_NAME = "elevation_squares"
        const val MAX_CACHED_FILES = 256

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
 * Each square is written whole through a [CacheDirectory], which also removes temporary files a
 * killed process left behind; [beforeMoveIntoPlace] is its test hook, run with a written temporary
 * file just before its rename.
 */
internal class ElevationSquareDiskCache(
    cacheDir: File,
    private val clock: OpenHikesClock,
    beforeMoveIntoPlace: (File) -> Unit = {}
) {
    private val directory = CacheDirectory(cacheDir, FILE_EXTENSION, clock, beforeMoveIntoPlace)

    fun readSquares(squares: List<ElevationSquare>): Map<ElevationSquare, ElevationSquareFile?> {
        directory.open()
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
        if (ElevationSquareGrid.squareNamed(squareName) == null) return
        directory.write(squareName, bytes)
        directory.trim(HttpElevationSquareDataSource.MAX_CACHED_FILES)
    }

    private fun readSquare(square: ElevationSquare): CachedSquareEntry {
        val file = directory.file(ElevationSquareGrid.recordName(square)).takeIf { it.isFile }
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
