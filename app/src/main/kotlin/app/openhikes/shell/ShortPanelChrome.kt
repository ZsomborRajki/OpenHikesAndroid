package app.openhikes.shell

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openhikes.core.map.mapMarkerObstruction
import app.openhikes.core.model.MapActivityCapsulePolicy

private val PanelGap = 8.dp
private val MinLeadingWidth = 112.dp

/**
 * In short panels the leading chrome shares one bounded lane. Notices can grow with text size
 * without pushing the activity or credits off the map. Start at the bottom, where the actions
 * are. Only the overflowing lane scrolls, leaving the other controls in place.
 */
@Composable
internal fun ShortPanelChrome(
    actionCount: Int,
    leadingWidthPx: Int,
    notices: @Composable () -> Unit,
    activity: @Composable () -> Unit,
    credits: @Composable () -> Unit,
    toolbar: @Composable () -> Unit,
    actions: @Composable () -> Unit,
    modifier: Modifier = Modifier
) {
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val verticalGap = ((maxHeight - MapActionSize * 4) / 2).coerceIn(0.dp, PanelGap)
        val height = maxHeight - verticalGap * 2
        // Below two full targets and their gap, share one lane. Leave its leading
        // margin to the map, giving it up only to keep the capsule buttons full size.
        val density = LocalDensity.current
        val remainingPx = constraints.maxWidth - leadingWidthPx
        if (remainingPx < with(density) { MapActionSize.roundToPx() + PanelGap.roundToPx() }) {
            val margin = with(density) { remainingPx.toDp().coerceIn(0.dp, PanelGap) }
            LeadingPanelColumn(
                height = height,
                credits = credits,
                modifier = Modifier.padding(start = margin, top = verticalGap, bottom = verticalGap)
            ) {
                PanelGroup(notices, toolbar)
                PanelGroup(activity, actions, Modifier.padding(top = PanelGap))
            }
            return@BoxWithConstraints
        }
        val split = maxWidth >= MinLeadingWidth + (MapActionSize + PanelGap) * 2
        val controlsWidth = (MapActionSize + PanelGap) * if (split) 2 else 1
        val sideGap = ((maxWidth - MinLeadingWidth - controlsWidth) / 2).coerceIn(0.dp, PanelGap)
        val gap = ((height - MapActionSize * actionCount) / maxOf(1, actionCount - 1)).coerceIn(0.dp, 16.dp)
        Row(
            horizontalArrangement = Arrangement.spacedBy(PanelGap),
            modifier = Modifier.fillMaxSize().padding(horizontal = sideGap, vertical = verticalGap)
        ) {
            LeadingPanelColumn(height, credits, Modifier.weight(1f)) {
                Column(verticalArrangement = Arrangement.spacedBy(PanelGap)) { notices() }
                activity()
            }
            if (split) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(gap),
                    modifier = Modifier
                        .align(Alignment.Bottom)
                        .verticalScroll(rememberScrollState(), reverseScrolling = true)
                ) { actions() }
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) { toolbar() }
            } else {
                PanelColumn(height) {
                    toolbar()
                    Column(
                        verticalArrangement = Arrangement.spacedBy(PanelGap),
                        modifier = Modifier.padding(top = PanelGap)
                    ) { actions() }
                }
            }
        }
    }
}

/**
 * Keep the credits pinned and a strip of map above them outside the scroll hit area. At
 * one button wide this can be the only place to tap or start a pan. Shrink the strip first,
 * scrolling the credits too only if even two full targets cannot fit.
 */
@Composable
private fun LeadingPanelColumn(
    height: Dp,
    credits: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    val pinCredits = height >= MapActionSize * 2
    Column(modifier = modifier) {
        BoxWithConstraints(modifier = Modifier.weight(1f)) {
            val strip = (maxHeight - MapActionSize).coerceIn(0.dp, MapActionSize)
            PanelColumn(maxHeight - strip, Modifier.padding(bottom = strip)) {
                content()
                if (!pinCredits) credits()
            }
        }
        if (pinCredits) credits()
    }
}

@Composable
private fun PanelGroup(first: @Composable () -> Unit, second: @Composable () -> Unit, modifier: Modifier = Modifier) {
    Column(
        verticalArrangement = Arrangement.spacedBy(PanelGap),
        horizontalAlignment = Alignment.End,
        modifier = modifier
    ) {
        first()
        second()
    }
}

@Composable
private fun PanelColumn(height: Dp, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    // Even a disabled scroll modifier can take a hit from the map under empty space.
    val heightPx = with(LocalDensity.current) { height.roundToPx() }
    var contentHeight by remember { mutableIntStateOf(Int.MAX_VALUE) }
    val scroll = rememberScrollState()
    val overflow = if (contentHeight > heightPx) {
        Modifier.verticalScroll(scroll, reverseScrolling = true)
    } else {
        Modifier.clipToBounds().wrapContentHeight(Alignment.Bottom, unbounded = true)
    }
    Column(
        verticalArrangement = Arrangement.SpaceBetween,
        modifier = modifier
            .then(overflow)
            .onSizeChanged { contentHeight = it.height }
            .heightIn(min = height)
    ) { content() }
}

@Composable
internal fun MapNotices(
    walkChrome: MapWalkChromeState,
    basemapChrome: MapBasemapChromeState,
    placesChrome: MapPlacesChromeState,
    communityChrome: MapCommunityChromeState,
    topStartPadding: Dp,
    endPadding: Dp
) {
    val placesPill = placesChrome.searchAreaPill()?.takeIf { it.isVisible }
    Column(verticalArrangement = Arrangement.spacedBy(WalkStackSpacing)) {
        if (placesPill != null) {
            SearchAreaPillOverlay(
                pill = placesPill,
                topStartPadding = topStartPadding,
                topPadding = 0.dp,
                endPadding = endPadding
            )
        } else {
            CommunitySearchPillOverlay(
                chrome = communityChrome,
                topStartPadding = topStartPadding,
                topPadding = 0.dp,
                endPadding = endPadding
            )
        }
        val noticePadding = Modifier.padding(start = topStartPadding, end = endPadding)
        walkChrome.session.startNotice?.let { notice ->
            Box(modifier = noticePadding) {
                WalkStartedPill(
                    notice = notice,
                    onOpenHike = walkChrome.onOpenWalkedHike,
                    onDismiss = walkChrome.onDismissStartNotice
                )
            }
        }
        MapBasemapNoticeSlot(chrome = basemapChrome, modifier = noticePadding)
    }
}

internal fun MapActivityChromeState.visibleCapsule(isRecordingActive: Boolean): MapActivityChromeState? = takeIf {
    MapActivityCapsulePolicy.resolveActivity(
        recordingActive = isRecordingActive,
        recordingOnTop = recordingOnTop,
        walkedHikeId = walkSession.walkedHikeId.takeIf { walkSession.isWalkActive },
        hikeOnTop = hikeOnTop
    ) != null
}

@Composable
private fun MapJunctionWarnings(activityChrome: MapActivityChromeState, isRecordingActive: Boolean) {
    val session = activityChrome.walkSession
    val walk = session.junctionWarningsWalk
    if (walk != null && !isRecordingActive) {
        val shown = activityChrome.shownJunctionWarnings.collectAsStateWithLifecycle()
        JunctionWarningsButton(
            isOn = shown.value ?: session.isJunctionWarningsEnabled,
            speechStatus = session.junctionSpeechStatus,
            onToggle = { activityChrome.onToggleJunctionWarnings(walk) },
            modifier = Modifier.mapMarkerObstruction()
        )
    }
}

@Composable
internal fun MapActionButtons(
    activityChrome: MapActivityChromeState,
    isRecordingActive: Boolean,
    isOnHome: Boolean,
    myLocationChrome: MapMyLocationChromeState,
    onOpenRecording: () -> Unit
) {
    MapJunctionWarnings(activityChrome, isRecordingActive)
    MyLocationButton(chrome = myLocationChrome, modifier = Modifier.mapMarkerObstruction())
    if (isOnHome && !isRecordingActive) {
        RecordFloatingButton(
            isWaitingFlow = activityChrome.isRecordWaitingFlow,
            onOpenRecording = onOpenRecording,
            modifier = Modifier.mapMarkerObstruction()
        )
    }
}
