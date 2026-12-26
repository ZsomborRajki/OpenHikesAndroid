package app.openhikes.core.map

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.RouteTint
import app.openhikes.core.model.RouteTrimHandle
import app.openhikes.core.ui.haptics.InteractionHaptic
import app.openhikes.core.ui.testing.OpenHikesTestTags
import kotlin.math.hypot
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.StateFlow
import org.maplibre.compose.expressions.value.LineCap
import org.maplibre.compose.map.MapState
import org.maplibre.compose.overlay.MapOverlayScope
import org.maplibre.compose.sources.GeoJsonSource
import org.maplibre.compose.sources.rememberGeoJsonSource
import org.maplibre.compose.util.MaplibreComposable
import org.maplibre.spatialk.geojson.Position

private const val PULL_BAND_WIDTH_DP = 5.0f
private val HandleTouchTargetSize = 48.dp
private val HandleKnobDiameter = 30.dp
private val HandleRingWidth = 4.dp
private val HandleShadowElevation = 3.dp
private const val PULL_PRESS_TIMEOUT_MS = 350L
private const val PULL_REACH_DP = 70.0
private const val LINE_TAP_TOLERANCE_DP = 24f

/**
 * Draws a route being edited: the ends being cut in gray, the line kept in its own style with a
 * border its owner never picked drawn as [outline] says, and the stretch being worked on.
 */
@Composable
@MaplibreComposable
internal fun RouteEditOverlayLayers(routeEditOverlayState: StateFlow<MapRouteEditOverlay?>, outline: MapLineOutline) {
    val overlay by routeEditOverlayState.collectAsStateWithLifecycle()
    val current = overlay ?: return

    RouteEditLineLayers(current, outline) {
        if (current.pullCoverSegments.isNotEmpty()) {
            val coverWidthDp = remember(current, outline) { routeEditPullCoverWidthDp(current, outline) }
            RouteEditStrokeLayer(
                id = "route-edit-pull-cover",
                source = rememberLineSource(current.pullCoverSegments),
                color = CutOverlayColor,
                widthDp = coverWidthDp,
                cap = LineCap.Butt
            )
        }
    }
    if (current.pullBandCoordinates.size >= 2) {
        RouteEditStrokeLayer(
            id = "route-edit-pull-band",
            source = rememberLineSource(listOf(current.pullBandCoordinates)),
            color = StretchAccentColor,
            widthDp = PULL_BAND_WIDTH_DP,
            dashed = true
        )
    }
    if (current.focusedCheckSegments.isNotEmpty()) {
        RouteEditStrokeLayer(
            id = "route-edit-focused-check",
            source = rememberLineSource(current.focusedCheckSegments),
            color = StretchAccentColor,
            widthDp = STRETCH_LINE_WIDTH_DP,
            dashed = true
        )
    }
}

/** The kept line's look, the selected hike's line's, without its points: only a plan is made of it. */
internal fun MapRouteEditOverlay.keptRouteStyle(): MapRouteOverlay = MapRouteOverlay(
    hikeId = hikeId,
    walkedSegments = emptyList(),
    pausedSegments = emptyList(),
    tintHex = tintHex,
    borderHex = borderHex,
    widthDp = widthDp,
    linePattern = linePattern,
    isSelected = true
)

/**
 * How wide the gray cover over the stretch being pulled is: past the kept line as it is drawn there,
 * its outline and arrowheads included, as the iOS cover is sized to hide the line and its border.
 */
internal fun routeEditPullCoverWidthDp(overlay: MapRouteEditOverlay, outline: MapLineOutline): Float {
    val plan = buildWalkedRouteRenderPlan(overlay.keptRouteStyle(), outline)
    val lineExtentDp = if (plan.drawsLine) plan.borderWidthDp ?: plan.lineWidthDp else 0f
    val chevronExtentDp = plan.chevronSpec?.let { chevron ->
        chevron.halfWidthDp * 2f + (chevron.borderStrokeWidthDp ?: chevron.strokeWidthDp)
    } ?: 0f
    return maxOf(lineExtentDp, chevronExtentDp, plan.lineWidthDp) + CUT_WIDTH_BONUS_DP
}

@Composable
private fun rememberLineSource(segments: List<List<GeoCoordinate>>): GeoJsonSource =
    rememberGeoJsonSource(data = remember(segments) { buildMultiLineFeatureCollection(segments) })

@Composable
internal fun MapOverlayScope.RouteEditInteractiveOverlay(
    mapState: MapState,
    routeEditOverlayState: StateFlow<MapRouteEditOverlay?>,
    interactionHandlerProvider: () -> RouteEditMapInteractionHandler?,
    onPanLockChanged: (Boolean) -> Unit
) {
    val overlay by routeEditOverlayState.collectAsStateWithLifecycle()
    val current = overlay ?: return
    val currentHandlerProvider by rememberUpdatedState(interactionHandlerProvider)
    val currentOnPanLockChanged by rememberUpdatedState(onPanLockChanged)
    val density = LocalDensity.current

    if (!current.isSelectingStretch) {
        RoutePullGestureLayer(
            mapState = mapState,
            density = density,
            hikeId = current.hikeId.value,
            handlerProvider = { currentHandlerProvider() },
            onPanLockChanged = { currentOnPanLockChanged(it) }
        )
    }

    val ringColor = if (current.isSelectingStretch) {
        StretchAccentColor
    } else {
        parseHexColorOrDefault(current.tintHex, parseHexColorOrDefault(RouteTint.DEFAULT_HEX, Color.Green))
    }

    // Render END after START so when both stand on the same spot (a loop), END captures drags first.
    RouteEditMapHandle(
        handle = RouteTrimHandle.START,
        coordinate = current.startHandle,
        ringColor = ringColor,
        isSelectingStretch = current.isSelectingStretch,
        mapState = mapState,
        density = density,
        handlerProvider = { currentHandlerProvider() },
        onPanLockChanged = { currentOnPanLockChanged(it) }
    )
    RouteEditMapHandle(
        handle = RouteTrimHandle.END,
        coordinate = current.endHandle,
        ringColor = ringColor,
        isSelectingStretch = current.isSelectingStretch,
        mapState = mapState,
        density = density,
        handlerProvider = { currentHandlerProvider() },
        onPanLockChanged = { currentOnPanLockChanged(it) }
    )
}

@Composable
private fun RoutePullGestureLayer(
    mapState: MapState,
    density: Density,
    hikeId: String,
    handlerProvider: () -> RouteEditMapInteractionHandler?,
    onPanLockChanged: (Boolean) -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(hikeId) {
                val touchSlop = viewConfiguration.touchSlop
                val moveTolerancePx = with(density) { LINE_TAP_TOLERANCE_DP.dp.toPx() }
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = true)
                    val stillDown = awaitLongHoldUnmoved(down.id, down.position, touchSlop)
                    if (!stillDown) return@awaitEachGesture
                    val handler = handlerProvider() ?: return@awaitEachGesture
                    val startCoord = screenOffsetToCoordinate(mapState, density, down.position)
                        ?: return@awaitEachGesture
                    val metersPerDp = mapState.metersPerDpAtLatitude(startCoord.latitude) ?: 1.0
                    val accepted = handler.onBeginPull(startCoord, reachMeters = PULL_REACH_DP * metersPerDp)
                    if (!accepted) return@awaitEachGesture
                    onPanLockChanged(true)
                    try {
                        trackRoutePull(
                            pointerId = down.id,
                            origin = down.position,
                            moveTolerancePx = moveTolerancePx,
                            mapState = mapState,
                            density = density,
                            handler = handler
                        )
                    } finally {
                        onPanLockChanged(false)
                    }
                }
            }
    )
}

private suspend fun AwaitPointerEventScope.awaitLongHoldUnmoved(
    pointerId: PointerId,
    origin: Offset,
    touchSlop: Float
): Boolean = try {
    withTimeout(PULL_PRESS_TIMEOUT_MS) {
        while (true) {
            val change = awaitPointerEvent().changes.firstOrNull { it.id == pointerId } ?: return@withTimeout false
            if (!change.pressed || change.isConsumed) return@withTimeout false
            val moved = hypot(change.position.x - origin.x, change.position.y - origin.y)
            if (moved > touchSlop) return@withTimeout false
        }
    }
    false
} catch (_: TimeoutCancellationException) {
    true
}

private suspend fun AwaitPointerEventScope.trackRoutePull(
    pointerId: PointerId,
    origin: Offset,
    moveTolerancePx: Float,
    mapState: MapState,
    density: Density,
    handler: RouteEditMapInteractionHandler
) {
    var latestPosition = origin
    while (true) {
        val change = awaitPointerEvent().changes.firstOrNull { it.id == pointerId }
        if (change == null) {
            handler.onCancelPull()
            return
        }
        change.consume()
        latestPosition = change.position
        val coord = screenOffsetToCoordinate(mapState, density, latestPosition)
        if (!change.pressed) {
            val moved = hypot(latestPosition.x - origin.x, latestPosition.y - origin.y)
            if (coord != null) {
                handler.onEndPull(coord, movedEnough = moved > moveTolerancePx)
            } else {
                handler.onCancelPull()
            }
            return
        }
        if (coord != null) {
            handler.onMovePull(coord)
        }
    }
}

@Composable
private fun MapOverlayScope.RouteEditMapHandle(
    handle: RouteTrimHandle,
    coordinate: GeoCoordinate,
    ringColor: Color,
    isSelectingStretch: Boolean,
    mapState: MapState,
    density: Density,
    handlerProvider: () -> RouteEditMapInteractionHandler?,
    onPanLockChanged: (Boolean) -> Unit
) {
    val feedback = LocalHapticFeedback.current
    var topLeftInParent by remember { mutableStateOf(Offset.Zero) }
    val description = routeEditHandleDescription(handle, isSelectingStretch)
    val forwardLabel = stringResource(R.string.map_route_edit_handle_move_forward)
    val backwardLabel = stringResource(R.string.map_route_edit_handle_move_backward)
    val tag = if (handle == RouteTrimHandle.START) {
        OpenHikesTestTags.ROUTE_TRIM_START_HANDLE
    } else {
        OpenHikesTestTags.ROUTE_TRIM_END_HANDLE
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .placedAt(Position(longitude = coordinate.longitude, latitude = coordinate.latitude), Alignment.Center)
            .size(HandleTouchTargetSize)
            .onGloballyPositioned { coords -> topLeftInParent = coords.positionInParent() }
            .pointerInput(handle, feedback) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = true)
                    down.consume()
                    if (handlerProvider() != null) feedback.performHapticFeedback(InteractionHaptic.TARGET_HIT.type)
                    onPanLockChanged(true)
                    try {
                        trackHandleDrag(down.id, handle, { topLeftInParent }, mapState, density, handlerProvider)
                    } finally {
                        onPanLockChanged(false)
                    }
                }
            }
            .semantics {
                contentDescription = description
                customActions = listOf(
                    CustomAccessibilityAction(forwardLabel) {
                        handlerProvider()?.onAdjustHandle(handle, 1)
                        true
                    },
                    CustomAccessibilityAction(backwardLabel) {
                        handlerProvider()?.onAdjustHandle(handle, -1)
                        true
                    }
                )
            }
            .testTag(tag)
    ) {
        Surface(
            color = Color.White,
            shape = CircleShape,
            border = BorderStroke(HandleRingWidth, ringColor),
            shadowElevation = HandleShadowElevation,
            modifier = Modifier.size(HandleKnobDiameter)
        ) {}
    }
}

@Composable
private fun routeEditHandleDescription(handle: RouteTrimHandle, isSelectingStretch: Boolean): String = when {
    handle == RouteTrimHandle.START && isSelectingStretch ->
        stringResource(R.string.route_edit_stretch_start_handle_description)
    handle == RouteTrimHandle.END && isSelectingStretch ->
        stringResource(R.string.route_edit_stretch_end_handle_description)
    handle == RouteTrimHandle.START -> stringResource(R.string.route_edit_start_handle_description)
    else -> stringResource(R.string.route_edit_end_handle_description)
}

private suspend fun AwaitPointerEventScope.trackHandleDrag(
    pointerId: PointerId,
    handle: RouteTrimHandle,
    topLeftProvider: () -> Offset,
    mapState: MapState,
    density: Density,
    handlerProvider: () -> RouteEditMapInteractionHandler?
) {
    while (true) {
        val change = awaitPointerEvent().changes.firstOrNull { it.id == pointerId } ?: return
        change.consume()
        if (!change.pressed) return
        val parentOffset = topLeftProvider() + change.position
        val coord = screenOffsetToCoordinate(mapState, density, parentOffset) ?: continue
        handlerProvider()?.onDragHandle(handle, coord)
    }
}

private fun screenOffsetToCoordinate(mapState: MapState, density: Density, offset: Offset): GeoCoordinate? {
    val dpOffset = with(density) { DpOffset(offset.x.toDp(), offset.y.toDp()) }
    return mapState.positionFromScreenLocation(dpOffset)
        ?.takeIf { it.latitude.isFinite() && it.longitude.isFinite() }
        ?.let { GeoCoordinate(latitude = it.latitude, longitude = it.longitude) }
}
