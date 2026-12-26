package app.openhikes.feature.walks

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import app.openhikes.core.model.WalkShareGround
import app.openhikes.core.model.WalkShareGuides
import app.openhikes.core.model.WalkShareLayout
import app.openhikes.core.model.WalkSharePhotoFrame
import app.openhikes.core.model.WalkSharePoint
import app.openhikes.core.model.WalkShareRect
import app.openhikes.core.model.WalkShareSize
import app.openhikes.core.model.WalkShareStep
import app.openhikes.core.model.WalkShareTarget
import app.openhikes.core.model.WalkShareWidget
import app.openhikes.core.model.WalkShareWidgetPlacement
import app.openhikes.core.model.drawnCenter
import app.openhikes.core.model.fitFactor
import app.openhikes.core.model.target
import app.openhikes.core.ui.haptics.InteractionHaptic
import app.openhikes.core.ui.testing.OpenHikesTestTags
import kotlin.math.abs
import kotlin.math.hypot

private const val ZOOM_TOLERANCE = 0.005f
private val GuideLineWidth = 1.dp

/**
 * What the boxes on a card know about each other, held by the card for as long as it is shown:
 * each box's size as drawn (which only the box can measure), where each is drawn at this moment of
 * a drag, and which box is being arranged.
 *
 * Sizes line a dragged box up with the others and stand the selected box's options beside it; the
 * live frame of the figures lays the scrim under them. Each is read by the leaf that needs it, in
 * the phase that needs it, so a drag or a pinch only lays out and draws the box under the finger.
 *
 * A box is a state of its own rather than an entry in one snapshot map, whose readers are all told
 * of a change to any entry: a pinched box would have every other box drawn again.
 */
@Stable
internal class WalkShareBoxFrames {
    private val boxes = WalkShareWidget.entries.associateWith { BoxFrame() }

    /** The box being dragged or pinched, whose options are put away until it is let go. */
    var arranging: WalkShareWidget? by mutableStateOf(null)

    fun size(widget: WalkShareWidget): WalkShareSize = boxes.getValue(widget).size

    /** The scale [widget] was drawn at when it had its [size], after it was shrunk to fit the card. */
    fun scale(widget: WalkShareWidget): Double = boxes.getValue(widget).scale

    fun noteMeasured(widget: WalkShareWidget, size: WalkShareSize, scale: Double) {
        val box = boxes.getValue(widget)
        box.size = size
        box.scale = scale
    }

    /** Puts [widget] on the card, drawn where [liveFrame] says at any moment. */
    fun show(widget: WalkShareWidget, liveFrame: State<WalkShareRect?>) {
        boxes.getValue(widget).liveFrame = liveFrame
    }

    fun isShown(widget: WalkShareWidget): Boolean = boxes.getValue(widget).liveFrame != null

    /** Where [widget] is drawn this moment, while it is shown and measured. */
    fun liveFrame(widget: WalkShareWidget): WalkShareRect? = boxes.getValue(widget).liveFrame?.value

    fun forget(widget: WalkShareWidget) {
        boxes.getValue(widget).liveFrame = null
        if (arranging == widget) arranging = null
    }

    /** Where [widget] is drawn at rest on a card of [canvas], or `null` before it is measured. */
    fun drawnFrame(widget: WalkShareWidget, layout: WalkShareLayout, canvas: WalkShareSize): WalkShareRect? {
        val size = size(widget).takeIf { it.width > 0.0 && it.height > 0.0 } ?: return null
        return WalkShareRect.centered(WalkShareLayout.drawnCenter(layout.placement(widget).center, size, canvas), size)
    }

    private class BoxFrame {
        var size by mutableStateOf(WalkShareSize.Zero)
        var scale by mutableDoubleStateOf(0.0)
        var liveFrame by mutableStateOf<State<WalkShareRect?>?>(null)
    }
}

/**
 * The picture under the boxes. A photograph pans and zooms in local gesture state and steps by
 * TalkBack actions; the trail's map is drawn to the card's shape and never moves. A tap on either
 * puts the selected box's options away.
 */
@Composable
internal fun WalkShareEditablePhoto(
    photo: ImageBitmap,
    photoSize: WalkShareSize,
    photoFrame: WalkSharePhotoFrame,
    canvasSize: WalkShareSize,
    canFrame: Boolean,
    onAction: (WalkShareAction) -> Unit,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    var liveTranslationDp by remember { mutableStateOf(WalkShareSize.Zero) }
    var liveMagnification by remember { mutableDoubleStateOf(1.0) }
    val currentFrame by rememberUpdatedState(photoFrame)
    val currentPhotoSize by rememberUpdatedState(photoSize)
    val currentCanvasSize by rememberUpdatedState(canvasSize)
    val currentOnAction by rememberUpdatedState(onAction)

    // Read only where the picture is laid out, so panning and zooming it recomposes nothing.
    val liveFrame = remember(photoFrame, photoSize, canvasSize) {
        derivedStateOf {
            val base = photoFrame.clamped(image = photoSize, canvas = canvasSize)
            if (liveTranslationDp == WalkShareSize.Zero && liveMagnification == 1.0) {
                base
            } else {
                base.moved(liveTranslationDp, liveMagnification, photoSize, canvasSize)
            }
        }
    }
    val photoLabel = stringResource(R.string.walk_share_photo_label)
    val photoHint = stringResource(R.string.walk_share_photo_options_hint)
    val photoActions = if (canFrame) rememberPhotoAccessibilityActions(onAction) else emptyList()

    Box(
        modifier = modifier
            .fillMaxSize()
            .pointerInput(density, canFrame) {
                detectTransformOrTap(
                    onUpdate = { panPx, zoom ->
                        if (canFrame) {
                            liveTranslationDp = panPx.toWalkShareSize(density.density)
                            liveMagnification = zoom.toDouble()
                        }
                    },
                    onEnd = { panPx, zoom, wasTap ->
                        liveTranslationDp = WalkShareSize.Zero
                        liveMagnification = 1.0
                        val settled = if (wasTap || !canFrame) {
                            null
                        } else {
                            currentFrame.clamped(image = currentPhotoSize, canvas = currentCanvasSize).moved(
                                panPx.toWalkShareSize(density.density),
                                zoom.toDouble(),
                                currentPhotoSize,
                                currentCanvasSize
                            )
                        }
                        if (wasTap) currentOnAction(WalkShareAction.SelectWidget(null))
                        settled?.let { currentOnAction(WalkShareAction.SetPhotoFrame(it)) }
                    }
                )
            }
            .photoSemantics(photoLabel, photoHint, photoActions) {
                currentOnAction(WalkShareAction.SelectWidget(null))
            }
            .testTag(OpenHikesTestTags.WALK_SHARE_PHOTO_LAYER)
    ) {
        WalkSharePhotoLayer(photo, photoSize, liveFrame, canvasSize)
    }
}

/** The picture as one button to TalkBack, which puts the box options away, with its framing steps. */
private fun Modifier.photoSemantics(
    label: String,
    hint: String,
    actions: List<CustomAccessibilityAction>,
    onTap: () -> Unit
): Modifier = semantics {
    contentDescription = label
    role = Role.Button
    onClick(label = hint) {
        onTap()
        true
    }
    customActions = actions
}

/**
 * What a box's card backing is darkened for: the picture under it, and how it is framed.
 */
@Immutable
internal data class WalkShareBackingSource(
    val ground: WalkShareGround?,
    val photoFrame: WalkSharePhotoFrame,
    val pictureSize: WalkShareSize
)

/**
 * Interactive box supporting local-state drag/pinch (read only in layout and draw, so a gesture
 * recomposes nothing, and avoiding self-chasing coordinates), snapping onto the card's margins and middles and
 * the other boxes' edges, a selection outline, and TalkBack step/center/rescale/hide actions.
 *
 * The box is measured and drawn by [WalkShareCardGeometry] on the reference card, as the export is,
 * and only scaled to this card, so the picture that is sent is the one arranged here.
 */
@Composable
internal fun WalkShareEditableBox(
    widget: WalkShareWidget,
    content: WalkShareBoxContent,
    isSelected: Boolean,
    canvasSize: WalkShareSize,
    frames: WalkShareBoxFrames,
    backing: WalkShareBackingSource,
    onAction: (WalkShareAction) -> Unit,
    modifier: Modifier = Modifier
) {
    val transform = remember(widget) { BoxTransform() }
    val live = remember(widget, content, canvasSize, frames, transform) {
        WalkShareLiveBox(widget, content, canvasSize, frames, transform)
    }
    val layout = content.layout
    val placement = layout.placement(widget)
    val unitDp = WalkShareLayout.unit(canvasSize).toFloat()
    SideEffect { frames.show(widget, live.frame) }
    // A box taken off the card (hidden, or the route when the map lands) lines nothing up and lays no scrim.
    DisposableEffect(widget, frames) { onDispose { frames.forget(widget) } }
    val accessibility = rememberBoxAccessibility(
        widget = widget,
        spokenFigures = content.stats.spoken,
        placementDescription = rememberWalkSharePlacement(placement.center, live.settledDrawing, canvasSize),
        boxSizeProvider = { frames.size(widget) },
        scaleProvider = { frames.scale(widget) },
        onAction = onAction
    )
    val currentBacking = rememberUpdatedState(backing)
    // Its own state, so a box that moves is only drawn again when its backing darkens or lightens.
    val backingOpacity = remember(widget, frames, canvasSize) {
        derivedStateOf { backingOpacityUnder(widget, frames, currentBacking.value, canvasSize) }
    }

    Box(modifier = modifier.fillMaxSize()) {
        WalkShareGuideLines { live.target.guides }
        WalkShareClampedBoxLayout(
            centerFraction = placement.center,
            canvasSize = canvasSize,
            onMeasuredBoxSize = { frames.noteMeasured(widget, it, live.drawing.metric.toDouble()) }
        ) {
            WalkShareInteractiveBoxSurface(
                commit = BoxGestureCommit(widget, placement, canvasSize, isSelected),
                frames = frames,
                layout = layout,
                liveOffset = { live.offset() },
                metricDp = { live.drawing.metric * unitDp },
                accessibility = accessibility,
                onLiveTransform = { panDp, zoom ->
                    transform.translationDp = panDp
                    transform.magnification = zoom
                },
                onAction = onAction
            ) {
                WalkShareBoxCanvas(
                    drawing = { live.drawing },
                    unitDp = unitDp,
                    backingOpacity = { backingOpacity.value }
                )
            }
        }
    }
}

/** How far the fingers on a box have moved and spread it, until they let it go. */
@Stable
internal class BoxTransform {
    var translationDp by mutableStateOf(WalkShareSize.Zero)
    var magnification by mutableDoubleStateOf(1.0)
}

/**
 * [widget] as it is at this moment of a drag or a pinch. Everything but [settledDrawing] changes
 * with every move, so it is for layout and draw to read, never for composition.
 */
@Stable
internal class WalkShareLiveBox(
    private val widget: WalkShareWidget,
    private val content: WalkShareBoxContent,
    private val canvasSize: WalkShareSize,
    private val frames: WalkShareBoxFrames,
    private val transform: BoxTransform
) {
    private val layout = content.layout
    private val placement = layout.placement(widget)
    private val settledScale = requestedScale(1.0)

    /** The box as it was before the fingers came down. */
    val settledDrawing: WalkShareBoxDrawing = measured(settledScale)

    // Keep the same snapshot record at the scale limits so the drawing stays cached.
    private val scale by derivedStateOf(structuralEqualityPolicy()) { requestedScale(transform.magnification) }

    val drawing: WalkShareBoxDrawing by derivedStateOf {
        if (scale == settledScale) settledDrawing else measured(scale)
    }

    val target: WalkShareTarget by derivedStateOf {
        val isMoving = transform.translationDp != WalkShareSize.Zero
        val others = if (isMoving) otherFrames(widget, layout, canvasSize, frames) else emptyList()
        WalkShareLayout.target(placement.center, transform.translationDp, frames.size(widget), canvasSize, others)
    }

    /** Where the box is drawn, once it is measured. */
    val frame: State<WalkShareRect?> = derivedStateOf {
        frames.size(widget).takeIf { it.width > 0.0 }?.let { WalkShareRect.centered(target.center, it) }
    }

    /** How far the box is drawn from where it rests, in dp. */
    fun offset(): WalkSharePoint {
        val atRest = WalkShareLayout.drawnCenter(placement.center, frames.size(widget), canvasSize)
        return WalkSharePoint(x = target.center.x - atRest.x, y = target.center.y - atRest.y)
    }

    private fun requestedScale(magnification: Double): Float =
        WalkShareWidgetPlacement.clampedScale(placement.scale * magnification).toFloat()

    /** The box measured on the reference card at [scale], as the export measures it. */
    private fun measured(scale: Float): WalkShareBoxDrawing =
        WalkShareCardGeometry.measure(widget, content, scale, WalkShareCardGeometry.referenceCanvas(layout.format))
}

/**
 * How dark [widget]'s card backing is over the picture where the box is drawn now. Read while
 * drawing, so a drag redraws the backing as the picture under it changes and recomposes nothing.
 */
private fun backingOpacityUnder(
    widget: WalkShareWidget,
    frames: WalkShareBoxFrames,
    source: WalkShareBackingSource,
    canvasSize: WalkShareSize
): Float = WalkShareCardGeometry.backingOpacity(
    widget = widget,
    frame = frames.liveFrame(widget) ?: WalkShareRect(0.0, 0.0, 0.0, 0.0),
    ground = source.ground,
    photoFrame = source.photoFrame,
    pictureSize = source.pictureSize,
    canvas = canvasSize
)

/** The lines a dragged box is sitting on, drawn across the card. Runs as they appear and go. */
@Composable
private fun WalkShareGuideLines(guides: () -> WalkShareGuides) {
    val feedback = LocalHapticFeedback.current
    val currentGuides by rememberUpdatedState(guides)
    LaunchedEffect(feedback) {
        // Only a new alignment. Sliding along a guide or letting go of one is silent.
        var previous = WalkShareGuides.Empty
        snapshotFlow { currentGuides() }.collect { lines ->
            val across = lines.vertical != null && lines.vertical != previous.vertical
            val down = lines.horizontal != null && lines.horizontal != previous.horizontal
            if (across || down) {
                feedback.performHapticFeedback(InteractionHaptic.SNAPPED.type)
            }
            previous = lines
        }
    }
    val isOnALine by remember(guides) { derivedStateOf { !guides().isEmpty } }
    if (!isOnALine) return
    Spacer(
        modifier = Modifier
            .fillMaxSize()
            .clearAndSetSemantics {}
            .drawBehind {
                val stroke = GuideLineWidth.toPx()
                val lines = guides()
                lines.vertical?.let { x ->
                    val px = x.dp.toPx()
                    drawLine(Color.Yellow, Offset(px, 0f), Offset(px, size.height), stroke)
                }
                lines.horizontal?.let { y ->
                    val py = y.dp.toPx()
                    drawLine(Color.Yellow, Offset(0f, py), Offset(size.width, py), stroke)
                }
            }
    )
}

@Composable
private fun WalkShareInteractiveBoxSurface(
    commit: BoxGestureCommit,
    frames: WalkShareBoxFrames,
    layout: WalkShareLayout,
    liveOffset: () -> WalkSharePoint,
    metricDp: () -> Float,
    accessibility: BoxAccessibilityData,
    onLiveTransform: (WalkShareSize, Double) -> Unit,
    onAction: (WalkShareAction) -> Unit,
    content: @Composable () -> Unit
) {
    val density = LocalDensity.current
    val widget = commit.widget
    val currentCommit by rememberUpdatedState(commit)
    val currentLayout by rememberUpdatedState(layout)
    val currentOnAction by rememberUpdatedState(onAction)

    Box(
        modifier = Modifier
            .pointerInput(widget, density) {
                detectTransformOrTap(
                    onUpdate = { panPx, zoom ->
                        frames.arranging = widget
                        onLiveTransform(panPx.toWalkShareSize(density.density), zoom.toDouble())
                    },
                    onEnd = { panPx, zoom, wasTap ->
                        onLiveTransform(WalkShareSize.Zero, 1.0)
                        frames.arranging = null
                        val snapshot = currentCommit
                        commitBoxGesture(
                            commit = snapshot,
                            gesture = BoxGesture(
                                wasTap = wasTap,
                                panDp = panPx.toWalkShareSize(density.density),
                                zoom = zoom.toDouble(),
                                boxSize = frames.size(widget),
                                displayedScale = frames.scale(widget),
                                others = otherFrames(widget, currentLayout, snapshot.canvasSize, frames)
                            ),
                            onAction = currentOnAction
                        )
                    }
                )
            }
            .graphicsLayer {
                val offset = liveOffset()
                translationX = offset.x.dp.toPx()
                translationY = offset.y.dp.toPx()
            }
            .selectionDashedOutline(isSelected = commit.isSelected, metricDp = metricDp)
            .semantics(mergeDescendants = true) {
                contentDescription = accessibility.label
                stateDescription = accessibility.placementDescription
                role = Role.Button
                selected = commit.isSelected
                onClick(label = accessibility.hint) {
                    currentOnAction(WalkShareAction.SelectWidget(if (currentCommit.isSelected) null else widget))
                    true
                }
                customActions = accessibility.actions
            }
            .testTag(OpenHikesTestTags.walkShareBox(widget.rawValue))
    ) {
        content()
    }
}

/** What a box's gesture is let go against: the box and the card as they stood when it began. */
private data class BoxGestureCommit(
    val widget: WalkShareWidget,
    val placement: WalkShareWidgetPlacement,
    val canvasSize: WalkShareSize,
    val isSelected: Boolean
)

private data class BoxGesture(
    val wasTap: Boolean,
    val panDp: WalkShareSize,
    val zoom: Double,
    val boxSize: WalkShareSize,
    /** The scale the box was drawn at when it had [boxSize]. */
    val displayedScale: Double,
    val others: List<WalkShareRect>
)

private fun otherFrames(
    widget: WalkShareWidget,
    layout: WalkShareLayout,
    canvas: WalkShareSize,
    frames: WalkShareBoxFrames
): List<WalkShareRect> = WalkShareWidget.entries
    .filter { it != widget && frames.isShown(it) }
    .mapNotNull { frames.drawnFrame(it, layout, canvas) }

private fun commitBoxGesture(commit: BoxGestureCommit, gesture: BoxGesture, onAction: (WalkShareAction) -> Unit) {
    if (gesture.wasTap) {
        onAction(WalkShareAction.SelectWidget(if (commit.isSelected) null else commit.widget))
        return
    }
    onAction(WalkShareAction.SelectWidget(commit.widget))
    if (gesture.panDp.width != 0.0 || gesture.panDp.height != 0.0) {
        val moved = WalkShareLayout.target(
            center = commit.placement.center,
            translation = gesture.panDp,
            boxSize = gesture.boxSize,
            canvas = commit.canvasSize,
            others = gesture.others
        )
        onAction(WalkShareAction.PlaceWidget(commit.widget, moved.stored))
    }
    if (abs(gesture.zoom - 1.0) > ZOOM_TOLERANCE) {
        val requested = WalkShareWidgetPlacement.clampedScale(commit.placement.scale * gesture.zoom)
        val scaleBase = gesture.displayedScale.takeIf { it > 0.0 } ?: commit.placement.scale
        val ratio = requested / scaleBase
        val expectedBox = WalkShareSize(width = gesture.boxSize.width * ratio, height = gesture.boxSize.height * ratio)
        val fit = WalkShareLayout.fitFactor(expectedBox, commit.canvasSize)
        val fittedScale = WalkShareWidgetPlacement.clampedScale(requested * fit)
        val fittedBox = WalkShareSize(width = expectedBox.width * fit, height = expectedBox.height * fit)
        onAction(WalkShareAction.ResizeWidget(commit.widget, fittedScale, fittedBox))
    }
}

private fun Offset.toWalkShareSize(density: Float): WalkShareSize = WalkShareSize(
    width = (x / density).toDouble(),
    height = (y / density).toDouble()
)

private fun Modifier.selectionDashedOutline(isSelected: Boolean, metricDp: () -> Float): Modifier {
    if (!isSelected) return this
    return drawBehind {
        val outsetPx = WalkShareCardMetrics.SELECTION_OUTLINE_OUTSET.dp.toPx()
        val strokePx = WalkShareCardMetrics.SELECTION_OUTLINE_WIDTH.dp.toPx()
        val radiusPx = (WalkShareCardMetrics.SELECTION_OUTLINE_RADIUS * metricDp()).dp.toPx()
        val dashPx = WalkShareCardMetrics.SELECTION_OUTLINE_DASH.dp.toPx()
        val gapPx = WalkShareCardMetrics.SELECTION_OUTLINE_GAP.dp.toPx()
        drawRoundRect(
            color = Color.White,
            topLeft = Offset(-outsetPx, -outsetPx),
            size = Size(size.width + outsetPx * 2f, size.height + outsetPx * 2f),
            cornerRadius = CornerRadius(radiusPx, radiusPx),
            style = Stroke(
                width = strokePx,
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(dashPx, gapPx), 0f)
            )
        )
    }
}

private suspend fun PointerInputScope.detectTransformOrTap(
    onUpdate: (panPx: Offset, zoom: Float) -> Unit,
    onEnd: (panPx: Offset, zoom: Float, wasTap: Boolean) -> Unit
) {
    val touchSlop = viewConfiguration.touchSlop
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false)
        var totalPan = Offset.Zero
        var totalZoom = 1f
        var pastTouchSlop = false
        var multiTouchSeen = false

        do {
            val event = awaitPointerEvent()
            if (event.changes.count { it.pressed } > 1) multiTouchSeen = true
            totalPan += event.calculatePan()
            totalZoom *= event.calculateZoom()

            if (!pastTouchSlop) {
                val movedDistance = hypot(totalPan.x.toDouble(), totalPan.y.toDouble())
                if (movedDistance > touchSlop || abs(totalZoom - 1f) > ZOOM_TOLERANCE || multiTouchSeen) {
                    pastTouchSlop = true
                }
            }
            if (pastTouchSlop) {
                event.changes.forEach { change -> if (change.positionChanged()) change.consume() }
                onUpdate(totalPan, totalZoom)
            }
        } while (event.changes.any { it.pressed })

        onEnd(totalPan, totalZoom, !pastTouchSlop && !multiTouchSeen)
    }
}

private data class BoxAccessibilityData(
    val label: String,
    val placementDescription: String,
    val hint: String,
    val actions: List<CustomAccessibilityAction>
)

@Composable
private fun rememberBoxAccessibility(
    widget: WalkShareWidget,
    spokenFigures: String,
    placementDescription: String,
    boxSizeProvider: () -> WalkShareSize,
    scaleProvider: () -> Double,
    onAction: (WalkShareAction) -> Unit
): BoxAccessibilityData {
    val label = when (widget) {
        WalkShareWidget.STATS -> {
            val statsLabel = stringResource(R.string.walk_share_box_stats_label)
            remember(statsLabel, spokenFigures) {
                if (spokenFigures.isBlank()) statsLabel else "$statsLabel, $spokenFigures"
            }
        }
        WalkShareWidget.ROUTE -> stringResource(R.string.walk_share_box_route_label)
        WalkShareWidget.ELEVATION -> stringResource(R.string.walk_share_box_elevation_label)
    }
    val hint = stringResource(R.string.walk_share_box_options_hint)
    val actions = listOf(
        CustomAccessibilityAction(stringResource(R.string.walk_share_action_move_up)) {
            onAction(WalkShareAction.StepWidget(widget, WalkShareStep.UP, boxSizeProvider()))
            true
        },
        CustomAccessibilityAction(stringResource(R.string.walk_share_action_move_down)) {
            onAction(WalkShareAction.StepWidget(widget, WalkShareStep.DOWN, boxSizeProvider()))
            true
        },
        CustomAccessibilityAction(stringResource(R.string.walk_share_action_move_left)) {
            onAction(WalkShareAction.StepWidget(widget, WalkShareStep.LEFT, boxSizeProvider()))
            true
        },
        CustomAccessibilityAction(stringResource(R.string.walk_share_action_move_right)) {
            onAction(WalkShareAction.StepWidget(widget, WalkShareStep.RIGHT, boxSizeProvider()))
            true
        },
        CustomAccessibilityAction(stringResource(R.string.walk_share_action_center)) {
            onAction(WalkShareAction.CenterWidget(widget, boxSizeProvider()))
            true
        },
        CustomAccessibilityAction(stringResource(R.string.walk_share_action_larger)) {
            onAction(WalkShareAction.RescaleWidget(widget, larger = true, boxSizeProvider(), scaleProvider()))
            true
        },
        CustomAccessibilityAction(stringResource(R.string.walk_share_action_smaller)) {
            onAction(WalkShareAction.RescaleWidget(widget, larger = false, boxSizeProvider(), scaleProvider()))
            true
        },
        CustomAccessibilityAction(stringResource(R.string.walk_share_hide)) {
            onAction(WalkShareAction.SetBoxHidden(widget, hidden = true))
            true
        }
    )
    return BoxAccessibilityData(
        label = label,
        placementDescription = placementDescription,
        hint = hint,
        actions = actions
    )
}

@Composable
@ReadOnlyComposable
private fun rememberPhotoAccessibilityActions(onAction: (WalkShareAction) -> Unit): List<CustomAccessibilityAction> =
    listOf(
        CustomAccessibilityAction(stringResource(R.string.walk_share_action_zoom_in)) {
            onAction(WalkShareAction.ZoomPhoto(zoomIn = true))
            true
        },
        CustomAccessibilityAction(stringResource(R.string.walk_share_action_zoom_out)) {
            onAction(WalkShareAction.ZoomPhoto(zoomIn = false))
            true
        },
        CustomAccessibilityAction(stringResource(R.string.walk_share_action_move_up)) {
            onAction(WalkShareAction.StepPhoto(WalkShareStep.UP))
            true
        },
        CustomAccessibilityAction(stringResource(R.string.walk_share_action_move_down)) {
            onAction(WalkShareAction.StepPhoto(WalkShareStep.DOWN))
            true
        },
        CustomAccessibilityAction(stringResource(R.string.walk_share_action_move_left)) {
            onAction(WalkShareAction.StepPhoto(WalkShareStep.LEFT))
            true
        },
        CustomAccessibilityAction(stringResource(R.string.walk_share_action_move_right)) {
            onAction(WalkShareAction.StepPhoto(WalkShareStep.RIGHT))
            true
        }
    )
