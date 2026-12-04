package app.openhikes.core.map

import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.data.ReliefHeightsAnswer
import app.openhikes.core.data.ReliefSquaresSource
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.ReliefContours
import app.openhikes.core.model.ReliefHeights
import app.openhikes.core.model.TileAddress
import app.openhikes.core.network.TileNetworkPolicy
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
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
 * Factory producing unit-aware [GeometryTileProvider] instances that trace on-device Copernicus
 * DEM contours into crisp MapLibre GeoJSON line tiles.
 *
 * Shares the decoded elevation squares and sampled [ReliefHeights] LRU cache with
 * [OpenHikesReliefResourceProvider] so shading, contours, and contour figures compute heights once
 * per tile.
 */
@Singleton
internal class OpenHikesReliefContourTileProviderFactory @Inject constructor(
    private val reliefSquaresSource: ReliefSquaresSource,
    private val tileNetworkPolicy: TileNetworkPolicy,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher
) {
    fun create(distanceUnit: DistanceUnit): GeometryTileProvider = OpenHikesReliefContourTileProvider(
        reliefSquaresSource = reliefSquaresSource,
        tileNetworkPolicy = tileNetworkPolicy,
        unit = ReliefContours.Unit.fromDistanceUnit(distanceUnit),
        defaultDispatcher = defaultDispatcher
    )
}

internal class OpenHikesReliefContourTileProvider(
    private val reliefSquaresSource: ReliefSquaresSource,
    private val tileNetworkPolicy: TileNetworkPolicy,
    private val unit: ReliefContours.Unit,
    private val defaultDispatcher: CoroutineDispatcher
) : GeometryTileProvider {
    override suspend fun loadTile(tile: TileCoordinate): FeatureCollection<LineString, JsonObject> {
        val address = TileAddress(z = tile.zoomLevel, x = tile.x.toInt(), y = tile.y.toInt())
        val interval = if (address.isValid) {
            ReliefContours.Look.LIGHT.interval(zoom = address.z, unit = unit)
        } else {
            null
        }
        val heights = if (interval != null) {
            val allowNetwork = tileNetworkPolicy.allowsInteractiveRequests.value
            when (val answer = reliefSquaresSource.heights(address, allowNetwork = allowNetwork)) {
                is ReliefHeightsAnswer.Heights -> answer.heights
                is ReliefHeightsAnswer.Unavailable -> answer.partial
                ReliefHeightsAnswer.Unshaded -> null
            }
        } else {
            null
        }
        return if (interval == null || heights == null) {
            EMPTY_CONTOURS
        } else {
            withContext(defaultDispatcher) {
                buildContourFeatures(heights = heights, interval = interval)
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
            interval: ReliefContours.Interval
        ): FeatureCollection<LineString, JsonObject> {
            val runs = ReliefContours.lines(
                heights = heights,
                everyMeters = interval.everyMeters,
                indexEvery = interval.indexEvery
            )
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
                longitude = app.openhikes.core.model.Mercator.longitude(unitX),
                latitude = app.openhikes.core.model.Mercator.latitude(unitY.coerceIn(0.0, 1.0))
            )
        }
    }
}
