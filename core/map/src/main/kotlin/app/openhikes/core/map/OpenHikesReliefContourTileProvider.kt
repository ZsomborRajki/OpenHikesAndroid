package app.openhikes.core.map

import android.os.SystemClock
import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.data.ReliefHeightsAnswer
import app.openhikes.core.data.ReliefSquaresSource
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.ElevationSquare
import app.openhikes.core.model.Mercator
import app.openhikes.core.model.ReliefContours
import app.openhikes.core.model.ReliefHeights
import app.openhikes.core.model.TileAddress
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.network.TileNetworkPolicy
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.maplibre.compose.sources.GeometryTileProvider
import org.maplibre.compose.sources.TileCoordinate
import org.maplibre.spatialk.geojson.Feature
import org.maplibre.spatialk.geojson.FeatureCollection
import org.maplibre.spatialk.geojson.LineString
import org.maplibre.spatialk.geojson.Position

/**
 * Factory producing unit-aware [OpenHikesReliefContourTileProvider] instances that trace on-device
 * Copernicus DEM contours into crisp MapLibre GeoJSON line tiles.
 *
 * Shares the decoded elevation squares and sampled [ReliefHeights] LRU cache with
 * [OpenHikesReliefResourceProvider] so shading, contours, and contour figures compute heights once
 * per tile.
 */
@Singleton
internal class OpenHikesReliefContourTileProviderFactory @Inject constructor(
    private val reliefSquaresSource: ReliefSquaresSource,
    private val tileNetworkPolicy: TileNetworkPolicy,
    private val missingTiles: MissingReliefTiles,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher
) {
    fun create(distanceUnit: DistanceUnit): OpenHikesReliefContourTileProvider = OpenHikesReliefContourTileProvider(
        reliefSquaresSource = reliefSquaresSource,
        tileNetworkPolicy = tileNetworkPolicy,
        missingTiles = missingTiles,
        unit = ReliefContours.Unit.fromDistanceUnit(distanceUnit),
        defaultDispatcher = defaultDispatcher
    )

    /** This factory for pictures of the map, whose missing tiles are not the live map's. */
    fun forPictures() = OpenHikesReliefContourTileProviderFactory(
        reliefSquaresSource = reliefSquaresSource,
        tileNetworkPolicy = tileNetworkPolicy,
        missingTiles = MissingReliefTiles(),
        defaultDispatcher = defaultDispatcher
    )
}

internal class OpenHikesReliefContourTileProvider(
    private val reliefSquaresSource: ReliefSquaresSource,
    private val tileNetworkPolicy: TileNetworkPolicy,
    private val missingTiles: MissingReliefTiles,
    private val unit: ReliefContours.Unit,
    private val defaultDispatcher: CoroutineDispatcher,
    nowMs: () -> Long = SystemClock::elapsedRealtime
) : GeometryTileProvider {
    private val retryTracker = ContourTileRetryTracker(nowMs = nowMs)

    override suspend fun loadTile(tile: TileCoordinate): FeatureCollection<LineString, JsonObject> {
        val address = TileAddress(z = tile.zoomLevel, x = tile.x.toInt(), y = tile.y.toInt())
        val interval = if (address.isValid) {
            OpenHikesReliefContourSpec.interval(zoom = address.z, unit = unit)
        } else {
            null
        }
        val heights = if (interval != null) {
            resolveHeights(tile = tile, address = address)
        } else {
            retryTracker.markComplete(tile)
            null
        }
        return if (interval == null || heights == null) {
            EMPTY_CONTOURS
        } else {
            withContext(defaultDispatcher) {
                buildContourFeatures(heights = heights, unit = unit)
            }
        }
    }

    /**
     * Observes newly fetched elevation squares and bounded backoff retry deadlines, invoking
     * [onInvalidate] for visible contour tiles that previously loaded empty or partial due to a
     * transient elevation failure while connected.
     */
    suspend fun collectInvalidations(
        isTileVisible: (TileCoordinate) -> Boolean,
        onInvalidate: (TileCoordinate) -> Unit
    ) {
        retryTracker.collectInvalidations(
            availableSquares = reliefSquaresSource.availableSquares,
            isNetworkAllowed = { tileNetworkPolicy.decide(TileNetworkPurpose.INTERACTIVE).isAllowed },
            isTileVisible = isTileVisible,
            onInvalidate = onInvalidate
        )
    }

    private suspend fun resolveHeights(tile: TileCoordinate, address: TileAddress): ReliefHeights? {
        val missing = missingTiles.live
        val asked = missing.asked()
        val allowNetwork = tileNetworkPolicy.awaitDecision(TileNetworkPurpose.INTERACTIVE).isAllowed
        return when (val answer = reliefSquaresSource.heights(address, allowNetwork = allowNetwork)) {
            is ReliefHeightsAnswer.Heights -> {
                retryTracker.markComplete(tile)
                answer.heights
            }
            is ReliefHeightsAnswer.Unavailable -> {
                missing.note(asked)
                if (allowNetwork) {
                    retryTracker.markIncomplete(
                        tile = tile,
                        requiredSquares = ReliefHeights.squaresUnder(address).toSet()
                    )
                } else {
                    retryTracker.markComplete(tile)
                }
                answer.partial
            }
            ReliefHeightsAnswer.Unshaded -> {
                retryTracker.markComplete(tile)
                null
            }
        }
    }

    internal companion object {
        const val CONTOUR_KIND_PROPERTY = "contour_kind"
        const val KIND_PLAIN = "plain"
        const val KIND_INDEX = "index"

        private val EMPTY_CONTOURS = FeatureCollection<LineString, JsonObject>(emptyList())
        private val PLAIN_PROPS = buildJsonObject { put(CONTOUR_KIND_PROPERTY, JsonPrimitive(KIND_PLAIN)) }
        private val INDEX_PROPS = buildJsonObject { put(CONTOUR_KIND_PROPERTY, JsonPrimitive(KIND_INDEX)) }

        internal fun buildContourFeatures(
            heights: ReliefHeights,
            unit: ReliefContours.Unit
        ): FeatureCollection<LineString, JsonObject> {
            val runs = OpenHikesReliefContourSpec.traceContours(heights = heights, unit = unit)
            if (runs.isEmpty()) return EMPTY_CONTOURS
            val frame = ReliefHeights.Frame(tile = heights.tile, side = heights.side, margin = heights.margin)
            val features = ArrayList<Feature<LineString, JsonObject>>(runs.size)
            for (run in runs) {
                if (run.points.size < 2) continue
                val capacity = run.points.size + if (run.isClosed) 1 else 0
                val positions = ArrayList<Position>(capacity)
                for (pt in run.points) {
                    positions.add(samplePointToPosition(frame, pt))
                }
                if (run.isClosed) {
                    positions.add(positions.first())
                }
                features.add(
                    Feature(
                        geometry = LineString(positions),
                        properties = if (run.isIndex) INDEX_PROPS else PLAIN_PROPS
                    )
                )
            }
            return FeatureCollection(features)
        }

        private fun samplePointToPosition(frame: ReliefHeights.Frame, point: ReliefContours.Point): Position {
            // A sample center is +0.5 into the sample cell; ReliefContours coordinates are in sample-center space.
            val unitX = (
                frame.tile.x.toDouble() * frame.side +
                    (point.x.toDouble() - frame.margin.toDouble()) +
                    ReliefHeights.Frame.MIDDLE
                ) / frame.worldSamples
            val unitY = (
                frame.tile.y.toDouble() * frame.side +
                    (point.y.toDouble() - frame.margin.toDouble()) +
                    ReliefHeights.Frame.MIDDLE
                ) / frame.worldSamples
            return Position(
                longitude = Mercator.longitude(unitX),
                latitude = Mercator.latitude(unitY.coerceIn(0.0, 1.0))
            )
        }
    }
}

/**
 * Tracks incomplete contour tiles (empty or partial after transient remote DEM failures) so they
 * can be invalidated immediately when a missing square arrives or retried with bounded exponential
 * backoff while still visible in the viewport.
 */
internal class ContourTileRetryTracker(private val nowMs: () -> Long) {
    private val lock = Any()
    private val pending = object : LinkedHashMap<TileCoordinate, PendingTile>(
        MAX_TRACKED_TILES + 1,
        MAP_LOAD_FACTOR,
        true
    ) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<TileCoordinate, PendingTile>?): Boolean =
            size > MAX_TRACKED_TILES
    }
    private val scheduleSignal = Channel<Unit>(Channel.CONFLATED)

    fun markComplete(tile: TileCoordinate) {
        synchronized(lock) {
            pending.remove(tile)
        }
    }

    fun markIncomplete(tile: TileCoordinate, requiredSquares: Set<ElevationSquare>) {
        synchronized(lock) {
            val nextAttempts = (pending[tile]?.attempts ?: 0) + 1
            val nextRetryAtMs = if (nextAttempts <= MAX_RETRY_ATTEMPTS) {
                nowMs() + (INITIAL_BACKOFF_MS shl (nextAttempts - 1))
            } else {
                null
            }
            pending[tile] = PendingTile(
                requiredSquares = requiredSquares,
                attempts = nextAttempts,
                nextRetryAtMs = nextRetryAtMs
            )
        }
        scheduleSignal.trySend(Unit)
    }

    suspend fun collectInvalidations(
        availableSquares: Flow<Set<ElevationSquare>>,
        isNetworkAllowed: () -> Boolean,
        isTileVisible: (TileCoordinate) -> Boolean,
        onInvalidate: (TileCoordinate) -> Unit
    ) {
        coroutineScope {
            launch {
                availableSquares.collect { arrived ->
                    if (arrived.isEmpty()) return@collect
                    val matching = removeMatchingTiles(arrived)
                    for (tile in matching) {
                        if (isTileVisible(tile)) {
                            onInvalidate(tile)
                        }
                    }
                }
            }
            launch {
                runBoundedRetryLoop(isNetworkAllowed, isTileVisible, onInvalidate)
            }
        }
    }

    private suspend fun runBoundedRetryLoop(
        isNetworkAllowed: () -> Boolean,
        isTileVisible: (TileCoordinate) -> Boolean,
        onInvalidate: (TileCoordinate) -> Unit
    ) {
        while (true) {
            scheduleSignal.tryReceive()
            val earliest = earliestRetryDeadlineMs()
            val waitMs = if (earliest != null) earliest - nowMs() else null
            when {
                earliest == null -> scheduleSignal.receive()
                waitMs != null && waitMs > 0L -> withTimeoutOrNull(waitMs) { scheduleSignal.receive() }
                else -> dispatchDueRetries(isNetworkAllowed, isTileVisible, onInvalidate)
            }
        }
    }

    private fun dispatchDueRetries(
        isNetworkAllowed: () -> Boolean,
        isTileVisible: (TileCoordinate) -> Boolean,
        onInvalidate: (TileCoordinate) -> Unit
    ) {
        val dueTiles = popDueRetries(nowMs())
        for (tile in dueTiles) {
            if (isNetworkAllowed() && isTileVisible(tile)) {
                onInvalidate(tile)
            } else {
                markComplete(tile)
            }
        }
    }

    private fun earliestRetryDeadlineMs(): Long? = synchronized(lock) {
        var earliest: Long? = null
        for (entry in pending.values) {
            val retryAt = entry.nextRetryAtMs ?: continue
            if (earliest == null || retryAt < earliest) {
                earliest = retryAt
            }
        }
        earliest
    }

    private fun popDueRetries(currentMs: Long): List<TileCoordinate> = synchronized(lock) {
        val due = ArrayList<TileCoordinate>()
        // Through the entry, not `pending[tile] = ...`: in an access-ordered map a put moves the
        // entry to the end, and the next step of this loop would throw.
        for (entry in pending.entries) {
            val retryAt = entry.value.nextRetryAtMs
            if (retryAt != null && retryAt <= currentMs) {
                due.add(entry.key)
                entry.setValue(entry.value.copy(nextRetryAtMs = null))
            }
        }
        due
    }

    private fun removeMatchingTiles(arrived: Set<ElevationSquare>): List<TileCoordinate> = synchronized(lock) {
        val matching = ArrayList<TileCoordinate>()
        val iterator = pending.entries.iterator()
        while (iterator.hasNext()) {
            val (tile, state) = iterator.next()
            if (state.requiredSquares.any { it in arrived }) {
                matching.add(tile)
                iterator.remove()
            }
        }
        matching
    }

    private data class PendingTile(
        val requiredSquares: Set<ElevationSquare>,
        val attempts: Int,
        val nextRetryAtMs: Long?
    )

    companion object {
        const val MAX_RETRY_ATTEMPTS = 4
        const val INITIAL_BACKOFF_MS = 2_000L
        private const val MAX_TRACKED_TILES = 32
        private const val MAP_LOAD_FACTOR = 0.75f
    }
}
