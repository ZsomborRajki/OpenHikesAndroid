package app.openhikes.shell

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openhikes.core.model.FirstRunTip
import app.openhikes.core.model.FirstRunTipsState
import app.openhikes.core.model.MapTipPlacement
import app.openhikes.core.model.WeatherBadgeState
import app.openhikes.core.ui.components.FirstRunTipCard
import app.openhikes.core.ui.components.FirstRunTipStyle
import app.openhikes.core.ui.components.TipPointerEdge
import app.openhikes.core.ui.testing.OpenHikesTestTags
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

private val MapTipMaxWidth = 360.dp
private val MapTipToolbarEndClearance = 82.dp
private val MapTipSecondToolbarButtonOffset = 48.dp
private val MapTipSearchPillClearance = 56.dp
private val MapTipWeatherClearance = 56.dp
private val MapTipNoticeClearance = 60.dp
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
 * Isolated leaf overlay rendering the active main-screen map tip ([FirstRunTip.RECORD_HIKE],
 * [FirstRunTip.MAKE_TRAIL], or [FirstRunTip.SEARCH_THIS_AREA]) beside its control without forcing
 * root shell recompositions.
 */
@Composable
internal fun BoxScope.MapTipOverlaySlot(
    tipChrome: MapTipChromeState,
    shellLayout: ShellLayout,
    sheetDetent: SheetDetent,
    isOnRoot: Boolean,
    isRecordingActive: Boolean,
    communityChrome: MapCommunityChromeState,
    walkChrome: MapWalkChromeState,
    weatherChrome: MapWeatherChromeState,
    topStartPadding: Dp,
    topPadding: Dp
) {
    val tipsState by tipChrome.tipsStateFlow.collectAsStateWithLifecycle()
    val pill = communityChrome.searchPill
    val areaSearchIsIdle = pill != null && pill.isVisible && !pill.isSearching
    val placement = MapTipPlacement.resolve(
        dueMainTip = tipsState.currentMainTip,
        creationTipsAreWanted = tipsState.audience.wantsTips,
        isOnRoot = isOnRoot,
        isRecordButtonOffered = isOnRoot && !isRecordingActive,
        areaSearchIsIdle = areaSearchIsIdle,
        isSheetCoveringMap = shellLayout == ShellLayout.BOTTOM_SHEET && sheetDetent == SheetDetent.EXPANDED
    ) ?: return

    val weatherBadge by weatherChrome.badgeStateFlow.collectAsStateWithLifecycle()
    val hasVisibleWeatherBadge = weatherBadge !is WeatherBadgeState.Idle
    val hasWalkTopChrome = walkChrome.session.startNotice != null

    when (placement) {
        is MapTipPlacement.ForToolbar -> ToolbarMapTipOverlay(
            tip = placement.tip,
            isRecordingActive = isRecordingActive,
            hasTopAccessory = hasVisibleWeatherBadge || hasWalkTopChrome,
            topStartPadding = topStartPadding,
            topPadding = topPadding,
            onDismiss = { tipChrome.onDismissTip(placement.tip) }
        )
        MapTipPlacement.UnderAreaSearch -> AreaSearchMapTipOverlay(
            hasNotice = pill?.notice != null,
            hasVisibleWeatherBadge = hasVisibleWeatherBadge,
            topStartPadding = topStartPadding,
            topPadding = topPadding,
            onDismiss = { tipChrome.onDismissTip(FirstRunTip.SEARCH_THIS_AREA) }
        )
    }
}

@Composable
private fun BoxScope.ToolbarMapTipOverlay(
    tip: FirstRunTip,
    isRecordingActive: Boolean,
    hasTopAccessory: Boolean,
    topStartPadding: Dp,
    topPadding: Dp,
    onDismiss: () -> Unit
) {
    val baseToolbarTop = if (tip == FirstRunTip.MAKE_TRAIL && !isRecordingActive) {
        topPadding + MapTipSecondToolbarButtonOffset
    } else {
        topPadding
    }
    val toolbarTop = if (hasTopAccessory) {
        maxOf(baseToolbarTop, topPadding + MapTipWeatherClearance)
    } else {
        baseToolbarTop
    }
    Box(
        contentAlignment = Alignment.TopEnd,
        modifier = Modifier
            .align(Alignment.TopEnd)
            .fillMaxWidth()
            .padding(
                start = topStartPadding,
                top = toolbarTop,
                end = MapTipToolbarEndClearance
            )
    ) {
        FirstRunTipCard(
            tip = tip,
            style = FirstRunTipStyle.MAP_OVERLAY,
            pointerEdge = TipPointerEdge.END,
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
    topStartPadding: Dp,
    topPadding: Dp,
    onDismiss: () -> Unit
) {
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
