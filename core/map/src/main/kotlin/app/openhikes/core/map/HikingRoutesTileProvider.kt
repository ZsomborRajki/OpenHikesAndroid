package app.openhikes.core.map

import androidx.compose.ui.graphics.asImageBitmap
import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.model.RouteSquare
import app.openhikes.core.model.TileAddress
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.network.HikingRouteSquareDataSource
import app.openhikes.core.network.HikingRouteSquaresAnswer
import app.openhikes.core.network.TileNetworkPolicy
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import org.maplibre.compose.map.MissingImageResolver
import org.maplibre.compose.map.ResolvedStyleImage
import org.maplibre.compose.sources.GeometryTileProvider
import org.maplibre.compose.sources.TileCoordinate
import org.maplibre.spatialk.geojson.FeatureCollection
import org.maplibre.spatialk.geojson.Geometry

/**
 * The hiking-routes layer's [GeometryTileProvider]: each 512-pixel tile drawn from OpenHikes's own
 * route squares, never from a raster tile server.
 *
 * **A tile waits for every square it overlaps** ([HikingRoutesTileFeatures.neededSquares]). It
 * suspends on MapLibre's tile worker, never on a render thread, while [HikingRouteSquareDataSource]
 * reads them from memory, disk, or the network the interactive tile policy allows; and a tile that
 * cannot have all of them is drawn empty rather than with a line stopping at a square's edge, and is
 * remembered so [collectInvalidations] can have it drawn again.
 *
 * **[TILES_DRAWN_AT_ONCE] tiles are drawn at a time**, on a phone with any number of cores, since
 * zooming out asks for every tile and square of the new zoom together. A tile has its turn from
 * before it is handed its squares until it is written as text ([takeTurn]), so one that waits holds
 * neither squares that memory has since let go nor lines not yet written. It waits for the network
 * before its turn, never in it: a tile whose squares are on the phone is not held up by one whose
 * squares are slow to come.
 */
@Singleton
internal class HikingRoutesTileProvider @Inject constructor(
    private val squares: HikingRouteSquareDataSource,
    private val tileNetworkPolicy: TileNetworkPolicy,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher
) : GeometryTileProvider {
    private val retries = HikingRoutesTileRetries()
    private val turns = Semaphore(TILES_DRAWN_AT_ONCE)

    /** Measures a sign as [HikingRouteSignRenderer] draws it, which is the same at every density. */
    private val signMeasure = HikingRouteSignRenderer(density = 1f)

    override suspend fun loadTile(tile: TileCoordinate): FeatureCollection<Geometry, JsonObject> =
        loadTile(tile.toTileAddress())

    /** The tile at [address], drawn in a turn that ends with the coroutine this is called in ([takeTurn]). */
    suspend fun loadTile(address: TileAddress): FeatureCollection<Geometry, JsonObject> {
        val needed = if (address.isValid) HikingRoutesTileFeatures.neededSquares(address) else emptyList()
        if (needed.isEmpty()) return HikingRoutesTileFeatures.EMPTY
        val allowNetwork = tileNetworkPolicy.awaitDecision(TileNetworkPurpose.INTERACTIVE).isAllowed
        squares.fetchMissing(needed, allowNetwork)
        takeTurn()
        return when (val answer = squares.squares(needed, allowNetwork)) {
            HikingRouteSquaresAnswer.Unavailable -> {
                retries.markIncomplete(address, needed.toSet())
                HikingRoutesTileFeatures.EMPTY
            }
            is HikingRouteSquaresAnswer.Squares -> {
                retries.markComplete(address)
                withContext(defaultDispatcher) {
                    HikingRoutesTileFeatures.build(address, answer.squares, signMeasure)
                }
            }
        }
    }

    /**
     * Waits for one of the [TILES_DRAWN_AT_ONCE] turns and keeps it until the calling coroutine ends,
     * drawn, failed or cancelled. MapLibre Compose starts a coroutine for each tile it asks for, and
     * writes the tile as GeoJSON text in it after [loadTile] returns (`MlnFfiTileRequestCoordinator`
     * 0.20.0), which takes as much memory as drawing it. `HikingRoutesTileTurnsInstrumentedTest` draws
     * a map through the library itself, and fails on a version whose requests keep their turns.
     */
    private suspend fun takeTurn() {
        turns.acquire()
        currentCoroutineContext().job.invokeOnCompletion { turns.release() }
    }

    /**
     * Draws each sign MapLibre asks the layer for by image id ([HikingRouteSignImage]) at [density]
     * pixels a dp, off the main thread; any other missing image is not the layer's.
     */
    fun signImageResolver(density: Float): MissingImageResolver {
        val renderer = HikingRouteSignRenderer(density)
        return MissingImageResolver { request ->
            HikingRouteSignImage.sign(request.id)?.let { sign ->
                withContext(defaultDispatcher) { ResolvedStyleImage.fromBitmap(renderer.render(sign).asImageBitmap()) }
            }
        }
    }

    /**
     * Has every tile drawn empty for want of a square drawn again ([onInvalidate]) when one of its
     * squares arrives, when the network comes back, and a minute after it was drawn, while the
     * network allows. Runs until cancelled.
     */
    suspend fun collectInvalidations(liveMap: LiveMapTileRetries, onInvalidate: (TileAddress) -> Unit) {
        retries.collect(
            liveMap = liveMap,
            arrivals = squares.arrivals,
            networkAllowed = tileNetworkPolicy.allowsInteractiveRequests,
            onInvalidate = onInvalidate
        )
    }

    private companion object {
        const val TILES_DRAWN_AT_ONCE = 2
    }
}

/**
 * The tiles a [HikingRoutesTileProvider] drew empty for want of a square, and when to ask for each
 * again. Invalidation waits until the map is visible. It includes tiles that have scrolled away:
 * only then does MapLibre forget an empty answer and ask again once the tile is shown.
 */
internal class HikingRoutesTileRetries(private val retryAfter: Duration = RETRY_AFTER_MILLIS.milliseconds) {
    private class Pending(val squares: Set<RouteSquare>) {
        var squareArrived = false
        var networkDue = false
    }

    private val lock = Any()
    private val pending = object : LinkedHashMap<TileAddress, Pending>(
        MAX_TRACKED_TILES + 1,
        LOAD_FACTOR,
        true
    ) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<TileAddress, Pending>?): Boolean =
            size > MAX_TRACKED_TILES
    }
    private val marked = Channel<Unit>(Channel.CONFLATED)

    fun markIncomplete(tile: TileAddress, squares: Set<RouteSquare>) {
        synchronized(lock) { pending[tile] = Pending(squares) }
        marked.trySend(Unit)
    }

    fun markComplete(tile: TileAddress) {
        synchronized(lock) { pending.remove(tile) }
    }

    suspend fun collect(
        liveMap: LiveMapTileRetries,
        arrivals: Flow<Set<RouteSquare>>,
        networkAllowed: StateFlow<Boolean>,
        onInvalidate: (TileAddress) -> Unit
    ) = coroutineScope {
        // Arrivals are not replayed and the timer can expire under a covering screen. Keep
        // their decisions with the bounded pending entries until the map can use them.
        val changed = Channel<Unit>(Channel.CONFLATED)
        fun note(update: (Pending) -> Unit) {
            synchronized(lock) { pending.values.forEach(update) }
            changed.trySend(Unit)
        }
        launch {
            arrivals.collect { arrived ->
                note { if (it.squares.any(arrived::contains)) it.squareArrived = true }
            }
        }
        launch {
            networkAllowed.drop(1).filter { it }.collect { note { entry -> entry.networkDue = true } }
        }
        launch {
            while (true) {
                marked.receive()
                // Waits out the minute, however many tiles are marked meanwhile; one marked after the
                // wait starts is drawn again with the rest, a little early, and marks itself again
                // when its square has not come. Offline, they wait for the network instead.
                delay(retryAfter)
                if (networkAllowed.value) note { it.networkDue = true }
            }
        }
        while (true) {
            // Check visibility after each wakeup, before removing anything. A queued wakeup can
            // run after the last map leaves but before a visibility collector hears about it.
            liveMap.awaitInSight()
            takeWhere { it.squareArrived || (it.networkDue && networkAllowed.value) }.forEach(onInvalidate)
            changed.receive()
        }
    }

    private fun takeWhere(predicate: (Pending) -> Boolean): List<TileAddress> = synchronized(lock) {
        val taken = pending.filterValues(predicate).keys.toList()
        taken.forEach(pending::remove)
        taken
    }

    companion object {
        /** A square that failed is left this long by its source, so the tile asks again just after. */
        const val RETRY_AFTER_MILLIS = 61_000L
        private const val MAX_TRACKED_TILES = 64
        private const val LOAD_FACTOR = 0.75f
    }
}
