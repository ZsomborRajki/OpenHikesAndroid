package app.openhikes.core.network

import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.hikingroutes.DrawnRouteSquare
import app.openhikes.core.common.hikingroutes.RouteSquareFile
import app.openhikes.core.model.RouteSquare
import app.openhikes.core.model.RouteSquareGrid
import app.openhikes.core.model.TileNetworkPurpose
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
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
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.OkHttpClient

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
    /** Squares now in memory, including stale disk copies after a network failure. Empty tiles can ask again. */
    val arrivals: Flow<Set<RouteSquare>>

    /**
     * Returns once each of [squares] that has to come from the network has come, or has failed. It
     * hands none over: a tile waits here for the network with no square of its own in memory, and
     * then asks for its [squares].
     */
    suspend fun fetchMissing(squares: List<RouteSquare>, allowNetwork: Boolean)

    /**
     * Every one of [squares] from memory, from disk, and (when [allowNetwork]) from the tile
     * server, or [HikingRouteSquaresAnswer.Unavailable] when any of them cannot be read now.
     */
    suspend fun squares(squares: List<RouteSquare>, allowNetwork: Boolean): HikingRouteSquaresAnswer
}

/**
 * Production [HikingRouteSquareDataSource].
 *
 * - **From the tile server** as [SquareArchiveServer] says. A square that failed in any way is left for
 *   [SquareArchiveServer.FAILED_RETRY_MILLIS] before it is asked for again. With no `routes` archive
 *   listed, nothing is drawn.
 * - **Kept on disk** in the app's cache directory, which Android may clear: everything here is
 *   OpenStreetMap's and comes back with the next fetch. A kept square older than
 *   [STALE_AFTER_MILLIS] is fetched again when the network allows, and drawn as it is when it does not.
 *   So is an empty one an older version kept ([SquareFormat.isUnconfirmedEmpty]).
 * - **Bounded in memory**, for a map zoomed out over a country, whose tiles ask for a dozen squares of
 *   100,000 ways at once. [MAXIMUM_DECODED_AT_ONCE] squares are decoded at a time, each straight into
 *   the lines drawn, so no decoded file waits in memory for its turn; no more downloads wait for that
 *   than [SquareArchiveServer] has requests; an aged square is read only when no newer one comes; and
 *   the squares held are counted in bytes ([MAXIMUM_HELD_BYTES]).
 * - **No suite reaches the server.** Under a UI-testing launch every square is empty, as the iOS
 *   app draws no layer under test.
 */
@Singleton
internal open class HttpHikingRouteSquareDataSource @Inject constructor(
    @TileOkHttpClient httpClient: OkHttpClient,
    archivesManager: VectorTileArchivesManager,
    tileNetworkPolicy: TileNetworkPolicy,
    private val clock: OpenHikesClock,
    private val launchConfigHolder: LaunchConfigHolder,
    @HikingRouteSquaresDir cacheDir: File,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    @ApplicationScope private val applicationScope: CoroutineScope
) : HikingRouteSquareDataSource {
    private val held = HeldSquares()
    private val inFlight = ConcurrentHashMap<RouteSquare, Deferred<DrawnRouteSquare?>>()
    private val decodeGate = Semaphore(MAXIMUM_DECODED_AT_ONCE)

    /** Leaves every failed square alone for a while: tiles short of one ask again with no tap. */
    private val server = SquareArchiveServer(
        httpClient,
        archivesManager,
        tileNetworkPolicy,
        clock,
        leavesEveryFailure = true,
        decodeGate = decodeGate
    )
    private val directory = CacheDirectory(cacheDir, FILE_EXTENSION, clock)
    private val arrivalEvents = MutableSharedFlow<Set<RouteSquare>>(
        extraBufferCapacity = ARRIVAL_BUFFER,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )

    override val arrivals: Flow<Set<RouteSquare>> = arrivalEvents.asSharedFlow()

    override suspend fun fetchMissing(squares: List<RouteSquare>, allowNetwork: Boolean) {
        if (!allowNetwork || launchConfigHolder.current.value.isUiTesting) return
        // Each read is waited for in a coroutine of its own, which lets its square go as it comes.
        coroutineScope {
            for (square in squares) {
                val entry = held[square]
                if (entry == null || isDueForRefresh(square, entry, allowNetwork = true)) {
                    launch(ioDispatcher) {
                        if (entry != null || isOnlyOnline(square)) read(square, allowNetwork = true).await()
                    }
                }
            }
        }
    }

    /** Whether [square] is not on disk, or is past its age there, and the tile server may be asked for it now. */
    private fun isOnlyOnline(square: RouteSquare): Boolean {
        val file = storedFile(RouteSquareGrid.recordName(square))?.takeIf { it.isFile }
        return (file == null || isAged(file)) && mayBeAskedFor(square)
    }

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

    private fun isDueForRefresh(square: RouteSquare, entry: HeldSquare, allowNetwork: Boolean): Boolean =
        allowNetwork && clock.nowEpochMillis() >= entry.staleAtEpochMillis && mayBeAskedFor(square)

    private fun mayBeAskedFor(square: RouteSquare): Boolean =
        server.refusal(TileNetworkPurpose.INTERACTIVE) { it.routes?.squareTileUrl(square) } == null

    /** One square from disk or the network, shared by every tile that asks for it meanwhile. */
    private fun read(square: RouteSquare, allowNetwork: Boolean): Deferred<DrawnRouteSquare?> =
        inFlight.joinOrStartSharedFetch(square) {
            applicationScope.async(ioDispatcher, start = CoroutineStart.LAZY) {
                load(square, allowNetwork)
            }
        }

    private suspend fun load(square: RouteSquare, allowNetwork: Boolean): DrawnRouteSquare? {
        directory.open()
        val name = RouteSquareGrid.recordName(square)
        val file = storedFile(name)?.takeIf { it.isFile }
        // An aged square is read only when no newer one comes, so the two are never both decoded.
        val readLast = file?.takeIf { allowNetwork && isAged(it) }
        val stored = if (readLast == null) file?.let { readStored(square, it) } else null
        if (stored != null && !stored.isStale) {
            held.put(square, HeldSquare(stored.drawn, stored.staleAtEpochMillis))
            return stored.drawn
        }
        val now = clock.nowEpochMillis()
        val fetched = if (allowNetwork) fetch(square, name) else null
        val drawn = fetched ?: stored?.drawn ?: readLast?.let { agedCopy(square, it) }
        if (drawn != null) {
            held.put(square, HeldSquare(drawn, if (fetched != null) now + STALE_AFTER_MILLIS else now))
            arrivalEvents.tryEmit(setOf(square))
        }
        return drawn
    }

    private suspend fun agedCopy(square: RouteSquare, file: File): DrawnRouteSquare? =
        held[square]?.drawn ?: readStored(square, file)?.drawn

    /** The square from the server, kept on disk, or `null` when it could not be read. */
    private suspend fun fetch(square: RouteSquare, name: String): DrawnRouteSquare? {
        val answer = server.square(
            format = format(square),
            purpose = TileNetworkPurpose.INTERACTIVE,
            keep = { bytes -> keep(name, bytes) }
        ) { source -> source.routes?.squareTileUrl(square) }
        return (answer as? SquareAnswer.Found)?.square
    }

    private suspend fun readStored(square: RouteSquare, file: File): StoredSquare? = decodeGate.withPermit {
        val format = format(square)
        val bytes = try {
            file.readBytes()
        } catch (_: IOException) {
            null
        }
        bytes?.let(format::read)?.let { drawn ->
            StoredSquare(
                drawn = drawn,
                isStale = isAged(file) || format.isUnconfirmedEmpty(drawn, bytes),
                staleAtEpochMillis = file.lastModified() + STALE_AFTER_MILLIS
            )
        }
    }

    private fun isAged(file: File): Boolean = clock.nowEpochMillis() - file.lastModified() !in 0L..STALE_AFTER_MILLIS

    /** [square]'s bytes read straight into the lines drawn: the file is let go before the next is read. */
    private fun format(square: RouteSquare) = SquareFormat(empty = DrawnRouteSquare.EMPTY) { bytes ->
        val file = decode(bytes)
        if (file == RouteSquareFile.EMPTY) DrawnRouteSquare.EMPTY else DrawnRouteSquare.from(file, square)
    }

    /** Open so a test can see how many squares are decoded at once. */
    protected open fun decode(bytes: ByteArray): RouteSquareFile = RouteSquareFile.decode(bytes)

    /**
     * Keeps the square on disk, with the [MAXIMUM_STORED_SQUARES] fetched most recently, and no more
     * than [MAXIMUM_STORED_BYTES].
     */
    private fun keep(name: String, bytes: ByteArray) {
        if (storedFile(name) == null) return
        directory.write(name, bytes)
        directory.trim(maxFiles = MAXIMUM_STORED_SQUARES, maxBytes = MAXIMUM_STORED_BYTES)
    }

    /** Only a name that is one of this generation's squares ever becomes a path. */
    private fun storedFile(name: String): File? = RouteSquareGrid.squareNamed(name)?.let { directory.file(name) }

    private class StoredSquare(val drawn: DrawnRouteSquare, val isStale: Boolean, val staleAtEpochMillis: Long)

    /** A square in memory and when it is due to be read again online: at once for one drawn stale. */
    private class HeldSquare(val drawn: DrawnRouteSquare, val staleAtEpochMillis: Long)

    /**
     * The squares in memory, the one drawn longest ago let go first once more than
     * [MAXIMUM_HELD_BYTES] or [MAXIMUM_HELD_SQUARES] squares are held. Counted afresh at each square
     * put in, since a square held grows by the signs placed as it is drawn at another zoom.
     */
    private class HeldSquares {
        private val squares = LinkedHashMap<RouteSquare, HeldSquare>(INITIAL_CAPACITY, LOAD_FACTOR, true)

        @Synchronized
        operator fun get(square: RouteSquare): HeldSquare? = squares[square]

        @Synchronized
        fun put(square: RouteSquare, held: HeldSquare) {
            squares[square] = held
            var bytes = squares.values.sumOf { it.drawn.byteCount }
            val iterator = squares.entries.iterator()
            while ((bytes > MAXIMUM_HELD_BYTES || squares.size > MAXIMUM_HELD_SQUARES) && squares.size > 1) {
                val eldest = iterator.next()
                bytes -= eldest.value.drawn.byteCount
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

        /**
         * The lines and signs held in memory across every square: a region's every level several times
         * over, or the sixteen overview squares of a map zoomed out over Germany and the Alps (31 MB).
         */
        const val MAXIMUM_HELD_BYTES = 32L * 1024L * 1024L

        /** Squares decoded at a time: each takes several times its lines' size while it is. */
        const val MAXIMUM_DECODED_AT_ONCE = 2

        /** Squares held, however few points they have: a sea of squares with no routes is still a square each. */
        const val MAXIMUM_HELD_SQUARES = 400
        const val MAXIMUM_STORED_SQUARES = 600
        const val MAXIMUM_STORED_BYTES = 96L * 1024L * 1024L
        const val STALE_AFTER_MILLIS = 30L * 24L * 60L * 60L * 1000L

        private const val FILE_EXTENSION = ".ohrs"
        private const val ARRIVAL_BUFFER = 64
    }
}
