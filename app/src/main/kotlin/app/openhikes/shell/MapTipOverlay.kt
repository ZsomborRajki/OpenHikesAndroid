package app.openhikes.shell

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openhikes.core.model.FirstRunTip
import app.openhikes.core.model.FirstRunTipsState
import app.openhikes.core.model.MapTipPlacement
import app.openhikes.core.ui.components.FirstRunTipCard
import app.openhikes.core.ui.components.FirstRunTipEndPointerHalfBase
import app.openhikes.core.ui.components.FirstRunTipStyle
import app.openhikes.core.ui.components.TipPointerEdge
import app.openhikes.core.ui.testing.OpenHikesTestTags
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

private val MapTipMaxWidth = 360.dp
private val MapTipNoticeClearance = 60.dp
private val MapTipChromeVerticalGap = 4.dp

/** Clearance for a walk notice in the frame before it is first measured. */
private val MapTipLeadingChromeFallbackHeight = 48.dp
private val EmptyFirstRunTipsFlow: StateFlow<FirstRunTipsState> = MutableStateFlow(FirstRunTipsState.Disabled)

/**
 * Isolated floating map-tip chrome state hosted inside [MapFloatingControls].
 */
@Immutable
data class MapTipChromeState(
    val tipsStateFlow: StateFlow<FirstRunTipsState> = EmptyFirstRunTipsFlow,
    val onCreationPillUsed: (FirstRunTip) -> Unit = {},
    val onTipUsed: (FirstRunTip) -> Unit = {},
    val onDismissTip: (FirstRunTip) -> Unit = {}
)

/**
 * Measured extent of the notices at the map's top leading edge (a walk that began, a basemap that
 * is missing), used to keep map tips clear of them without hoisting recompositions into the map shell.
 */
@Immutable
internal data class MapTipAnchorMetrics(val leadingChromeHeight: Dp = 0.dp)

/**
 * Coarse shell state deciding which main-screen tip, if any, may be drawn over the map. Shared by
 * the top overlay slot and the Record tip slot so both resolve the same [MapTipPlacement].
 */
@Immutable
internal data class MapTipSlotState(
    val tipChrome: MapTipChromeState = MapTipChromeState(),
    val shellLayout: ShellLayout = ShellLayout.BOTTOM_SHEET,
    val sheetDetent: SheetDetent = SheetDetent.PEEK,
    val isOnRoot: Boolean = false,
    val isCommunityChipOffered: Boolean = false,
    val isRecordingActive: Boolean = false,
    val placesChrome: MapPlacesChromeState = MapPlacesChromeState(),
    val communityChrome: MapCommunityChromeState = MapCommunityChromeState()
)

/**
 * Collects layout coordinates from floating map chrome into an isolated [metricsState] read only
 * inside [MapTipOverlaySlot].
 */
@Stable
internal class MapTipAnchorCollector(private val density: Density) {
    private val mutableMetrics = mutableStateOf(MapTipAnchorMetrics())
    val metricsState: State<MapTipAnchorMetrics> = mutableMetrics

    fun onLeadingChromePositioned(coordinates: LayoutCoordinates) {
        val next = MapTipAnchorMetrics(leadingChromeHeight = with(density) { coordinates.size.height.toDp() })
        if (next != mutableMetrics.value) {
            mutableMetrics.value = next
        }
    }
}

@Composable
internal fun rememberMapTipAnchorCollector(): MapTipAnchorCollector {
    val density = LocalDensity.current
    return remember(density) { MapTipAnchorCollector(density) }
}

/**
 * Collects the first-run tips state in this leaf and resolves where the due main-screen tip goes,
 * so a tip appearing or being dismissed never recomposes the surrounding map chrome.
 */
@Composable
private fun rememberMapTipPlacement(slot: MapTipSlotState): MapTipPlacement? {
    val tipsState by slot.tipChrome.tipsStateFlow.collectAsStateWithLifecycle()
    val dueTip = tipsState.currentMainTip ?: return null
    val pill = slot.communityChrome.searchPill()
    return MapTipPlacement.resolve(
        dueMainTip = dueTip,
        creationTipsAreWanted = tipsState.audience.wantsTips,
        isOnRoot = slot.isOnRoot,
        isRecordButtonOffered = slot.isOnRoot && !slot.isRecordingActive,
        areaSearchIsIdle = pill != null && pill.isVisible && pill.isEnabled && !pill.isSearching,
        isSheetCoveringMap = slot.shellLayout == ShellLayout.BOTTOM_SHEET &&
            slot.sheetDetent == SheetDetent.EXPANDED,
        hasVisibleTopSearchPill = slot.placesChrome.searchAreaPill()?.isVisible == true || pill?.isVisible == true,
        areHomeChipsOverMap = slot.shellLayout == ShellLayout.BOTTOM_SHEET && slot.isOnRoot,
        isCommunityChipOffered = slot.isCommunityChipOffered
    )
}

/**
 * Isolated leaf drawing the [FirstRunTip.RECORD_HIKE] tip as the last row of the bottom leading
 * stack. That stack and the Record button rest on one baseline, so a pointer hanging a fixed
 * distance above the card's bottom edge always meets the middle of the button, and the tip pushes
 * the attribution pill up instead of covering it.
 */
@Composable
internal fun RecordTipSlot(slot: MapTipSlotState, modifier: Modifier = Modifier) {
    if (rememberMapTipPlacement(slot) != MapTipPlacement.BesideRecordButton) return
    val minBubbleWidth = MapTipPlacement.minReadableBubbleWidthDp(LocalDensity.current.fontScale).dp
    BoxWithConstraints(contentAlignment = Alignment.BottomEnd, modifier = modifier.fillMaxWidth()) {
        if (maxWidth < minBubbleWidth) return@BoxWithConstraints
        FirstRunTipCard(
            tip = FirstRunTip.RECORD_HIKE,
            style = FirstRunTipStyle.MAP_OVERLAY,
            pointerEdge = TipPointerEdge.END_BOTTOM,
            endPointerBottomPadding = MapActionSize / 2 - FirstRunTipEndPointerHalfBase,
            cardTestTag = OpenHikesTestTags.MAP_TIP,
            onDismiss = { slot.tipChrome.onDismissTip(FirstRunTip.RECORD_HIKE) },
            modifier = Modifier.widthIn(max = MapTipMaxWidth)
        )
    }
}

/**
 * Isolated leaf overlay rendering the main-screen tips that sit at the top of the map (the tips
 * explaining a home chip beneath the chip row, or [FirstRunTip.SEARCH_THIS_AREA] under its pill)
 * without forcing root shell recompositions.
 */
@Composable
internal fun BoxScope.MapTipOverlaySlot(
    slot: MapTipSlotState,
    anchorsState: State<MapTipAnchorMetrics>,
    walkChrome: MapWalkChromeState,
    topStartPadding: Dp,
    topPadding: Dp
) {
    val placement = rememberMapTipPlacement(slot)
    if (placement == null || placement == MapTipPlacement.BesideRecordButton) return
    val tipChrome = slot.tipChrome
    val pill = slot.communityChrome.searchPill()

    val minBubbleWidth = MapTipPlacement.minReadableBubbleWidthDp(LocalDensity.current.fontScale).dp

    BoxWithConstraints(modifier = Modifier.matchParentSize()) {
        val leadingClearance = leadingChromeClearance(
            hasWalkNotice = walkChrome.session.startNotice != null,
            measuredHeight = anchorsState.value.leadingChromeHeight
        )
        when (placement) {
            MapTipPlacement.BesideRecordButton -> Unit
            is MapTipPlacement.UnderHomeChips -> HomeChipMapTipOverlay(
                tip = placement.tip,
                leadingClearance = leadingClearance,
                containerWidth = maxWidth,
                minBubbleWidth = minBubbleWidth,
                topStartPadding = topStartPadding,
                topPadding = topPadding,
                onDismiss = { tipChrome.onDismissTip(placement.tip) }
            )
            MapTipPlacement.UnderAreaSearch -> AreaSearchMapTipOverlay(
                hasNotice = pill?.notice != null,
                leadingClearance = leadingClearance,
                containerWidth = maxWidth,
                minBubbleWidth = minBubbleWidth,
                topStartPadding = topStartPadding,
                topPadding = topPadding,
                onDismiss = { tipChrome.onDismissTip(FirstRunTip.SEARCH_THIS_AREA) }
            )
        }
    }
}

/**
 * How far a tip at the top of the map must drop to clear the notices there: their measured height
 * and a gap, or a typical height in the frame after a walk notice appears and before it is first
 * measured, so the tip never lands on top of it even briefly.
 */
internal fun leadingChromeClearance(hasWalkNotice: Boolean, measuredHeight: Dp): Dp = when {
    measuredHeight > 0.dp -> measuredHeight + MapTipChromeVerticalGap
    hasWalkNotice -> MapTipLeadingChromeFallbackHeight + MapTipChromeVerticalGap
    else -> 0.dp
}

/**
 * The tip explaining a home chip, directly beneath the chip row at the top leading edge. It names
 * and shows the icon of the chip it is about, and drops below the notices there rather than
 * covering them. Kept clear of the secondary toolbar at the trailing edge.
 */
@Composable
private fun BoxScope.HomeChipMapTipOverlay(
    tip: FirstRunTip,
    leadingClearance: Dp,
    containerWidth: Dp,
    minBubbleWidth: Dp,
    topStartPadding: Dp,
    topPadding: Dp,
    onDismiss: () -> Unit
) {
    if (containerWidth - topStartPadding - MapTrailingControlsClearance < minBubbleWidth) return
    Box(
        contentAlignment = Alignment.TopStart,
        modifier = Modifier
            .align(Alignment.TopStart)
            .fillMaxWidth()
            .padding(
                start = topStartPadding,
                top = topPadding + leadingClearance,
                end = MapTrailingControlsClearance
            )
    ) {
        FirstRunTipCard(
            tip = tip,
            style = FirstRunTipStyle.MAP_OVERLAY,
            cardTestTag = OpenHikesTestTags.MAP_TIP,
            onDismiss = onDismiss,
            modifier = Modifier.widthIn(max = MapTipMaxWidth)
        )
    }
}

@Composable
private fun BoxScope.AreaSearchMapTipOverlay(
    hasNotice: Boolean,
    leadingClearance: Dp,
    containerWidth: Dp,
    minBubbleWidth: Dp,
    topStartPadding: Dp,
    topPadding: Dp,
    onDismiss: () -> Unit
) {
    if (containerWidth - topStartPadding - MapTrailingControlsClearance < minBubbleWidth) return
    val minimum = SearchThisAreaPillClearance + if (hasNotice) MapTipNoticeClearance else 0.dp
    val extraTop = maxOf(minimum, leadingClearance)
    Box(
        contentAlignment = Alignment.TopCenter,
        modifier = Modifier
            .align(Alignment.TopCenter)
            .fillMaxWidth()
            .padding(
                start = topStartPadding,
                top = topPadding + extraTop,
                end = MapTrailingControlsClearance
            )
    ) {
        FirstRunTipCard(
            tip = FirstRunTip.SEARCH_THIS_AREA,
            style = FirstRunTipStyle.MAP_OVERLAY,
            pointerEdge = TipPointerEdge.TOP,
            cardTestTag = OpenHikesTestTags.MAP_TIP,
            onDismiss = onDismiss,
            modifier = Modifier.widthIn(max = MapTipMaxWidth)
        )
    }
}

/** In a short panel the search tip scrolls with the notices above it. */
@Composable
internal fun PanelSearchTipSlot(slot: MapTipSlotState) {
    if (rememberMapTipPlacement(slot) != MapTipPlacement.UnderAreaSearch) return
    val minimum = MapTipPlacement.minReadableBubbleWidthDp(LocalDensity.current.fontScale).dp
    BoxWithConstraints(contentAlignment = Alignment.TopCenter, modifier = Modifier.fillMaxWidth()) {
        if (maxWidth < minimum) return@BoxWithConstraints
        FirstRunTipCard(
            tip = FirstRunTip.SEARCH_THIS_AREA,
            style = FirstRunTipStyle.MAP_OVERLAY,
            pointerEdge = TipPointerEdge.TOP,
            cardTestTag = OpenHikesTestTags.MAP_TIP,
            onDismiss = { slot.tipChrome.onDismissTip(FirstRunTip.SEARCH_THIS_AREA) },
            modifier = Modifier.widthIn(max = MapTipMaxWidth)
        )
    }
}
