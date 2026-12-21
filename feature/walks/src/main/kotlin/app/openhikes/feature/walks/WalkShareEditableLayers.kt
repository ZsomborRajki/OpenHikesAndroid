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
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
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
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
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
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import app.openhikes.core.model.WalkShareGround
import app.openhikes.core.model.WalkShareGuides
import app.openhikes.core.model.WalkShareLayout
import app.openhikes.core.model.WalkSharePhotoFrame
import app.openhikes.core.model.WalkSharePoint
import app.openhikes.core.model.WalkShareRect
import app.openhikes.core.model.WalkShareSize
import app.openhikes.core.model.WalkShareStep
import app.openhikes.core.model.WalkShareWidget
import app.openhikes.core.model.WalkShareWidgetPlacement
import app.openhikes.core.model.drawnCenter
import app.openhikes.core.model.fitFactor
import app.openhikes.core.model.target
import app.openhikes.core.ui.testing.OpenHikesTestTags
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

private const val HALF_FACTOR = 2.0
private const val ZOOM_TOLERANCE = 0.005f
private val GuideLineWidth = 1.dp

/**
 * What the boxes on a card know about each other, held by the card for as long as it is shown:
 * each box's size as drawn (which only the box can measure), where each is drawn at this moment of
 * a drag, and which box is being arranged.
 *
 * Sizes line a dragged box up with the others and stand the selected box's options beside it; the
 * live frame of the figures lays the scrim under them. Each is read by the leaf that needs it, in
 * the phase that needs it, so a drag recomposes the box under the finger and nothing else.
 */
@Stable
internal class WalkShareBoxFrames {
    private val sizes = mutableStateMapOf<WalkShareWidget, WalkShareSize>()
    private val liveFrames = mutableStateMapOf<WalkShareWidget, WalkShareRect>()

    /** The box being dragged or pinched, whose options are put away until it is let go. */
    var arranging: WalkShareWidget? by mutableStateOf(null)

    fun size(widget: WalkShareWidget): WalkShareSize = sizes[widget] ?: WalkShareSize.Zero

    fun noteSize(widget: WalkShareWidget, size: WalkShareSize) {
        if (sizes[widget] != size) sizes[widget] = size
    }

    fun noteLiveFrame(widget: WalkShareWidget, frame: WalkShareRect) {
        if (liveFrames[widget] != frame) liveFrames[widget] = frame
    }

    /** Where [widget] is drawn this moment, while it is shown and measured. */
    fun liveFrame(widget: WalkShareWidget): WalkShareRect? = liveFrames[widget]

    fun forget(widget: WalkShareWidget) {
        liveFrames.remove(widget)
        if (arranging == widget) arranging = null
    }

    /** Where [widget] is drawn at rest on a card of [canvas], or `null` before it is measured. */
    fun drawnFrame(widget: WalkShareWidget, layout: WalkShareLayout, canvas: WalkShareSize): WalkShareRect? {
        val size = sizes[widget]?.takeIf { it.width > 0.0 && it.height > 0.0 } ?: return null
        return WalkShareRect.centered(WalkShareLayout.drawnCenter(layout.placement(widget).center, size, canvas), size)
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

    val liveFrame = remember(photoFrame, liveTranslationDp, liveMagnification, photoSize, canvasSize) {
        val base = photoFrame.clamped(image = photoSize, canvas = canvasSize)
        if (liveTranslationDp == WalkShareSize.Zero && liveMagnification == 1.0) {
            base
        } else {
            base.moved(liveTranslationDp, liveMagnification, photoSize, canvasSize)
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
 * Interactive box supporting local-state drag/pinch (preventing parent recomposition during
 * gestures and avoiding self-chasing coordinates), snapping onto the card's margins and middles and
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
    val density = LocalDensity.current
    var liveTranslationDp by remember(widget) { mutableStateOf(WalkShareSize.Zero) }
    var liveMagnification by remember(widget) { mutableDoubleStateOf(1.0) }

    val layout = content.layout
    val placement = layout.placement(widget)
    val unitDp = WalkShareLayout.unit(canvasSize).toFloat()
    val settledDrawing = rememberMeasuredBox(widget, content, placement.scale)
    val drawing = if (liveMagnification == 1.0) {
        settledDrawing
    } else {
        rememberMeasuredBox(widget, content, placement.scale * liveMagnification)
    }
    val metricDp = drawing.metric * unitDp
    val effectiveScale = drawing.metric.toDouble()
    val boxSize = frames.size(widget)
    val isMoving = liveTranslationDp != WalkShareSize.Zero
    val others = if (isMoving) otherFrames(widget, layout, canvasSize, frames) else emptyList()
    val liveTarget = WalkShareLayout.target(placement.center, liveTranslationDp, boxSize, canvasSize, others)
    val atRest = WalkShareLayout.drawnCenter(placement.center, boxSize, canvasSize)
    if (boxSize.width > 0.0) {
        SideEffect { frames.noteLiveFrame(widget, WalkShareRect.centered(liveTarget.center, boxSize)) }
    }
    // A box taken off the card (hidden, or the route when the map lands) lines nothing up and lays no scrim.
    DisposableEffect(widget, frames) { onDispose { frames.forget(widget) } }
    val accessibility = rememberBoxAccessibility(
        widget = widget,
        spokenFigures = content.stats.spoken,
        placementDescription = rememberWalkSharePlacement(placement.center, settledDrawing, canvasSize),
        boxSizeProvider = { frames.size(widget) },
        scaleProvider = { effectiveScale },
        onAction = onAction
    )
    val currentBacking = rememberUpdatedState(backing)

    Box(modifier = modifier.fillMaxSize()) {
        if (isMoving) WalkShareGuideLines(liveTarget.guides)
        WalkShareClampedBoxLayout(placement.center, canvasSize, { frames.noteSize(widget, it) }) {
            WalkShareInteractiveBoxSurface(
                commit = BoxGestureCommit(widget, placement, effectiveScale, canvasSize, isSelected),
                frames = frames,
                layout = layout,
                liveDeltaXPx = with(density) { (liveTarget.center.x - atRest.x).dp.toPx() },
                liveDeltaYPx = with(density) { (liveTarget.center.y - atRest.y).dp.toPx() },
                metricDp = metricDp,
                accessibility = accessibility,
                onLiveTransform = { panDp, zoom ->
                    liveTranslationDp = panDp
                    liveMagnification = zoom
                },
                onAction = onAction
            ) {
                WalkShareBoxCanvas(
                    drawing = drawing,
                    unitDp = unitDp,
                    backingOpacity = { backingOpacityUnder(widget, frames, currentBacking.value, canvasSize) }
                )
            }
        }
    }
}

/**
 * [widget] measured on the reference card at [scale], as the export measures it, and measured
 * again only when what it shows or its size changes.
 */
@Composable
private fun rememberMeasuredBox(
    widget: WalkShareWidget,
    content: WalkShareBoxContent,
    scale: Double
): WalkShareBoxDrawing {
    val requested = WalkShareWidgetPlacement.clampedScale(scale).toFloat()
    val reference = WalkShareCardGeometry.referenceCanvas(content.layout.format)
    return remember(widget, content, requested, reference) {
        WalkShareCardGeometry.measure(widget, content, requested, reference)
    }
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

/** The lines a dragged box is sitting on, drawn across the card. */
@Composable
private fun WalkShareGuideLines(guides: WalkShareGuides) {
    if (guides.isEmpty) return
    Spacer(
        modifier = Modifier
            .fillMaxSize()
            .clearAndSetSemantics {}
            .drawBehind {
                val stroke = GuideLineWidth.toPx()
                guides.vertical?.let { x ->
                    val px = x.dp.toPx()
                    drawLine(Color.Yellow, Offset(px, 0f), Offset(px, size.height), stroke)
                }
                guides.horizontal?.let { y ->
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
    liveDeltaXPx: Float,
    liveDeltaYPx: Float,
    metricDp: Float,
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
                                others = otherFrames(widget, currentLayout, snapshot.canvasSize, frames)
                            ),
                            onAction = currentOnAction
                        )
                    }
                )
            }
            .graphicsLayer {
                translationX = liveDeltaXPx
                translationY = liveDeltaYPx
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
    val displayedScale: Double,
    val canvasSize: WalkShareSize,
    val isSelected: Boolean
)

private data class BoxGesture(
    val wasTap: Boolean,
    val panDp: WalkShareSize,
    val zoom: Double,
    val boxSize: WalkShareSize,
    val others: List<WalkShareRect>
)

private fun otherFrames(
    widget: WalkShareWidget,
    layout: WalkShareLayout,
    canvas: WalkShareSize,
    frames: WalkShareBoxFrames
): List<WalkShareRect> = WalkShareWidget.entries
    .filter { it != widget && frames.liveFrame(it) != null }
    .mapNotNull { frames.drawnFrame(it, layout, canvas) }

/**
 * Single-pass unconstrained layout measuring a share box at its natural size and clamping its
 * center inside [canvasSize]'s margins and above the wordmark band on the very first pass.
 */
@Composable
private fun WalkShareClampedBoxLayout(
    centerFraction: WalkSharePoint,
    canvasSize: WalkShareSize,
    onMeasuredBoxSize: (WalkShareSize) -> Unit,
    content: @Composable () -> Unit
) {
    Layout(
        content = content,
        modifier = Modifier.fillMaxSize()
    ) { measurables, constraints ->
        val placeable = measurables.first().measure(Constraints())
        val measuredDp = WalkShareSize(
            width = (placeable.width / density).toDouble(),
            height = (placeable.height / density).toDouble()
        )
        onMeasuredBoxSize(measuredDp)
        val clamped = WalkShareLayout.drawnCenter(centerFraction, measuredDp, canvasSize)
        val leftPx = (clamped.x * density - placeable.width / HALF_FACTOR).roundToInt()
        val topPx = (clamped.y * density - placeable.height / HALF_FACTOR).roundToInt()
        layout(constraints.maxWidth, constraints.maxHeight) {
            placeable.place(leftPx, topPx)
        }
    }
}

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
        val scaleBase = commit.displayedScale.takeIf { it > 0.0 } ?: commit.placement.scale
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

private fun Modifier.selectionDashedOutline(isSelected: Boolean, metricDp: Float): Modifier {
    if (!isSelected) return this
    return drawBehind {
        val outsetPx = WalkShareCardMetrics.SELECTION_OUTLINE_OUTSET.dp.toPx()
        val strokePx = WalkShareCardMetrics.SELECTION_OUTLINE_WIDTH.dp.toPx()
        val radiusPx = (WalkShareCardMetrics.SELECTION_OUTLINE_RADIUS * metricDp).dp.toPx()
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
