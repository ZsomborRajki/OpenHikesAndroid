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
import app.openhikes.core.model.WeatherBadgeState
import app.openhikes.core.ui.components.FirstRunTipCard
import app.openhikes.core.ui.components.FirstRunTipEndPointerHalfBase
import app.openhikes.core.ui.components.FirstRunTipStyle
import app.openhikes.core.ui.components.TipPointerEdge
import app.openhikes.core.ui.testing.OpenHikesTestTags
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

private val MapTipMaxWidth = 360.dp
private val MapTipToolbarEndClearance = 82.dp

/** Distance from the bottom dock's baseline up to the center of the Record button. */
private val MapTipRecordButtonCenterAboveBaseline = 28.dp
private val MapTipSearchPillClearance = 56.dp
private val MapTipWeatherClearance = 56.dp
private val MapTipNoticeClearance = 60.dp
private val MapTipChromeVerticalGap = 4.dp

/** Clearance for the weather badge or a walk notice in the frame before it is first measured. */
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
 * Measured extent of the leading map badges (weather, walk notices), used to keep map tips clear
 * of them without hoisting recompositions into the map shell.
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
    val pill = slot.communityChrome.searchPill
    return MapTipPlacement.resolve(
        dueMainTip = tipsState.currentMainTip,
        creationTipsAreWanted = tipsState.audience.wantsTips,
        isOnRoot = slot.isOnRoot,
        isRecordButtonOffered = slot.isOnRoot && !slot.isRecordingActive,
        areaSearchIsIdle = pill != null && pill.isVisible && pill.isEnabled && !pill.isSearching,
        isSheetCoveringMap = slot.shellLayout == ShellLayout.BOTTOM_SHEET &&
            slot.sheetDetent == SheetDetent.EXPANDED,
        hasVisibleTopSearchPill = slot.placesChrome.searchAreaPill?.isVisible == true || pill?.isVisible == true,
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
            endPointerBottomPadding = MapTipRecordButtonCenterAboveBaseline - FirstRunTipEndPointerHalfBase,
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
    weatherChrome: MapWeatherChromeState,
    topStartPadding: Dp,
    topPadding: Dp
) {
    val placement = rememberMapTipPlacement(slot)
    if (placement == null || placement == MapTipPlacement.BesideRecordButton) return
    val tipChrome = slot.tipChrome
    val pill = slot.communityChrome.searchPill

    val weatherBadge by weatherChrome.badgeStateFlow.collectAsStateWithLifecycle()
    val hasVisibleWeatherBadge = weatherBadge !is WeatherBadgeState.Idle
    val hasLeadingChrome = hasVisibleWeatherBadge ||
        walkChrome.session.startNotice != null ||
        walkChrome.session.isWalkActive
    val minBubbleWidth = MapTipPlacement.minReadableBubbleWidthDp(LocalDensity.current.fontScale).dp

    BoxWithConstraints(modifier = Modifier.matchParentSize()) {
        when (placement) {
            MapTipPlacement.BesideRecordButton -> Unit
            is MapTipPlacement.UnderHomeChips -> HomeChipMapTipOverlay(
                tip = placement.tip,
                leadingChromeHeight = leadingChromeClearance(
                    hasLeadingChrome = hasLeadingChrome,
                    measuredHeight = anchorsState.value.leadingChromeHeight
                ),
                containerWidth = maxWidth,
                minBubbleWidth = minBubbleWidth,
                topStartPadding = topStartPadding,
                topPadding = topPadding,
                onDismiss = { tipChrome.onDismissTip(placement.tip) }
            )
            MapTipPlacement.UnderAreaSearch -> AreaSearchMapTipOverlay(
                hasNotice = pill?.notice != null,
                hasVisibleWeatherBadge = hasVisibleWeatherBadge,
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
 * How far a tip under the home chips must drop to clear the weather badge and walk notices: their
 * measured height, or a typical badge height in the frame after they appear and before they are
 * first measured, so the tip never lands on top of them even briefly.
 */
internal fun leadingChromeClearance(hasLeadingChrome: Boolean, measuredHeight: Dp): Dp = when {
    !hasLeadingChrome -> 0.dp
    measuredHeight > 0.dp -> measuredHeight
    else -> MapTipLeadingChromeFallbackHeight
}

/**
 * The tip explaining a home chip, directly beneath the chip row at the top leading edge. It names
 * and shows the icon of the chip it is about, and drops below the weather badge and walk notices
 * rather than covering them. Kept clear of the secondary toolbar at the trailing edge.
 */
@Composable
private fun BoxScope.HomeChipMapTipOverlay(
    tip: FirstRunTip,
    leadingChromeHeight: Dp,
    containerWidth: Dp,
    minBubbleWidth: Dp,
    topStartPadding: Dp,
    topPadding: Dp,
    onDismiss: () -> Unit
) {
    if (containerWidth - topStartPadding - MapTipToolbarEndClearance < minBubbleWidth) return
    val leadingClearance = if (leadingChromeHeight > 0.dp) leadingChromeHeight + MapTipChromeVerticalGap else 0.dp
    Box(
        contentAlignment = Alignment.TopStart,
        modifier = Modifier
            .align(Alignment.TopStart)
            .fillMaxWidth()
            .padding(
                start = topStartPadding,
                top = topPadding + leadingClearance,
                end = MapTipToolbarEndClearance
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
    hasVisibleWeatherBadge: Boolean,
    containerWidth: Dp,
    minBubbleWidth: Dp,
    topStartPadding: Dp,
    topPadding: Dp,
    onDismiss: () -> Unit
) {
    if (containerWidth - topStartPadding - MapTipToolbarEndClearance < minBubbleWidth) return
    val baseUnderPill = topPadding + MapTipSearchPillClearance
    val extraTop = when {
        hasNotice -> MapTipNoticeClearance
        hasVisibleWeatherBadge -> MapTipWeatherClearance
        else -> 0.dp
    }
    Box(
        contentAlignment = Alignment.TopCenter,
        modifier = Modifier
            .align(Alignment.TopCenter)
            .fillMaxWidth()
            .padding(
                start = topStartPadding,
                top = baseUnderPill + extraTop,
                end = MapTipToolbarEndClearance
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
