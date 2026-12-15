package app.openhikes.core.network

import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.hikingroutes.DrawnRouteSquare
import app.openhikes.core.common.hikingroutes.RouteSquareFile
import app.openhikes.core.model.RetryAfterParser
import app.openhikes.core.model.RouteSquare
import app.openhikes.core.model.RouteSquareGrid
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/**
 * What the hiking-routes layer gets for one tile's squares: every one of them, or none.
 */
sealed interface HikingRouteSquaresAnswer {
    /** Every square asked for, in the order asked. */
    data class Squares(val squares: List<DrawnRouteSquare>) : HikingRouteSquaresAnswer

    /**
     * At least one square cannot be read now: not kept, and the network refused, unreachable, or
     * listing no `routes` archive this build reads. A tile is drawn whole or not at all, so a line
     * never stops at the edge of a square that did not come.
     */
    data object Unavailable : HikingRouteSquaresAnswer
}

/**
 * The hiking-routes layer's squares (`routes-<build>/<z>/<x>/<y>.bin` on `tiles.openhikes.app`),
 * held in memory, kept on disk, and fetched by name for whatever ground the map is drawing
 * (`HikingRouteSquares.swift` on iOS).
 *
 * Main-safe: everything is read on the injected IO dispatcher, never on a map render thread.
 */
interface HikingRouteSquareDataSource {
    /** Squares that just came into memory from the network, so tiles drawn empty without them can ask again. */
    val arrivals: Flow<Set<RouteSquare>>

    /**
     * Every one of [squares] from memory, from disk, and (when [allowNetwork]) from the tile
     * server, or [HikingRouteSquaresAnswer.Unavailable] when any of them cannot be read now.
     */
    suspend fun squares(squares: List<RouteSquare>, allowNetwork: Boolean): HikingRouteSquaresAnswer
}

/**
 * Production [HikingRouteSquareDataSource].
 *
 * - **Only from a set that is the whole world.** Every archive the server lists is built from the
 *   whole planet, so a square with no tile (204, 404, an empty 200) is ground with no routes, and is
 *   kept as such. With no `routes` archive listed, nothing is drawn.
 * - **A retired archive (410)** has the manifest read again and the square asked of the new one.
 * - **A square that failed** is left for [FAILED_RETRY_MILLIS] before it is asked for again, and a
 *   429 holds every request until its `Retry-After`.
 * - **Kept on disk** in the app's cache directory, which Android may clear: everything here is
 *   OpenStreetMap's and comes back with the next fetch. A kept square older than
 *   [STALE_AFTER_MILLIS] is fetched again when the network allows, and drawn as it is when it does not.
 * - **No suite reaches the server.** Under a UI-testing launch every square is empty, as the iOS
 *   app draws no layer under test.
 */
@Singleton
internal class HttpHikingRouteSquareDataSource @Inject constructor(
    @TileOkHttpClient private val httpClient: OkHttpClient,
    private val archivesManager: VectorTileArchivesManager,
    private val clock: OpenHikesClock,
    private val launchConfigHolder: LaunchConfigHolder,
    @HikingRouteSquaresDir private val cacheDir: File,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    @ApplicationScope private val applicationScope: CoroutineScope
) : HikingRouteSquareDataSource {
    private val held = HeldSquares()
    private val inFlight = ConcurrentHashMap<RouteSquare, Deferred<DrawnRouteSquare?>>()
    private val failedUntil = ConcurrentHashMap<RouteSquare, Long>()
    private val rateLimitedUntilEpochMillis = AtomicLong(0L)
    private val arrivalEvents = MutableSharedFlow<Set<RouteSquare>>(
        extraBufferCapacity = ARRIVAL_BUFFER,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )

    override val arrivals: Flow<Set<RouteSquare>> = arrivalEvents.asSharedFlow()

    override suspend fun squares(squares: List<RouteSquare>, allowNetwork: Boolean): HikingRouteSquaresAnswer {
        if (launchConfigHolder.current.value.isUiTesting) {
            return HikingRouteSquaresAnswer.Squares(squares.map { DrawnRouteSquare.EMPTY })
        }
        // Every missing square is asked for at once, and the tile waits for them all. A held square
        // past its age is asked for again when the network may be used, and drawn as held meanwhile
        // or when that read finds nothing newer.
        val pending = squares.map { square ->
            val entry = held[square]
            if (entry != null && !isDueForRefresh(square, entry, allowNetwork)) {
                CompletableDeferred<DrawnRouteSquare?>(entry.drawn)
            } else {
                read(square, allowNetwork)
            }
        }
        val found = pending.awaitAll().mapIndexed { index, drawn -> drawn ?: held[squares[index]]?.drawn }
        return if (found.all { it != null }) {
            HikingRouteSquaresAnswer.Squares(found.filterNotNull())
        } else {
            HikingRouteSquaresAnswer.Unavailable
        }
    }

    private fun isDueForRefresh(square: RouteSquare, entry: HeldSquare, allowNetwork: Boolean): Boolean {
        val now = clock.nowEpochMillis()
        return allowNetwork &&
            now >= entry.staleAtEpochMillis &&
            now >= (failedUntil[square] ?: 0L) &&
            now >= rateLimitedUntilEpochMillis.get()
    }

    /** One square from disk or the network, shared by every tile that asks for it meanwhile. */
    private fun read(square: RouteSquare, allowNetwork: Boolean): Deferred<DrawnRouteSquare?> =
        inFlight[square] ?: run {
            val created = applicationScope.async(ioDispatcher, start = CoroutineStart.LAZY) {
                load(square, allowNetwork)
            }
            val winner = inFlight.putIfAbsent(square, created)
            if (winner != null) {
                created.cancel()
                winner
            } else {
                created.invokeOnCompletion { inFlight.remove(square, created) }
                created.start()
                created
            }
        }

    private suspend fun load(square: RouteSquare, allowNetwork: Boolean): DrawnRouteSquare? {
        val name = RouteSquareGrid.recordName(square)
        val stored = readStored(name)
        val stale = stored?.takeIf { it.isStale }
        val fresh = stored?.takeUnless { it.isStale }
        val now = clock.nowEpochMillis()
        val mayFetch = allowNetwork && now >= (failedUntil[square] ?: 0L) && now >= rateLimitedUntilEpochMillis.get()
        val fetched = if (fresh == null && mayFetch) fetch(square, name) else null
        val file = fresh?.file ?: fetched ?: stale?.file ?: return null
        val staleAt = when {
            fresh != null -> fresh.staleAtEpochMillis
            fetched != null -> now + STALE_AFTER_MILLIS
            else -> now
        }
        val drawn = DrawnRouteSquare.from(file, square)
        held.put(square, HeldSquare(drawn, staleAt))
        if (fresh == null) arrivalEvents.tryEmit(setOf(square))
        return drawn
    }

    /** The square from the server, kept on disk, or `null` when it could not be read. */
    private suspend fun fetch(square: RouteSquare, name: String): RouteSquareFile? {
        val source = archivesManager.activeSource.value
        val archive = source?.routes ?: return null
        val answer = when (val first = request(archive.squareTileUrl(square))) {
            SquareAnswer.Retired -> retryAfterManifestRefresh(source, square)
            else -> first
        }
        return when (answer) {
            is SquareAnswer.Bytes -> decodeAndKeep(square, name, answer.payload)
            SquareAnswer.Empty -> RouteSquareFile.EMPTY.also { keep(name, it.encode()) }
            SquareAnswer.Retired, SquareAnswer.Failed -> null.also { failed(square) }
        }
    }

    private suspend fun retryAfterManifestRefresh(retired: VectorTileSource, square: RouteSquare): SquareAnswer {
        val moved = archivesManager.movedFrom(retired)
        val archive = if (moved) archivesManager.activeSource.value?.routes else null
        return archive?.let { request(it.squareTileUrl(square)) } ?: SquareAnswer.Failed
    }

    private fun decodeAndKeep(square: RouteSquare, name: String, payload: ByteArray): RouteSquareFile? {
        val file = runCatching { RouteSquareFile.decode(payload) }.getOrNull()
        if (file == null) {
            failed(square)
        } else {
            keep(name, payload)
        }
        return file
    }

    private fun failed(square: RouteSquare) {
        failedUntil[square] = clock.nowEpochMillis() + FAILED_RETRY_MILLIS
    }

    private fun request(url: String): SquareAnswer = try {
        httpClient.newCall(Request.Builder().url(url).get().build()).execute().use(::answer)
    } catch (_: IOException) {
        SquareAnswer.Failed
    }

    private fun answer(response: Response): SquareAnswer = when (response.code) {
        HTTP_OK -> response.body.bytes().let { if (it.isEmpty()) SquareAnswer.Empty else SquareAnswer.Bytes(it) }
        HTTP_NO_CONTENT, HTTP_NOT_FOUND -> SquareAnswer.Empty
        HTTP_GONE -> SquareAnswer.Retired
        RetryAfterParser.HTTP_TOO_MANY_REQUESTS -> {
            holdForRateLimit(response.header(RETRY_AFTER_HEADER))
            SquareAnswer.Failed
        }
        else -> SquareAnswer.Failed
    }

    private fun holdForRateLimit(retryAfterHeader: String?) {
        val now = clock.nowEpochMillis()
        val delay = RetryAfterParser.parseDelayMillis(
            statusCode = RetryAfterParser.HTTP_TOO_MANY_REQUESTS,
            headerValue = retryAfterHeader,
            nowEpochMillis = now
        ) ?: FAILED_RETRY_MILLIS
        rateLimitedUntilEpochMillis.accumulateAndGet(now + delay, ::maxOf)
    }

    private fun readStored(name: String): StoredSquare? = storedFile(name)?.takeIf { it.isFile }?.let { target ->
        runCatching { RouteSquareFile.decode(target.readBytes()) }.getOrNull()?.let { file ->
            val keptAt = target.lastModified()
            val age = clock.nowEpochMillis() - keptAt
            StoredSquare(
                file = file,
                isStale = age !in 0L..STALE_AFTER_MILLIS,
                staleAtEpochMillis =
                keptAt + STALE_AFTER_MILLIS
            )
        }
    }

    private fun keep(name: String, bytes: ByteArray) {
        val target = storedFile(name) ?: return
        runCatching {
            if (!cacheDir.exists()) cacheDir.mkdirs()
            val temporary = File(cacheDir, "${target.name}$TEMPORARY_SUFFIX")
            FileOutputStream(temporary).use { it.write(bytes) }
            try {
                Files.move(
                    temporary.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            target.setLastModified(clock.nowEpochMillis())
            trimStore()
        }
    }

    /** Keeps the [MAXIMUM_STORED_SQUARES] squares fetched most recently, and no more than [MAXIMUM_STORED_BYTES]. */
    private fun trimStore() {
        val files = cacheDir.listFiles { file -> file.isFile && file.name.endsWith(FILE_EXTENSION) } ?: return
        var bytes = files.sumOf { it.length() }
        var count = files.size
        for (file in files.sortedBy { it.lastModified() }) {
            if (count <= MAXIMUM_STORED_SQUARES && bytes <= MAXIMUM_STORED_BYTES) break
            val length = file.length()
            if (file.delete()) {
                count -= 1
                bytes -= length
            }
        }
    }

    /** Only a name that is one of this generation's squares ever becomes a path. */
    private fun storedFile(name: String): File? =
        RouteSquareGrid.squareNamed(name)?.let { File(cacheDir, "$name$FILE_EXTENSION") }

    private class StoredSquare(val file: RouteSquareFile, val isStale: Boolean, val staleAtEpochMillis: Long)

    /** A square in memory and when it is due to be read again online: at once for one drawn stale. */
    private class HeldSquare(val drawn: DrawnRouteSquare, val staleAtEpochMillis: Long)

    private sealed interface SquareAnswer {
        class Bytes(val payload: ByteArray) : SquareAnswer

        data object Empty : SquareAnswer

        data object Retired : SquareAnswer

        data object Failed : SquareAnswer
    }

    /**
     * The squares in memory, the one drawn longest ago let go first once more than
     * [MAXIMUM_HELD_POINTS] points or [MAXIMUM_HELD_SQUARES] squares are held.
     */
    private class HeldSquares {
        private val squares = LinkedHashMap<RouteSquare, HeldSquare>(INITIAL_CAPACITY, LOAD_FACTOR, true)
        private var points = 0

        @Synchronized
        operator fun get(square: RouteSquare): HeldSquare? = squares[square]

        @Synchronized
        fun put(square: RouteSquare, held: HeldSquare) {
            squares.put(square, held)?.let { points -= it.drawn.pointCount }
            points += held.drawn.pointCount
            val iterator = squares.entries.iterator()
            while ((points > MAXIMUM_HELD_POINTS || squares.size > MAXIMUM_HELD_SQUARES) && squares.size > 1) {
                val eldest = iterator.next()
                points -= eldest.value.drawn.pointCount
                iterator.remove()
            }
        }

        private companion object {
            const val INITIAL_CAPACITY = 64
            const val LOAD_FACTOR = 0.75f
        }
    }

    companion object {
        const val CACHE_DIR_NAME = "hiking_route_squares"

        /** Points held in memory across every square: a region's every level several times over. */
        const val MAXIMUM_HELD_POINTS = 1_500_000

        /** Squares held, however few points they have: a sea of squares with no routes is still a square each. */
        const val MAXIMUM_HELD_SQUARES = 400
        const val MAXIMUM_STORED_SQUARES = 600
        const val MAXIMUM_STORED_BYTES = 96L * 1024L * 1024L
        const val FAILED_RETRY_MILLIS = 60_000L
        const val STALE_AFTER_MILLIS = 30L * 24L * 60L * 60L * 1000L

        private const val FILE_EXTENSION = ".ohrs"
        private const val TEMPORARY_SUFFIX = ".tmp"
        private const val ARRIVAL_BUFFER = 64
        private const val RETRY_AFTER_HEADER = "Retry-After"
        private const val HTTP_OK = 200
        private const val HTTP_NO_CONTENT = 204
        private const val HTTP_NOT_FOUND = 404
        private const val HTTP_GONE = 410
    }
}
