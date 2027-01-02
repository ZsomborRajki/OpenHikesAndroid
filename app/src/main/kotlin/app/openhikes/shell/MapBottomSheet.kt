package app.openhikes.shell

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.AnchoredDraggableDefaults
import androidx.compose.foundation.gestures.AnchoredDraggableState
import androidx.compose.foundation.gestures.DraggableAnchors
import androidx.compose.foundation.gestures.FlingBehavior
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.ScrollScope
import androidx.compose.foundation.gestures.anchoredDraggable
import androidx.compose.foundation.gestures.animateTo
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import app.openhikes.R
import app.openhikes.core.designsystem.theme.mapSheetSurface
import app.openhikes.core.ui.components.LocalSheetHidesCutRows
import app.openhikes.core.ui.testing.OpenHikesTestTags
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

/** What the lowered sheet shows whatever the text size: its handle, and the padding around a header. */
private val SheetPeekFixedHeight = 64.dp

/** The room a header's two lines take at the normal text size, and its 48dp buttons at any smaller one. */
private val SheetPeekMinTextHeight = 48.dp

/** Distance from the window's top edge to the fully expanded sheet when nothing sits above it. */
internal val SheetTopSafeMargin = 16.dp
private val SheetCornerRadius = 28.dp
private val SheetElevation = 8.dp
private val TouchTargetMinSize = 48.dp
internal const val SHEET_HALF_SCREEN_TOP_FRACTION = 0.48f
private const val DETENT_GAP_DP = 40
private const val DRAG_POSITIONAL_THRESHOLD = 0.4f

/**
 * How much of the lowered sheet shows above the system bar: its handle and a header of two lines, the
 * title and the line under it, so neither is cut at any text size. 112dp at the normal one.
 *
 * Worked out from the text styles and not measured from the header on screen, so that the sheet, and
 * the map chrome and camera that stand clear of it, never move when a screen opens or its header
 * loads. What large text moves under a header waits for the sheet to rise; see [LocalSheetHidesCutRows].
 */
@Composable
@ReadOnlyComposable
internal fun sheetPeekContentHeight(): Dp {
    val density = LocalDensity.current
    val typography = MaterialTheme.typography
    val textHeight = density.lineHeight(typography.titleLarge) + density.lineHeight(typography.labelLarge)
    return SheetPeekFixedHeight + textHeight.coerceAtLeast(SheetPeekMinTextHeight)
}

/**
 * The height a line of [style] is drawn at. Android enlarges large text by less than small text, and
 * Compose keeps a line's proportion to its letters, so the line grows as the font size does:
 * converting the line height itself would come out too low.
 */
private fun Density.lineHeight(style: TextStyle): Dp =
    style.fontSize.toDp() * (style.lineHeight.value / style.fontSize.value)

/**
 * Persistent Material 3 Expressive 3-detent bottom sheet (`PEEK`, `HALF`, `EXPANDED`)
 * hosting the shared Navigation 3 content over the full-bleed map.
 *
 * Scrolling content moves the sheet before it scrolls itself, as Google Maps' sheet does: swiping
 * up on a list raises the sheet to full height first and only then scrolls the list, and swiping
 * down on a list already at its top lowers the sheet. See [SheetNestedScrollConnection].
 *
 * [content] is given the sheet's top edge as it moves, to be read while measuring or drawing only.
 * It and the edge [onSheetTopOffsetChange] reports are each one lambda for the sheet's life, so a
 * new detent never recomposes the map and the chrome docked to the sheet.
 *
 * [isHidden] slides the sheet below the window, keeping its detent and content, while the hiker
 * looks at the bare map. The top edge it reports for docking map chrome then rests on the
 * navigation bar, so the map credits sit at the window's bottom instead of on the vanished sheet.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun MapBottomSheet(
    detent: SheetDetent,
    onDetentChange: (SheetDetent) -> Unit,
    onSheetTopOffsetChange: (() -> Float) -> Unit,
    modifier: Modifier = Modifier,
    expandedTop: Dp = SheetTopSafeMargin,
    isHidden: Boolean = false,
    content: @Composable (sheetTopPx: () -> Float) -> Unit
) {
    val density = LocalDensity.current
    val bottomPadding = WindowInsets.navigationBars.union(WindowInsets.ime).asPaddingValues().calculateBottomPadding()

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val fullHeightPx = with(density) { maxHeight.toPx() }
        val bottomInsetPx = with(density) { bottomPadding.toPx() }
        val expandedTopPx = with(density) { expandedTop.toPx() }
        val anchors = rememberSheetAnchors(
            fullHeightPx = fullHeightPx,
            bottomInsetPx = bottomInsetPx,
            expandedTopPx = expandedTopPx
        )
        val draggableState = rememberSyncedSheetState(
            detent = detent,
            anchors = anchors,
            onDetentChange = onDetentChange
        )

        // Read as state inside the lambdas below, which must stay the same ones: whoever holds the
        // sheet's top edge would otherwise run again for every new detent or window inset.
        val currentAnchors by rememberUpdatedState(anchors)
        val currentDetent by rememberUpdatedState(detent)
        val currentFullHeightPx by rememberUpdatedState(fullHeightPx)
        val currentBottomInsetPx by rememberUpdatedState(bottomInsetPx)
        val restingTopPx: () -> Float = remember(draggableState) {
            {
                val offset = draggableState.offset
                if (offset.isNaN()) currentAnchors.positionOf(currentDetent) else offset
            }
        }
        val hideFraction = animateFloatAsState(
            targetValue = if (isHidden) 1f else 0f,
            animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
            label = "sheetHide"
        )
        // Read while placing only, so sliding the sheet away never recomposes it or map chrome.
        val currentTopPx: () -> Float = remember(restingTopPx, hideFraction) {
            { lerp(restingTopPx(), currentFullHeightPx, hideFraction.value) }
        }
        val dockTopPx: () -> Float = remember(restingTopPx, hideFraction) {
            { lerp(restingTopPx(), currentFullHeightPx - currentBottomInsetPx, hideFraction.value) }
        }
        LaunchedEffect(dockTopPx) { onSheetTopOffsetChange(dockTopPx) }

        val sheetHeightDp = with(density) { (fullHeightPx - expandedTopPx).coerceAtLeast(0f).toDp() }

        MapBottomSheetSurface(
            detent = detent,
            draggableState = draggableState,
            sheetHeight = sheetHeightDp,
            fullHeightPx = fullHeightPx,
            bottomPadding = bottomPadding,
            offsetProvider = currentTopPx,
            onDetentChange = onDetentChange,
            isHidden = isHidden,
            content = remember(content, currentTopPx) { { content(currentTopPx) } }
        )
    }
}

@Composable
private fun rememberSheetAnchors(
    fullHeightPx: Float,
    bottomInsetPx: Float,
    expandedTopPx: Float
): DraggableAnchors<SheetDetent> {
    val density = LocalDensity.current
    val peekContentHeight = sheetPeekContentHeight()
    val peekHeightPx = with(density) { peekContentHeight.toPx() } + bottomInsetPx
    val minGapPx = with(density) { DETENT_GAP_DP.dp.toPx() }
    return remember(fullHeightPx, peekHeightPx, expandedTopPx, minGapPx) {
        val peekTopPx = (fullHeightPx - peekHeightPx).coerceAtLeast(expandedTopPx + minGapPx * 2f)
        val halfTopPx = (fullHeightPx * SHEET_HALF_SCREEN_TOP_FRACTION)
            .coerceIn(expandedTopPx + minGapPx, peekTopPx - minGapPx)
        DraggableAnchors {
            SheetDetent.EXPANDED at expandedTopPx
            SheetDetent.HALF at halfTopPx
            SheetDetent.PEEK at peekTopPx
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun rememberSyncedSheetState(
    detent: SheetDetent,
    anchors: DraggableAnchors<SheetDetent>,
    onDetentChange: (SheetDetent) -> Unit
): AnchoredDraggableState<SheetDetent> {
    val motionScheme = MaterialTheme.motionScheme
    val draggableState = remember { AnchoredDraggableState(initialValue = detent) }
    val currentDetent by rememberUpdatedState(detent)
    val currentOnDetentChange by rememberUpdatedState(onDetentChange)

    LaunchedEffect(anchors) {
        draggableState.updateAnchors(anchors, newTarget = currentDetent)
    }
    LaunchedEffect(detent) {
        if (draggableState.targetValue != detent && draggableState.anchors.hasPositionFor(detent)) {
            draggableState.animateTo(detent, motionScheme.defaultSpatialSpec())
        }
    }
    // Only a detent the sheet settled on after it was made goes back up: reporting the one it
    // started on would undo a detent asked for in the same first frame, as a link opened from a
    // cold start does, before the sheet had anchors to move to it. A sheet caught and dropped back
    // where it last settled changes nothing here: [CaughtSheetFlingBehavior] reports that one.
    LaunchedEffect(draggableState) {
        snapshotFlow { draggableState.settledValue }.drop(1).collect { currentOnDetentChange(it) }
    }
    return draggableState
}

// Keep the sheet composed through its slide. Clearing semantics hides it from TalkBack only.
// Disable the immediate focus targets and keep traversal out of nested groups such as lists.
private val HiddenSheet = Modifier
    .clearAndSetSemantics {}
    .focusProperties { onEnter = { cancelFocusChange() } }
    .focusGroup()
    .focusProperties { canFocus = false }

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun MapBottomSheetSurface(
    detent: SheetDetent,
    draggableState: AnchoredDraggableState<SheetDetent>,
    sheetHeight: Dp,
    fullHeightPx: Float,
    bottomPadding: Dp,
    offsetProvider: () -> Float,
    onDetentChange: (SheetDetent) -> Unit,
    isHidden: Boolean,
    content: @Composable () -> Unit
) {
    val flingBehavior = rememberSheetFlingBehavior(detent, draggableState, onDetentChange)
    val nestedScrollConnection = rememberSheetNestedScrollConnection(draggableState, flingBehavior)

    Surface(
        color = MaterialTheme.colorScheme.mapSheetSurface,
        shape = RoundedCornerShape(topStart = SheetCornerRadius, topEnd = SheetCornerRadius),
        shadowElevation = SheetElevation,
        modifier = Modifier
            .fillMaxWidth()
            .height(sheetHeight)
            .offset { IntOffset(0, offsetProvider().roundToInt()) }
            .sheetNestedScroll(nestedScrollConnection)
            .anchoredDraggable(
                state = draggableState,
                orientation = Orientation.Vertical,
                enabled = !isHidden,
                flingBehavior = flingBehavior
            )
            .testTag(OpenHikesTestTags.MAP_SHEET)
            .then(if (isHidden) HiddenSheet else Modifier)
    ) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.TopStart
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .visibleSheetHeight(fullHeightPx = fullHeightPx, offsetProvider = offsetProvider)
                    .padding(bottom = bottomPadding)
            ) {
                SheetDragHandle(
                    enabled = !isHidden,
                    detent = detent,
                    onCycleDetent = {
                        val next = when (detent) {
                            SheetDetent.PEEK -> SheetDetent.HALF
                            SheetDetent.HALF -> SheetDetent.EXPANDED
                            SheetDetent.EXPANDED -> SheetDetent.PEEK
                        }
                        onDetentChange(next)
                    },
                    onExpand = { onDetentChange(SheetDetent.EXPANDED) },
                    onCollapse = { onDetentChange(SheetDetent.PEEK) }
                )
                Box(modifier = Modifier.weight(1f)) {
                    CompositionLocalProvider(
                        LocalSheetHidesCutRows provides (LocalDensity.current.fontScale > 1f),
                        content = content
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun rememberSheetFlingBehavior(
    detent: SheetDetent,
    draggableState: AnchoredDraggableState<SheetDetent>,
    onDetentChange: (SheetDetent) -> Unit
): FlingBehavior {
    val settling = AnchoredDraggableDefaults.flingBehavior(
        state = draggableState,
        positionalThreshold = { distance -> distance * DRAG_POSITIONAL_THRESHOLD },
        animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec()
    )
    val currentDetent by rememberUpdatedState(detent)
    val currentOnDetentChange by rememberUpdatedState(onDetentChange)
    return remember(settling, draggableState) {
        CaughtSheetFlingBehavior(
            settling = settling,
            state = draggableState,
            askedDetent = { currentDetent },
            onDetentChange = { currentOnDetentChange(it) }
        )
    }
}

/**
 * Settles a sheet the hiker lets go of as [settling] does, and reports the detent it came back to when
 * it was caught on its way to [askedDetent]. It last settled on that same one, so nothing about
 * [AnchoredDraggableState.settledValue] changes, and its owner would go on believing it had risen.
 */
private class CaughtSheetFlingBehavior(
    private val settling: FlingBehavior,
    private val state: AnchoredDraggableState<SheetDetent>,
    private val askedDetent: () -> SheetDetent,
    private val onDetentChange: (SheetDetent) -> Unit
) : FlingBehavior {
    override suspend fun ScrollScope.performFling(initialVelocity: Float): Float {
        val left = with(settling) { performFling(initialVelocity) }
        val restsAt = state.anchors.closestAnchor(state.requireOffset())
        if (restsAt == state.settledValue && restsAt != askedDetent()) onDetentChange(restsAt)
        return left
    }
}

/**
 * Hands vertical scrolling in the sheet's content to the sheet first while it can still rise, and
 * whatever the content leaves over afterwards, so lists inside the sheet raise and lower it.
 *
 * Only the hiker's own drags and flings move the sheet. A list scrolling itself (a fling coasting,
 * an animated scroll) never does. Flings end on a detent through the sheet's [FlingBehavior], so a
 * swipe that moved the sheet settles exactly as a drag on the sheet itself would.
 *
 * A mouse wheel or trackpad scroll moves the sheet with no pointer pressed and no fling to follow,
 * so it would leave the sheet between detents. When the sheet moved that way it settles, once the
 * scrolling pauses, on the next detent in the direction it was scrolled: one wheel tick at half
 * height raises the sheet, and the next ones scroll the list. [isPointerDown] tells the two apart;
 * the sheet surface keeps it current.
 */
internal class SheetNestedScrollConnection(
    private val state: AnchoredDraggableState<SheetDetent>,
    private val flingBehavior: () -> FlingBehavior,
    private val settleScope: CoroutineScope
) : NestedScrollConnection {
    var isPointerDown = false
    private var pendingWheelSettle: Job? = null

    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        val delta = available.y
        return if (delta < 0f && source == NestedScrollSource.UserInput) {
            Offset(x = 0f, y = moveSheet(delta))
        } else {
            Offset.Zero
        }
    }

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
        if (source == NestedScrollSource.UserInput) {
            Offset(x = 0f, y = moveSheet(available.y))
        } else {
            Offset.Zero
        }

    override suspend fun onPreFling(available: Velocity): Velocity {
        pendingWheelSettle?.cancel()
        val velocity = available.y
        val offset = state.offset
        val isBelowTop = !offset.isNaN() && offset > state.anchors.minPosition()
        return if (velocity < 0f && isBelowTop) {
            settle(velocity)
            Velocity(x = 0f, y = velocity)
        } else {
            Velocity.Zero
        }
    }

    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
        pendingWheelSettle?.cancel()
        if (state.offset.isNaN()) return Velocity.Zero
        settle(available.y)
        return Velocity(x = 0f, y = available.y)
    }

    private fun moveSheet(delta: Float): Float {
        val moved = state.dispatchRawDelta(delta)
        if (moved != 0f && !isPointerDown) {
            pendingWheelSettle?.cancel()
            pendingWheelSettle = settleScope.launch {
                delay(WHEEL_SETTLE_PAUSE_MILLIS)
                settle(if (moved < 0f) -WHEEL_SETTLE_VELOCITY else WHEEL_SETTLE_VELOCITY)
            }
        }
        return moved
    }

    private suspend fun settle(velocity: Float) {
        if (state.offset.isNaN()) return
        state.anchoredDrag {
            val sheetScroll = object : ScrollScope {
                override fun scrollBy(pixels: Float): Float {
                    val before = state.requireOffset()
                    dragTo(before + pixels)
                    return state.requireOffset() - before
                }
            }
            with(flingBehavior()) { sheetScroll.performFling(velocity) }
        }
    }
}

@Composable
private fun rememberSheetNestedScrollConnection(
    draggableState: AnchoredDraggableState<SheetDetent>,
    flingBehavior: FlingBehavior
): SheetNestedScrollConnection {
    val currentFlingBehavior by rememberUpdatedState(flingBehavior)
    val settleScope = rememberCoroutineScope()
    return remember(draggableState, settleScope) {
        SheetNestedScrollConnection(
            state = draggableState,
            flingBehavior = { currentFlingBehavior },
            settleScope = settleScope
        )
    }
}

/**
 * Hands the sheet's content scrolling to [connection], and keeps it told whether a pointer is
 * pressed on the sheet, without consuming anything.
 */
private fun Modifier.sheetNestedScroll(connection: SheetNestedScrollConnection): Modifier = this
    .nestedScroll(connection)
    .pointerInput(connection) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                connection.isPointerDown = event.changes.any { it.pressed }
            }
        }
    }

/** The height of the sheet showing above the window's bottom with its top at [topPx]. */
private fun visibleSheetHeightPx(fullHeightPx: Float, topPx: Float, sheetHeightPx: Int): Int =
    (fullHeightPx - topPx).roundToInt().coerceIn(0, sheetHeightPx)

/** How long a wheel or trackpad has to stop before a sheet it moved settles. */
private const val WHEEL_SETTLE_PAUSE_MILLIS = 120L

/**
 * Fling speed, in pixels per second, that a wheel-moved sheet settles with: well above the speed
 * at which the sheet's fling picks the next detent over the nearest one.
 */
private const val WHEEL_SETTLE_VELOCITY = 4_000f

private fun Modifier.visibleSheetHeight(fullHeightPx: Float, offsetProvider: () -> Float): Modifier =
    layout { measurable, constraints ->
        val visibleHeight = visibleSheetHeightPx(fullHeightPx, offsetProvider(), constraints.maxHeight)
        val placeable = measurable.measure(
            constraints.copy(minHeight = visibleHeight, maxHeight = visibleHeight)
        )
        layout(placeable.width, placeable.height) {
            // Once off screen, skip the whole subtree so Tab can wrap between remaining map controls.
            if (visibleHeight > 0) placeable.place(0, 0)
        }
    }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SheetDragHandle(
    enabled: Boolean,
    detent: SheetDetent,
    onCycleDetent: () -> Unit,
    onExpand: () -> Unit,
    onCollapse: () -> Unit
) {
    val expandLabel = stringResource(R.string.map_sheet_expand_action)
    val collapseLabel = stringResource(R.string.map_sheet_collapse_action)
    val actions = buildList {
        if (detent != SheetDetent.EXPANDED) {
            add(
                CustomAccessibilityAction(expandLabel) {
                    onExpand()
                    true
                }
            )
        }
        if (detent != SheetDetent.PEEK) {
            add(
                CustomAccessibilityAction(collapseLabel) {
                    onCollapse()
                    true
                }
            )
        }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = TouchTargetMinSize)
            .clickable(enabled = enabled, onClick = onCycleDetent)
            .semantics { customActions = actions }
            .testTag(OpenHikesTestTags.SHEET_DRAG_HANDLE),
        contentAlignment = Alignment.Center
    ) {
        BottomSheetDefaults.DragHandle(width = 40.dp, color = MaterialTheme.colorScheme.outline)
    }
}
