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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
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
 * - **From the tile server** as [SquareArchiveServer] says. A square that failed in any way is left for
 *   [SquareArchiveServer.FAILED_RETRY_MILLIS] before it is asked for again. With no `routes` archive
 *   listed, nothing is drawn.
 * - **Kept on disk** in the app's cache directory, which Android may clear: everything here is
 *   OpenStreetMap's and comes back with the next fetch. A kept square older than
 *   [STALE_AFTER_MILLIS] is fetched again when the network allows, and drawn as it is when it does not.
 *   So is an empty one an older version kept ([SquareFormat.isUnconfirmedEmpty]).
 * - **No suite reaches the server.** Under a UI-testing launch every square is empty, as the iOS
 *   app draws no layer under test.
 */
@Singleton
internal class HttpHikingRouteSquareDataSource @Inject constructor(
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

    /** Leaves every failed square alone for a while: tiles short of one ask again with no tap. */
    private val server =
        SquareArchiveServer(httpClient, archivesManager, tileNetworkPolicy, clock, leavesEveryFailure = true)
    private val directory = CacheDirectory(cacheDir, FILE_EXTENSION, clock)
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
        val isStale = allowNetwork && clock.nowEpochMillis() >= entry.staleAtEpochMillis
        return isStale &&
            server.refusal(TileNetworkPurpose.INTERACTIVE) { it.routes?.squareTileUrl(square) } == null
    }

    /** One square from disk or the network, shared by every tile that asks for it meanwhile. */
    private fun read(square: RouteSquare, allowNetwork: Boolean): Deferred<DrawnRouteSquare?> =
        inFlight.joinOrStartSharedFetch(square) {
            applicationScope.async(ioDispatcher, start = CoroutineStart.LAZY) {
                load(square, allowNetwork)
            }
        }

    private suspend fun load(square: RouteSquare, allowNetwork: Boolean): DrawnRouteSquare? {
        val name = RouteSquareGrid.recordName(square)
        val stored = readStored(name)
        val stale = stored?.takeIf { it.isStale }
        val fresh = stored?.takeUnless { it.isStale }
        val now = clock.nowEpochMillis()
        val fetched = if (fresh == null && allowNetwork) fetch(square, name) else null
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
        val answer = server.square(
            format = FORMAT,
            purpose = TileNetworkPurpose.INTERACTIVE,
            keep = { bytes -> keep(name, bytes) }
        ) { source -> source.routes?.squareTileUrl(square) }
        return (answer as? SquareAnswer.Found)?.square
    }

    private fun readStored(name: String): StoredSquare? {
        directory.open()
        val target = storedFile(name)?.takeIf { it.isFile } ?: return null
        val bytes = runCatching { target.readBytes() }.getOrNull()
        return bytes?.let(FORMAT::read)?.let { file ->
            val keptAt = target.lastModified()
            val isAged = clock.nowEpochMillis() - keptAt !in 0L..STALE_AFTER_MILLIS
            StoredSquare(
                file = file,
                isStale = isAged || FORMAT.isUnconfirmedEmpty(file, bytes),
                staleAtEpochMillis = keptAt + STALE_AFTER_MILLIS
            )
        }
    }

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

    private class StoredSquare(val file: RouteSquareFile, val isStale: Boolean, val staleAtEpochMillis: Long)

    /** A square in memory and when it is due to be read again online: at once for one drawn stale. */
    private class HeldSquare(val drawn: DrawnRouteSquare, val staleAtEpochMillis: Long)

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
        const val STALE_AFTER_MILLIS = 30L * 24L * 60L * 60L * 1000L

        private const val FILE_EXTENSION = ".ohrs"
        private const val ARRIVAL_BUFFER = 64
        private val FORMAT = SquareFormat(empty = RouteSquareFile.EMPTY, decode = RouteSquareFile::decode)
    }
}
