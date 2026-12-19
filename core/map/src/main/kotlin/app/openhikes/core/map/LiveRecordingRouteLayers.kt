package app.openhikes.core.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.RecordingTraceChunk
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.JsonObject
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.expressions.value.LineCap
import org.maplibre.compose.expressions.value.LineJoin
import org.maplibre.compose.layers.LineLayer
import org.maplibre.compose.sources.GeoJsonData
import org.maplibre.compose.sources.GeoJsonSource
import org.maplibre.compose.sources.rememberGeoJsonSource
import org.maplibre.compose.util.MaplibreComposable
import org.maplibre.spatialk.geojson.Feature
import org.maplibre.spatialk.geojson.FeatureCollection
import org.maplibre.spatialk.geojson.MultiLineString
import org.maplibre.spatialk.geojson.Position

internal data class LiveSealedGeoJsonSnapshot(
    val walkedData: GeoJsonData,
    val pausedData: GeoJsonData,
    val hasWalked: Boolean,
    val hasPaused: Boolean
)

/**
 * Caches GeoJSON [Position] lists for immutable sealed recording chunks by chunk ID so ordinary
 * appends and tail rematches touch zero sealed geometry, and sealing one new chunk converts only
 * that chunk instead of re-converting the entire prefix.
 */
internal class LiveSealedGeoJsonCache {
    private var lastSealedRevision: Long = Long.MIN_VALUE
    private var cachedChunkIds: List<Long> = emptyList()
    private val walkedPositionsByChunkId = LinkedHashMap<Long, List<List<Position>>>()
    private val pausedPositionsByChunkId = LinkedHashMap<Long, List<List<Position>>>()
    private var snapshot: LiveSealedGeoJsonSnapshot = EmptySealedSnapshot

    fun update(sealedChunks: List<RecordingTraceChunk>, sealedRevision: Long): LiveSealedGeoJsonSnapshot {
        if (sealedRevision == lastSealedRevision) {
            return snapshot
        }
        val incomingIds = sealedChunks.map { it.id }
        val isPrefixExtension = cachedChunkIds.size <= incomingIds.size &&
            cachedChunkIds.indices.all { cachedChunkIds[it] == incomingIds[it] }
        if (!isPrefixExtension) {
            walkedPositionsByChunkId.clear()
            pausedPositionsByChunkId.clear()
        }
        for (chunk in sealedChunks) {
            if (chunk.id !in walkedPositionsByChunkId) {
                walkedPositionsByChunkId[chunk.id] = toPositionLines(chunk.walkedSegments)
                pausedPositionsByChunkId[chunk.id] = toPositionLines(chunk.pausedSegments)
            }
        }
        val allWalkedLines = ArrayList<List<Position>>()
        val allPausedLines = ArrayList<List<Position>>()
        for (chunk in sealedChunks) {
            walkedPositionsByChunkId[chunk.id]?.let(allWalkedLines::addAll)
            pausedPositionsByChunkId[chunk.id]?.let(allPausedLines::addAll)
        }
        snapshot = LiveSealedGeoJsonSnapshot(
            walkedData = toMultiLineGeoJson(allWalkedLines),
            pausedData = toMultiLineGeoJson(allPausedLines),
            hasWalked = allWalkedLines.isNotEmpty(),
            hasPaused = allPausedLines.isNotEmpty()
        )
        cachedChunkIds = incomingIds
        lastSealedRevision = sealedRevision
        return snapshot
    }

    private companion object {
        val EmptyMultiLine: GeoJsonData = toMultiLineGeoJson(emptyList())
        val EmptySealedSnapshot = LiveSealedGeoJsonSnapshot(
            walkedData = EmptyMultiLine,
            pausedData = EmptyMultiLine,
            hasWalked = false,
            hasPaused = false
        )
    }
}

@Composable
@MaplibreComposable
internal fun LiveRecordingRouteLayers(liveOverlayState: StateFlow<MapRouteOverlay?>, outline: MapLineOutline) {
    val liveRoute by liveOverlayState.collectAsStateWithLifecycle()
    val current = liveRoute ?: return
    val liveGeometry = current.liveGeometry
    if (liveGeometry == null) {
        RouteOverlayLayers(routes = listOf(current), outline = outline)
    } else {
        ChunkedLiveRecordingLayers(route = current, geometry = liveGeometry, outline = outline)
    }
}

@Composable
@MaplibreComposable
private fun ChunkedLiveRecordingLayers(
    route: MapRouteOverlay,
    geometry: MapLiveRouteGeometry,
    outline: MapLineOutline
) {
    key(route.hikeId.value) {
        val plan = remember(
            route.tintHex,
            route.borderHex,
            route.widthDp,
            route.linePattern,
            route.isSelected,
            outline
        ) {
            buildWalkedRouteRenderPlan(route, outline)
        }
        val sealedCache = remember(route.hikeId.value) { LiveSealedGeoJsonCache() }
        val sealedSnapshot = remember(geometry.sealedRevision) {
            sealedCache.update(geometry.sealedChunks, geometry.sealedRevision)
        }
        val tailWalkedData = remember(geometry.tail) {
            buildMultiLineFeatureCollection(geometry.tail.walkedSegments)
        }
        val tailPausedData = remember(geometry.tail) {
            buildMultiLineFeatureCollection(geometry.tail.pausedSegments)
        }

        val sealedWalkedSource = rememberOptionalGeoJsonSource(sealedSnapshot.hasWalked, sealedSnapshot.walkedData)
        val tailWalkedSource = rememberOptionalGeoJsonSource(
            geometry.tail.walkedSegments.isNotEmpty(),
            tailWalkedData
        )
        val sealedPausedSource = rememberOptionalGeoJsonSource(sealedSnapshot.hasPaused, sealedSnapshot.pausedData)
        val tailPausedSource = rememberOptionalGeoJsonSource(
            geometry.tail.pausedSegments.isNotEmpty(),
            tailPausedData
        )

        val hikeKey = route.hikeId.value
        LiveWalkedBorderLayers(hikeKey, plan, sealedWalkedSource, tailWalkedSource)
        LiveWalkedStrokeLayers(hikeKey, plan, sealedWalkedSource, tailWalkedSource)
        LivePausedLayers(hikeKey, plan, sealedPausedSource, tailPausedSource)
    }
}

@Composable
@MaplibreComposable
private fun rememberOptionalGeoJsonSource(enabled: Boolean, data: GeoJsonData): GeoJsonSource? =
    if (enabled) rememberGeoJsonSource(data = data) else null

@Composable
@MaplibreComposable
private fun LiveWalkedBorderLayers(
    hikeKey: String,
    plan: WalkedRouteRenderPlan,
    sealedSource: GeoJsonSource?,
    tailSource: GeoJsonSource?
) {
    val borderColor = plan.borderColor
    val borderWidthDp = plan.borderWidthDp
    if (!plan.drawsLine || borderColor == null || borderWidthDp == null) return
    sealedSource?.let { source ->
        LineLayer(
            id = "route-sealed-border-$hikeKey",
            source = source,
            color = const(borderColor),
            width = const(borderWidthDp.dp),
            opacity = const(SELECTED_OPACITY),
            cap = const(plan.lineCap),
            join = const(LineJoin.Round),
            dasharray = plan.borderDashArray?.let { const(it) }
        )
    }
    tailSource?.let { source ->
        LineLayer(
            id = "route-tail-border-$hikeKey",
            source = source,
            color = const(borderColor),
            width = const(borderWidthDp.dp),
            opacity = const(SELECTED_OPACITY),
            cap = const(plan.lineCap),
            join = const(LineJoin.Round),
            dasharray = plan.borderDashArray?.let { const(it) }
        )
    }
}

@Composable
@MaplibreComposable
private fun LiveWalkedStrokeLayers(
    hikeKey: String,
    plan: WalkedRouteRenderPlan,
    sealedSource: GeoJsonSource?,
    tailSource: GeoJsonSource?
) {
    if (!plan.drawsLine) return
    sealedSource?.let { source ->
        LineLayer(
            id = "route-sealed-line-$hikeKey",
            source = source,
            color = const(plan.lineColor),
            width = const(plan.lineWidthDp.dp),
            opacity = const(SELECTED_OPACITY),
            cap = const(plan.lineCap),
            join = const(LineJoin.Round),
            dasharray = plan.lineDashArray?.let { const(it) }
        )
    }
    tailSource?.let { source ->
        LineLayer(
            id = "route-tail-line-$hikeKey",
            source = source,
            color = const(plan.lineColor),
            width = const(plan.lineWidthDp.dp),
            opacity = const(SELECTED_OPACITY),
            cap = const(plan.lineCap),
            join = const(LineJoin.Round),
            dasharray = plan.lineDashArray?.let { const(it) }
        )
    }
}

@Composable
@MaplibreComposable
private fun LivePausedLayers(
    hikeKey: String,
    plan: WalkedRouteRenderPlan,
    sealedSource: GeoJsonSource?,
    tailSource: GeoJsonSource?
) {
    sealedSource?.let { source ->
        LineLayer(
            id = "route-sealed-paused-$hikeKey",
            source = source,
            color = const(plan.lineColor),
            width = const(plan.lineWidthDp.dp),
            opacity = const(PAUSED_SEGMENT_OPACITY),
            cap = const(LineCap.Round),
            join = const(LineJoin.Round),
            dasharray = const(listOf<Number>(PAUSED_DASH_LENGTH, PAUSED_GAP_LENGTH))
        )
    }
    tailSource?.let { source ->
        LineLayer(
            id = "route-tail-paused-$hikeKey",
            source = source,
            color = const(plan.lineColor),
            width = const(plan.lineWidthDp.dp),
            opacity = const(PAUSED_SEGMENT_OPACITY),
            cap = const(LineCap.Round),
            join = const(LineJoin.Round),
            dasharray = const(listOf<Number>(PAUSED_DASH_LENGTH, PAUSED_GAP_LENGTH))
        )
    }
}

internal fun toPositionLines(segments: List<List<GeoCoordinate>>): List<List<Position>> =
    segments.mapNotNull { segment ->
        if (segment.size < 2) {
            null
        } else {
            segment.map { Position(longitude = it.longitude, latitude = it.latitude) }
        }
    }

internal fun toMultiLineGeoJson(lines: List<List<Position>>): GeoJsonData {
    val geometry = MultiLineString(lines)
    return GeoJsonData.Features(FeatureCollection(listOf(Feature<MultiLineString, JsonObject?>(geometry, null))))
}
