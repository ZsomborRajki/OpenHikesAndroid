package app.openhikes.core.map

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.plus
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikerPosition
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.serialization.json.JsonObject
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.expressions.dsl.image
import org.maplibre.compose.layers.SymbolLayer
import org.maplibre.compose.map.MapState
import org.maplibre.compose.overlay.MapOverlayScope
import org.maplibre.compose.sources.GeoJsonData
import org.maplibre.compose.sources.rememberGeoJsonSource
import org.maplibre.compose.util.MaplibreComposable
import org.maplibre.spatialk.geojson.Feature
import org.maplibre.spatialk.geojson.FeatureCollection
import org.maplibre.spatialk.geojson.Point
import org.maplibre.spatialk.geojson.Position

/**
 * How far the time-left capsule keeps from the hiker's dot: the dot's own radius and a little air.
 */
private val HikerDotClearance = 16.dp

private const val WALK_TIME_LEFT_SHIELD_LAYER_ID = "walk-time-left-shield"

/**
 * What the time-left capsule drawn over the map and the map's own place names share: how big the
 * capsule is, and whether it is shown. See [WalkTimeLeftShieldLayer].
 */
@Stable
internal class WalkTimeLeftPlacement {
    /** The capsule's measured size, or `null` before it is first laid out. */
    var bubbleSize: DpSize? by mutableStateOf(null)

    /** Whether the capsule stands clear of the hiker's dot, and so is shown. */
    var clearsHikerDot: Boolean by mutableStateOf(true)
}

/**
 * The time left on the walk under way, in a capsule centered on its point of the walked line.
 *
 * Collected here, a leaf of the map's overlay, so a fix moving the capsule recomposes nothing else;
 * the map places it at its coordinate as the camera moves. It is left out, for sight and for
 * TalkBack alike, while it would cover the hiker's dot ([walkTimeLeftCoversDot]), and it is offered
 * to accessibility services only while all of it shows in the usable map, clear of the chrome and
 * the sheet ([accessibleMapMarker]): under the sheet, the hike's screen already states the time.
 */
@Composable
internal fun MapOverlayScope.WalkTimeLeftOverlay(
    mapState: MapState,
    walkTimeLeftState: StateFlow<MapWalkTimeLeft?>,
    hikerPositionState: StateFlow<HikerPosition?>,
    placement: WalkTimeLeftPlacement,
    viewportPadding: PaddingValues,
    cameraFocusPadding: PaddingValues,
    sheetTopProvider: () -> Float
) {
    val mark by walkTimeLeftState.collectAsStateWithLifecycle()
    val current = mark ?: return
    val density = LocalDensity.current
    val targets = remember { MapMarkerTargets() }
    TrackSheetTop(targets = targets, sheetTopProvider = sheetTopProvider)
    TrackHikerDotClearance(
        mapState = mapState,
        anchor = current.coordinate,
        hikerPositionState = hikerPositionState,
        placement = placement
    )
    val usablePadding = remember(viewportPadding, cameraFocusPadding) { viewportPadding + cameraFocusPadding }
    val isShown = placement.clearsHikerDot
    val spoken = walkTimeLeftSpokenLabel(current.minutesLeft)
    WalkTimeLeftBubble(
        minutesLeft = current.minutesLeft,
        isSpoken = false,
        modifier = Modifier
            .placedAt(
                position = Position(longitude = current.coordinate.longitude, latitude = current.coordinate.latitude),
                alignment = Alignment.Center
            )
            .onSizeChanged { size ->
                placement.bubbleSize = with(density) { DpSize(size.width.toDp(), size.height.toDp()) }
            }
            .graphicsLayer { alpha = if (isShown) 1f else 0f }
            .then(
                if (isShown) {
                    Modifier.accessibleMapMarker(
                        targets = targets,
                        stackIndex = 0,
                        usablePadding = usablePadding,
                        label = spoken
                    )
                } else {
                    Modifier
                }
            )
    )
}

/**
 * Keeps [placement] told whether a capsule centered on [anchor] stands clear of the hiker's dot,
 * re-deciding as the camera moves, the dot moves, or the capsule's size changes, all off
 * composition: only a change in the answer recomposes the capsule.
 */
@Composable
private fun TrackHikerDotClearance(
    mapState: MapState,
    anchor: GeoCoordinate,
    hikerPositionState: StateFlow<HikerPosition?>,
    placement: WalkTimeLeftPlacement
) {
    val currentAnchor by rememberUpdatedState(anchor)
    val clearancePx = with(LocalDensity.current) { HikerDotClearance.toPx() }
    val density = LocalDensity.current.density
    LaunchedEffect(mapState, placement, hikerPositionState, clearancePx, density) {
        combine(
            snapshotFlow { Triple(mapState.cameraPosition, currentAnchor, placement.bubbleSize) },
            hikerPositionState
        ) { (_, anchorNow, size), hiker ->
            val dot = hiker?.coordinate
            // Before the map can project, nothing says the capsule is in the dot's way.
            val anchorDp = if (dot != null && size != null) {
                mapState.screenLocationFromPosition(anchorNow.toPosition())
            } else {
                null
            }
            val dotDp = dot?.let { mapState.screenLocationFromPosition(it.toPosition()) }
            anchorDp == null ||
                dotDp == null ||
                size == null ||
                !walkTimeLeftCoversDot(
                    anchor = Offset(anchorDp.x.value, anchorDp.y.value) * density,
                    bubble = Size(size.width.value, size.height.value) * density,
                    dot = Offset(dotDp.x.value, dotDp.y.value) * density,
                    clearance = clearancePx
                )
        }
            .distinctUntilChanged()
            .collect { clears -> placement.clearsHikerDot = clears }
    }
}

/**
 * An invisible mark the size of the time-left capsule, under it on the map, which keeps the map's
 * own names from being drawn beneath the capsule.
 *
 * Names are placed by MapLibre, which a capsule drawn over the map in Compose takes no part in.
 * This symbol does: it is the topmost symbol layer, so MapLibre places it first, always
 * ([iconAllowOverlap]), and leaves out any place name, summit or hut label that would collide with
 * it, rather than let the capsule hide half of it. It follows the capsule: the same size, measured
 * at the phone's font scale, and gone whenever the capsule is.
 */
@Composable
@MaplibreComposable
internal fun WalkTimeLeftShieldLayer(walkTimeLeftState: StateFlow<MapWalkTimeLeft?>, placement: WalkTimeLeftPlacement) {
    val mark by walkTimeLeftState.collectAsStateWithLifecycle()
    val current = mark
    val size = placement.bubbleSize
    if (current == null || size == null || !placement.clearsHikerDot) return
    val data = remember(current.coordinate) {
        GeoJsonData.Features(
            FeatureCollection<Point, JsonObject?>(
                listOf(Feature(geometry = Point(current.coordinate.toPosition()), properties = null))
            )
        )
    }
    val source = rememberGeoJsonSource(data = data)
    val shield = image(remember { ColorPainter(Color.Transparent) }, size = size)
    SymbolLayer(
        id = WALK_TIME_LEFT_SHIELD_LAYER_ID,
        source = source,
        iconImage = shield,
        iconAllowOverlap = const(true)
    )
}

private fun GeoCoordinate.toPosition(): Position = Position(longitude = longitude, latitude = latitude)
