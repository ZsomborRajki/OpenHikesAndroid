package app.openhikes.feature.routeedit

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalPointerSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.ui.format.HikeMetricsFormatter
import app.openhikes.core.ui.haptics.InteractionHaptic
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.core.ui.theme.parseHexColorOrDefault
import app.openhikes.core.ui.theme.toOpaque
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.StateFlow

private val TrimmerHeight = 96.dp
private val TrimmerCardCorner = 16.dp
private val HandleVisualWidth = 18.dp
private val HandleHitWidth = 48.dp
private val HandleOuterCorner = 8.dp
private val FrameBorderWidth = 3.dp
private val HandleIconSize = 16.dp
private val StretchAccentColor = Color(0xFFF57C00)
private const val SILHOUETTE_FILL_ALPHA = 0.35f
private const val FLOOR_SHARE = 0.25f
private const val DIM_ALPHA = 0.62f
private const val HALF_DIVISOR = 2f

/**
 * Video-trimmer-style elevation profile chart with isolated start/end drag handles.
 *
 * The elevation silhouette recomposes only when [profile] changes. The handle overlay reads
 * [rangeStateFlow] only in layout, draw, and semantics, so a drag moves the handles and the frame
 * between them without recomposing either.
 */
@Composable
internal fun RouteTrimChart(
    profile: RouteProfile?,
    tintHex: String,
    distanceUnit: DistanceUnit,
    isSelectingStretch: Boolean,
    rangeStateFlow: StateFlow<RouteTrimRangeState>,
    enabled: Boolean,
    onMoveHandle: (isStart: Boolean, meters: Double) -> Unit,
    onAdjustHandle: (isStart: Boolean, direction: Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val routeTint = parseHexColorOrDefault(tintHex, MaterialTheme.colorScheme.primary).toOpaque()
    val accentColor = if (isSelectingStretch) StretchAccentColor else routeTint

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(TrimmerCardCorner),
        modifier = modifier
            .fillMaxWidth()
            .height(TrimmerHeight)
    ) {
        if (profile == null) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                CircularProgressIndicator(modifier = Modifier.size(28.dp))
            }
        } else {
            Box(modifier = Modifier.fillMaxSize()) {
                RouteTrimSilhouette(
                    profile = profile,
                    tint = routeTint,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = HandleVisualWidth)
                )
                // Distance increases to the right on the canvas. Keep the grips, including
                // their outer corners and chevrons, on that same axis in every locale.
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    RouteTrimRangeOverlay(
                        rangeStateFlow = rangeStateFlow,
                        accentColor = accentColor,
                        distanceUnit = distanceUnit,
                        isSelectingStretch = isSelectingStretch,
                        enabled = enabled,
                        onMoveHandle = onMoveHandle,
                        onAdjustHandle = onAdjustHandle,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
        }
    }
}

@Composable
private fun RouteTrimSilhouette(profile: RouteProfile, tint: Color, modifier: Modifier = Modifier) {
    val fillColor = tint.copy(alpha = SILHOUETTE_FILL_ALPHA)
    Canvas(modifier = modifier) {
        val total = profile.totalDistanceMeters
        val range = profile.elevationRange
        val samples = profile.samples
        val hasElevationRange = range != null && range.endInclusive > range.start
        if (total <= 0.0 || !hasElevationRange || samples.size <= 1) {
            val inset = size.height * FLOOR_SHARE
            drawRect(
                color = fillColor,
                topLeft = Offset(0f, inset),
                size = Size(size.width, (size.height - inset * 2f).coerceAtLeast(1f))
            )
            return@Canvas
        }
        val span = range.endInclusive - range.start
        val path = Path().apply {
            moveTo(0f, size.height)
            for (sample in samples) {
                val across = (sample.distanceMeters / total).toFloat().coerceIn(0f, 1f)
                val up = FLOOR_SHARE +
                    (1f - FLOOR_SHARE) * ((sample.elevationMeters - range.start) / span).toFloat().coerceIn(0f, 1f)
                lineTo(size.width * across, size.height * (1f - up))
            }
            lineTo(size.width, size.height)
            close()
        }
        drawPath(path = path, color = fillColor)
    }
}

@Composable
private fun RouteTrimRangeOverlay(
    rangeStateFlow: StateFlow<RouteTrimRangeState>,
    accentColor: Color,
    distanceUnit: DistanceUnit,
    isSelectingStretch: Boolean,
    enabled: Boolean,
    onMoveHandle: (isStart: Boolean, meters: Double) -> Unit,
    onAdjustHandle: (isStart: Boolean, direction: Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val rangeState = rangeStateFlow.collectAsStateWithLifecycle()
    val dimColor = MaterialTheme.colorScheme.surface.copy(alpha = DIM_ALPHA)
    val density = LocalDensity.current

    BoxWithConstraints(modifier = modifier) {
        val totalWidthPx = with(density) { maxWidth.toPx() }
        val handleWidthPx = with(density) { HandleVisualWidth.toPx() }
        val hitWidthPx = with(density) { HandleHitWidth.toPx() }
        val frameWidthPx = with(density) { FrameBorderWidth.toPx() }
        val plotWidthPx = max(totalWidthPx - 2f * handleWidthPx, 1f)
        val placement = remember(rangeState, handleWidthPx, plotWidthPx) {
            RouteTrimPlacement(rangeState, handleWidthPx, plotWidthPx)
        }

        RouteTrimBandCanvas(
            placement = placement,
            frameWidthPx = frameWidthPx,
            dimColor = dimColor,
            accentColor = accentColor,
            isSelectingStretch = isSelectingStretch
        )

        TrimmerHandle(
            isStart = true,
            placement = placement,
            distanceUnit = distanceUnit,
            isSelectingStretch = isSelectingStretch,
            accentColor = accentColor,
            hitWidthPx = hitWidthPx,
            enabled = enabled,
            onMove = onMoveHandle,
            onAdjust = { dir -> onAdjustHandle(true, dir) }
        )
        TrimmerHandle(
            isStart = false,
            placement = placement,
            distanceUnit = distanceUnit,
            isSelectingStretch = isSelectingStretch,
            accentColor = accentColor,
            hitWidthPx = hitWidthPx,
            enabled = enabled,
            onMove = onMoveHandle,
            onAdjust = { dir -> onAdjustHandle(false, dir) }
        )
    }
}

/**
 * Where the range sits on the trimmer. Every property reads the range anew, so it is read where the
 * handles are placed, drawn, described, or dragged, never in a composable's body.
 */
@Stable
private class RouteTrimPlacement(
    private val range: State<RouteTrimRangeState>,
    private val handleWidthPx: Float,
    private val plotWidthPx: Float
) {
    private val totalMeters: Double get() = max(range.value.totalMeters, 1.0)
    val metersPerPx: Double get() = totalMeters / plotWidthPx.toDouble()
    val startX: Float get() = xOf(range.value.startMeters)
    val endX: Float get() = xOf(range.value.endMeters)

    fun positionMeters(isStart: Boolean): Double = if (isStart) range.value.startMeters else range.value.endMeters

    /** Keep the whole touch target inside the card, even when the grip is flush with an edge. */
    fun handleLeft(isStart: Boolean, hitWidthPx: Float): Int {
        val lastLeft = (plotWidthPx + 2f * handleWidthPx).roundToInt() - hitWidthPx.roundToInt()
        return centeredLeft(isStart, hitWidthPx).coerceIn(0, lastLeft.coerceAtLeast(0))
    }

    /** Only a shared part of the two targets goes to the nearer visible grip. */
    fun movesStart(isStart: Boolean, localX: Float, hitWidthPx: Float): Boolean {
        val x = handleLeft(isStart, hitWidthPx) + localX
        val otherLeft = handleLeft(!isStart, hitWidthPx)
        if (x < otherLeft || x >= otherLeft + hitWidthPx.roundToInt()) return isStart
        return x < (startX + endX) / HALF_DIVISOR
    }

    fun gripOffset(isStart: Boolean, hitWidthPx: Float): Int =
        centeredLeft(isStart, hitWidthPx) - handleLeft(isStart, hitWidthPx)

    private fun centeredLeft(isStart: Boolean, hitWidthPx: Float): Int =
        (handleCenterX(isStart) - hitWidthPx / HALF_DIVISOR).roundToInt()

    private fun handleCenterX(isStart: Boolean): Float =
        if (isStart) startX - handleWidthPx / HALF_DIVISOR else endX + handleWidthPx / HALF_DIVISOR

    private fun xOf(meters: Double): Float =
        handleWidthPx + plotWidthPx * (meters / totalMeters).toFloat().coerceIn(0f, 1f)
}

@Composable
private fun RouteTrimBandCanvas(
    placement: RouteTrimPlacement,
    frameWidthPx: Float,
    dimColor: Color,
    accentColor: Color,
    isSelectingStretch: Boolean
) {
    Canvas(modifier = Modifier.fillMaxSize()) {
        val startX = placement.startX
        val endX = placement.endX
        if (!isSelectingStretch) {
            if (startX > 0f) drawRect(color = dimColor, topLeft = Offset.Zero, size = Size(startX, size.height))
            if (endX < size.width) {
                drawRect(
                    color = dimColor,
                    topLeft = Offset(endX, 0f),
                    size = Size((size.width - endX).coerceAtLeast(0f), size.height)
                )
            }
        }
        val railWidth = (endX - startX).coerceAtLeast(0f)
        drawRect(color = accentColor, topLeft = Offset(startX, 0f), size = Size(railWidth, frameWidthPx))
        drawRect(
            color = accentColor,
            topLeft = Offset(startX, size.height - frameWidthPx),
            size = Size(railWidth, frameWidthPx)
        )
    }
}

@Composable
private fun TrimmerHandle(
    isStart: Boolean,
    placement: RouteTrimPlacement,
    distanceUnit: DistanceUnit,
    isSelectingStretch: Boolean,
    accentColor: Color,
    hitWidthPx: Float,
    enabled: Boolean,
    onMove: (Boolean, Double) -> Unit,
    onAdjust: (Int) -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val latestPlacement = rememberUpdatedState(placement)
    val latestOnMove = rememberUpdatedState(onMove)
    val latestOnAdjust by rememberUpdatedState(onAdjust)
    val feedback = LocalHapticFeedback.current
    val label = trimmerHandleLabel(isStart, isSelectingStretch)
    val forwardLabel = stringResource(R.string.route_edit_handle_move_forward)
    val backwardLabel = stringResource(R.string.route_edit_handle_move_backward)
    val tag = if (isStart) OpenHikesTestTags.ROUTE_TRIM_START else OpenHikesTestTags.ROUTE_TRIM_END

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .offset { IntOffset(x = placement.handleLeft(isStart, hitWidthPx), y = 0) }
            .width(HandleHitWidth)
            .height(TrimmerHeight)
            .onFocusChanged { focused = it.isFocused }
            .trimKeys(enabled, onAdjust)
            .pointerInput(isStart, feedback, hitWidthPx, enabled) {
                if (enabled) dragTrimHandle(isStart, hitWidthPx, latestPlacement, feedback, latestOnMove)
            }
            .semantics {
                contentDescription = label
                stateDescription = HikeMetricsFormatter.formatDistance(placement.positionMeters(isStart), distanceUnit)
                if (!enabled) {
                    disabled()
                    return@semantics
                }
                customActions = listOf(
                    CustomAccessibilityAction(forwardLabel) {
                        latestOnAdjust(1)
                        true
                    },
                    CustomAccessibilityAction(backwardLabel) {
                        latestOnAdjust(-1)
                        true
                    }
                )
            }
            .testTag(tag)
    ) {
        TrimmerHandleGrip(
            isStart = isStart,
            accentColor = accentColor,
            focused = focused,
            modifier = Modifier.offset { IntOffset(placement.gripOffset(isStart, hitWidthPx), 0) }
        )
    }
}

private fun Modifier.trimKeys(enabled: Boolean, onAdjust: (Int) -> Unit): Modifier = this
    .onKeyEvent { event ->
        if (!enabled || event.type != KeyEventType.KeyDown) return@onKeyEvent false
        when (event.key) {
            Key.DirectionLeft -> onAdjust(-1)
            Key.DirectionRight -> onAdjust(1)
            else -> return@onKeyEvent false
        }
        // Consume even at a limit so the arrow cannot move focus to the other grip.
        true
    }
    .focusable(enabled)

private suspend fun PointerInputScope.dragTrimHandle(
    isStart: Boolean,
    hitWidthPx: Float,
    placement: State<RouteTrimPlacement>,
    feedback: HapticFeedback,
    onMove: State<(Boolean, Double) -> Unit>
) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        // The topmost target can cover both grips. Pick once, before crossing touch slop.
        val moveStart = placement.value.movesStart(isStart, down.position.x, hitWidthPx)
        var accumulatedPx = 0f
        val drag = awaitHorizontalPointerSlopOrCancellation(down.id, down.type) { change, over ->
            change.consume()
            accumulatedPx = over
        } ?: return@awaitEachGesture
        feedback.performHapticFeedback(InteractionHaptic.TARGET_HIT.type)
        val origin = placement.value.positionMeters(moveStart)
        fun move() = onMove.value(moveStart, origin + accumulatedPx * placement.value.metersPerPx)
        move()
        horizontalDrag(drag.id) { change ->
            accumulatedPx += change.positionChange().x
            change.consume()
            move()
        }
    }
}

@Composable
private fun trimmerHandleLabel(isStart: Boolean, isSelectingStretch: Boolean): String = when {
    isStart && isSelectingStretch -> stringResource(R.string.route_edit_handle_start_stretch)
    !isStart && isSelectingStretch -> stringResource(R.string.route_edit_handle_end_stretch)
    isStart -> stringResource(R.string.route_edit_handle_start_route)
    else -> stringResource(R.string.route_edit_handle_end_route)
}

@Composable
private fun TrimmerHandleGrip(isStart: Boolean, accentColor: Color, focused: Boolean, modifier: Modifier = Modifier) {
    val shape = if (isStart) {
        RoundedCornerShape(topStart = HandleOuterCorner, bottomStart = HandleOuterCorner)
    } else {
        RoundedCornerShape(topEnd = HandleOuterCorner, bottomEnd = HandleOuterCorner)
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .width(HandleVisualWidth)
            .height(TrimmerHeight)
            .clip(shape)
            .background(if (focused) MaterialTheme.colorScheme.onSurface else accentColor)
            .then(if (focused) Modifier.border(2.dp, MaterialTheme.colorScheme.surface, shape) else Modifier)
    ) {
        Icon(
            painter = painterResource(if (isStart) OpenHikesIcons.ChevronLeft else OpenHikesIcons.ChevronRight),
            contentDescription = null,
            tint = if (focused) MaterialTheme.colorScheme.surface else Color.White,
            modifier = Modifier.size(HandleIconSize)
        )
    }
}
