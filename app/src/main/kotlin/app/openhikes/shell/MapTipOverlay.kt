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
import androidx.compose.ui.layout.positionInRoot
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
import app.openhikes.core.ui.components.FirstRunTipEndPointerDefaultCenterOffset
import app.openhikes.core.ui.components.FirstRunTipEndPointerHalfBase
import app.openhikes.core.ui.components.FirstRunTipEndPointerMinTopPadding
import app.openhikes.core.ui.components.FirstRunTipStyle
import app.openhikes.core.ui.components.TipPointerEdge
import app.openhikes.core.ui.testing.OpenHikesTestTags
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

private val MapTipMaxWidth = 360.dp
private val MapTipToolbarEndClearance = 82.dp
private val MapTipRecordCenterFallback = 32.dp
private val MapTipMakeTrailCenterFallback = 80.dp
private val MapTipSearchPillClearance = 56.dp
private val MapTipWeatherClearance = 56.dp
private val MapTipNoticeClearance = 60.dp
private val MapTipChromeHorizontalGap = 8.dp
private val MapTipChromeVerticalGap = 4.dp
private val MapTipWeatherFallbackWidth = 96.dp
private val MapTipWeatherFallbackHeight = 48.dp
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
 * Measured positions of floating map chrome used to anchor map tips to their real target buttons
 * and keep them clear of leading badges without hoisting recompositions into the map shell.
 */
@Immutable
internal data class MapTipAnchorMetrics(
    val recordButtonCenterY: Dp? = null,
    val makeTrailButtonCenterY: Dp? = null,
    val leadingChromeWidth: Dp = 0.dp,
    val leadingChromeHeight: Dp = 0.dp
)

@Immutable
private data class ToolbarTipGeometry(val startPadding: Dp, val topPadding: Dp, val pointerTopPadding: Dp)

/**
 * Collects layout coordinates from floating map chrome into an isolated [metricsState] read only
 * inside [MapTipOverlaySlot].
 */
@Stable
internal class MapTipAnchorCollector(private val density: Density) {
    private var containerTopInRootPx: Float? = null
    private var recordCenterInRootPx: Float? = null
    private var makeTrailCenterInRootPx: Float? = null
    private var leadingChromeWidthPx: Int = 0
    private var leadingChromeHeightPx: Int = 0

    private val mutableMetrics = mutableStateOf(MapTipAnchorMetrics())
    val metricsState: State<MapTipAnchorMetrics> = mutableMetrics

    fun onContainerPositioned(coordinates: LayoutCoordinates) {
        containerTopInRootPx = coordinates.positionInRoot().y
        publish()
    }

    fun onRecordPositioned(coordinates: LayoutCoordinates) {
        recordCenterInRootPx = coordinates.positionInRoot().y + coordinates.size.height / 2f
        publish()
    }

    fun onMakeTrailPositioned(coordinates: LayoutCoordinates) {
        makeTrailCenterInRootPx = coordinates.positionInRoot().y + coordinates.size.height / 2f
        publish()
    }

    fun onLeadingChromePositioned(coordinates: LayoutCoordinates) {
        leadingChromeWidthPx = coordinates.size.width
        leadingChromeHeightPx = coordinates.size.height
        publish()
    }

    private fun publish() {
        val topPx = containerTopInRootPx
        val recordPx = recordCenterInRootPx
        val makeTrailPx = makeTrailCenterInRootPx
        val next = with(density) {
            MapTipAnchorMetrics(
                recordButtonCenterY = if (topPx != null && recordPx != null) {
                    (recordPx - topPx).roundToInt().toDp()
                } else {
                    null
                },
                makeTrailButtonCenterY = if (topPx != null && makeTrailPx != null) {
                    (makeTrailPx - topPx).roundToInt().toDp()
                } else {
                    null
                },
                leadingChromeWidth = leadingChromeWidthPx.toDp(),
                leadingChromeHeight = leadingChromeHeightPx.toDp()
            )
        }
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
 * Isolated leaf overlay rendering the active main-screen map tip ([FirstRunTip.RECORD_HIKE],
 * [FirstRunTip.MAKE_TRAIL], or [FirstRunTip.SEARCH_THIS_AREA]) beside its control without forcing
 * root shell recompositions.
 */
@Composable
internal fun BoxScope.MapTipOverlaySlot(
    tipChrome: MapTipChromeState,
    anchorsState: State<MapTipAnchorMetrics>,
    shellLayout: ShellLayout,
    sheetDetent: SheetDetent,
    isOnRoot: Boolean,
    isRecordingActive: Boolean,
    placesChrome: MapPlacesChromeState,
    communityChrome: MapCommunityChromeState,
    walkChrome: MapWalkChromeState,
    weatherChrome: MapWeatherChromeState,
    topStartPadding: Dp,
    topPadding: Dp
) {
    val tipsState by tipChrome.tipsStateFlow.collectAsStateWithLifecycle()
    val pill = communityChrome.searchPill
    val areaSearchIsIdle = pill != null && pill.isVisible && pill.isEnabled && !pill.isSearching
    val hasVisibleTopSearchPill = placesChrome.searchAreaPill?.isVisible == true || pill?.isVisible == true
    val placement = MapTipPlacement.resolve(
        dueMainTip = tipsState.currentMainTip,
        creationTipsAreWanted = tipsState.audience.wantsTips,
        isOnRoot = isOnRoot,
        isRecordButtonOffered = isOnRoot && !isRecordingActive,
        areaSearchIsIdle = areaSearchIsIdle,
        isSheetCoveringMap = shellLayout == ShellLayout.BOTTOM_SHEET && sheetDetent == SheetDetent.EXPANDED,
        hasVisibleTopSearchPill = hasVisibleTopSearchPill
    ) ?: return

    val weatherBadge by weatherChrome.badgeStateFlow.collectAsStateWithLifecycle()
    val hasVisibleWeatherBadge = weatherBadge !is WeatherBadgeState.Idle
    val hasLeadingChrome = hasVisibleWeatherBadge ||
        walkChrome.session.startNotice != null ||
        walkChrome.session.isWalkActive
    val minBubbleWidth = MapTipPlacement.minReadableBubbleWidthDp(LocalDensity.current.fontScale).dp

    BoxWithConstraints(modifier = Modifier.matchParentSize()) {
        when (placement) {
            is MapTipPlacement.ForToolbar -> ToolbarMapTipOverlay(
                tip = placement.tip,
                isRecordingActive = isRecordingActive,
                hasLeadingChrome = hasLeadingChrome,
                anchors = anchorsState.value,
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

@Composable
private fun BoxScope.ToolbarMapTipOverlay(
    tip: FirstRunTip,
    isRecordingActive: Boolean,
    hasLeadingChrome: Boolean,
    anchors: MapTipAnchorMetrics,
    containerWidth: Dp,
    minBubbleWidth: Dp,
    topStartPadding: Dp,
    topPadding: Dp,
    onDismiss: () -> Unit
) {
    val geometry = resolveToolbarTipGeometry(
        tip = tip,
        isRecordingActive = isRecordingActive,
        hasLeadingChrome = hasLeadingChrome,
        anchors = anchors,
        containerWidth = containerWidth,
        minBubbleWidth = minBubbleWidth,
        topStartPadding = topStartPadding,
        topPadding = topPadding
    ) ?: return

    Box(
        contentAlignment = Alignment.TopEnd,
        modifier = Modifier
            .align(Alignment.TopEnd)
            .fillMaxWidth()
            .padding(
                start = geometry.startPadding,
                top = geometry.topPadding,
                end = MapTipToolbarEndClearance
            )
    ) {
        FirstRunTipCard(
            tip = tip,
            style = FirstRunTipStyle.MAP_OVERLAY,
            pointerEdge = TipPointerEdge.END,
            endPointerTopPadding = geometry.pointerTopPadding,
            cardTestTag = OpenHikesTestTags.MAP_TIP,
            onDismiss = onDismiss,
            modifier = Modifier.widthIn(max = MapTipMaxWidth)
        )
    }
}

@Suppress("LongParameterList")
private fun resolveToolbarTipGeometry(
    tip: FirstRunTip,
    isRecordingActive: Boolean,
    hasLeadingChrome: Boolean,
    anchors: MapTipAnchorMetrics,
    containerWidth: Dp,
    minBubbleWidth: Dp,
    topStartPadding: Dp,
    topPadding: Dp
): ToolbarTipGeometry? {
    val targetCenterY = resolveToolbarTargetCenterY(tip, isRecordingActive, anchors, topPadding)
    val defaultCardTop = (targetCenterY - FirstRunTipEndPointerDefaultCenterOffset).coerceAtLeast(topPadding)
    val maxCardTopForPointer = (targetCenterY - FirstRunTipEndPointerHalfBase - FirstRunTipEndPointerMinTopPadding)
        .coerceAtLeast(defaultCardTop)

    val (leadingWidth, leadingHeight) = resolveLeadingChromeExtent(hasLeadingChrome, anchors)
    val hasLeadingExtent = leadingWidth > 0.dp && leadingHeight > 0.dp
    val leadingClearTop = topPadding + leadingHeight + MapTipChromeVerticalGap
    val cardTop = if (hasLeadingExtent && leadingClearTop in defaultCardTop..maxCardTopForPointer) {
        leadingClearTop
    } else {
        defaultCardTop
    }
    val pointerTopPadding = (targetCenterY - cardTop - FirstRunTipEndPointerHalfBase)
        .coerceAtLeast(FirstRunTipEndPointerMinTopPadding)
    val effectiveStart = if (hasLeadingExtent && cardTop < leadingClearTop) {
        maxOf(topStartPadding, topStartPadding + leadingWidth + MapTipChromeHorizontalGap)
    } else {
        topStartPadding
    }
    if (containerWidth - effectiveStart - MapTipToolbarEndClearance < minBubbleWidth) return null
    return ToolbarTipGeometry(
        startPadding = effectiveStart,
        topPadding = cardTop,
        pointerTopPadding = pointerTopPadding
    )
}

private fun resolveToolbarTargetCenterY(
    tip: FirstRunTip,
    isRecordingActive: Boolean,
    anchors: MapTipAnchorMetrics,
    topPadding: Dp
): Dp = when (tip) {
    FirstRunTip.RECORD_HIKE -> anchors.recordButtonCenterY ?: (topPadding + MapTipRecordCenterFallback)
    FirstRunTip.MAKE_TRAIL -> anchors.makeTrailButtonCenterY ?: (
        topPadding + if (isRecordingActive) MapTipRecordCenterFallback else MapTipMakeTrailCenterFallback
        )
    else -> topPadding + MapTipRecordCenterFallback
}

private fun resolveLeadingChromeExtent(hasLeadingChrome: Boolean, anchors: MapTipAnchorMetrics): Pair<Dp, Dp> {
    if (!hasLeadingChrome) return 0.dp to 0.dp
    val width = if (anchors.leadingChromeWidth > 0.dp) anchors.leadingChromeWidth else MapTipWeatherFallbackWidth
    val height = if (anchors.leadingChromeHeight > 0.dp) anchors.leadingChromeHeight else MapTipWeatherFallbackHeight
    return width to height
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
