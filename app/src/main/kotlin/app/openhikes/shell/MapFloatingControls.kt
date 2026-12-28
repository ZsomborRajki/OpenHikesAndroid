package app.openhikes.shell

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.IntState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openhikes.core.designsystem.theme.OpenHikesMapChromeTheme
import app.openhikes.core.map.MapCameraState
import app.openhikes.core.map.MapOverlayState
import app.openhikes.core.map.MapSearchAreaPillState
import app.openhikes.core.map.mapMarkerObstruction
import app.openhikes.core.model.MapActivityCapsulePolicy
import app.openhikes.core.model.MapScaleBarPolicy
import app.openhikes.core.model.MapScaleReading
import app.openhikes.core.model.MapStyleCatalog
import app.openhikes.core.ui.testing.OpenHikesTestTags
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

private val ControlsEdgePadding = 12.dp
private val ToolbarEdgePadding = 10.dp
private val TopControlsGap = 8.dp
private val BottomActionInset = 16.dp
private val BottomDockSheetGap = 16.dp
private val BottomStartStackSpacing = 8.dp
private val BottomEndStackSpacing = 16.dp
private val BottomDockMinTopClearance = 88.dp
private val WalkStackSpacing = 8.dp

/** Keep leading chrome at least 8dp away from the trailing buttons. */
internal val MapTrailingControlsClearance = BottomActionInset + MapActionSize + 8.dp
private val MapNotRotatedFlow: StateFlow<Boolean> = MutableStateFlow(false)
private val NorthUpBearingFlow: StateFlow<Double> = MutableStateFlow(0.0)
private val DefaultMapScaleFlow: StateFlow<MapScaleReading> = MutableStateFlow(
    MapScaleBarPolicy.reading(latitude = MapCameraState.DEFAULT_CENTER.latitude, zoom = MapCameraState.DEFAULT_ZOOM)
)

/**
 * Camera controls offered over the map. [isRotatedFlow] is a coarse flag, not the live bearing, so
 * the compass can appear and disappear without recomposing chrome on every rotation tick.
 * [bearingFlow] and [scaleFlow] do change with every camera frame; only the compass needle and the
 * scale bar leaf collect them.
 */
@Immutable
data class MapCameraChromeState(
    val isRotatedFlow: StateFlow<Boolean> = MapNotRotatedFlow,
    val bearingFlow: StateFlow<Double> = NorthUpBearingFlow,
    val scaleFlow: StateFlow<MapScaleReading> = DefaultMapScaleFlow,
    val onZoomIn: () -> Unit = {},
    val onZoomOut: () -> Unit = {},
    val onResetNorth: () -> Unit = {}
)

/**
 * Floating map chrome laid out the way hikers know it from Google Maps: status badges at the top
 * leading edge, a short secondary toolbar (map modes, compass, and zoom on wide windows) at the
 * top trailing edge, and floating actions at the bottom trailing edge just above the sheet.
 * The clickable data attribution pill and the active-activity capsule share the bottom
 * leading edge.
 *
 * [topChromeInset] leaves room for home search and chips or the hike detail chips. [isOnHome]
 * keeps the Record button to the home map: a screen opened over it has a main action of its own,
 * such as a hike's *Start Hike*, and a second way to begin beside it would be confusing. With
 * [showsCommunityChip] it also says whether the home chips are on screen, which decides where the
 * tips explaining them may go.
 *
 * [isChromeHidden] fades out everything but the map credits, the scale bar, and an activity under
 * way, for the hiker who tapped the map to see it bare. [isDimmed], beside Settings, does the same,
 * and what stays can then be read but not used, by touch, TalkBack, or keyboard.
 */
@Composable
fun MapFloatingControls(
    shellLayout: ShellLayout,
    sheetDetent: SheetDetent,
    sheetTopOffsetProvider: () -> Float,
    sidePanelEdge: Dp,
    overlayState: MapOverlayState,
    showAttributionDialog: Boolean,
    onOpenMapModes: () -> Unit,
    onOpenAttributionDialog: () -> Unit,
    onDismissAttributionDialog: () -> Unit,
    onOpenUrl: (String) -> Unit,
    modifier: Modifier = Modifier,
    isMapModesOpen: Boolean = false,
    isRecordingActive: Boolean = false,
    onOpenRecording: () -> Unit = {},
    isOnHome: Boolean = false,
    showsCommunityChip: Boolean = false,
    topChromeInset: Dp = 0.dp,
    cameraChrome: MapCameraChromeState = MapCameraChromeState(),
    walkChrome: MapWalkChromeState = MapWalkChromeState(),
    placesChrome: MapPlacesChromeState = MapPlacesChromeState(),
    communityChrome: MapCommunityChromeState = MapCommunityChromeState(),
    basemapChrome: MapBasemapChromeState = MapBasemapChromeState(),
    activityChrome: MapActivityChromeState = MapActivityChromeState(),
    tipChrome: MapTipChromeState = MapTipChromeState(),
    myLocationChrome: MapMyLocationChromeState = MapMyLocationChromeState(),
    isChromeHidden: Boolean = false,
    isDimmed: Boolean = false
) {
    val chromeDarkTheme = MapStyleCatalog.style(overlayState.mapStyleId)
        .chrome
        .resolveDarkTheme(isSystemInDarkTheme())

    OpenHikesMapChromeTheme(darkTheme = chromeDarkTheme) {
        MapChromeLayers(
            shellLayout = shellLayout,
            sheetDetent = sheetDetent,
            sheetTopOffsetProvider = sheetTopOffsetProvider,
            sidePanelEdge = sidePanelEdge,
            overlayState = overlayState,
            isMapModesOpen = isMapModesOpen,
            isRecordingActive = isRecordingActive,
            isOnHome = isOnHome,
            topChromeInset = topChromeInset,
            cameraChrome = cameraChrome,
            walkChrome = walkChrome,
            placesChrome = placesChrome,
            communityChrome = communityChrome,
            basemapChrome = basemapChrome,
            activityChrome = activityChrome,
            tipSlot = MapTipSlotState(
                tipChrome = tipChrome,
                shellLayout = shellLayout,
                sheetDetent = sheetDetent,
                isOnRoot = isOnHome,
                isCommunityChipOffered = showsCommunityChip,
                isRecordingActive = isRecordingActive,
                placesChrome = placesChrome,
                communityChrome = communityChrome
            ),
            myLocationChrome = myLocationChrome,
            isChromeHidden = isChromeHidden || isDimmed,
            isDimmed = isDimmed,
            onOpenRecording = onOpenRecording,
            onOpenMapModes = onOpenMapModes,
            onOpenAttributionDialog = onOpenAttributionDialog,
            modifier = modifier
        )
    }

    if (showAttributionDialog) {
        MapAttributionDialog(
            attribution = overlayState.attribution,
            onDismiss = onDismissAttributionDialog,
            onOpenUrl = onOpenUrl
        )
    }
}

@Composable
private fun MapChromeLayers(
    shellLayout: ShellLayout,
    sheetDetent: SheetDetent,
    sheetTopOffsetProvider: () -> Float,
    sidePanelEdge: Dp,
    overlayState: MapOverlayState,
    isMapModesOpen: Boolean,
    isRecordingActive: Boolean,
    isOnHome: Boolean,
    topChromeInset: Dp,
    cameraChrome: MapCameraChromeState,
    walkChrome: MapWalkChromeState,
    placesChrome: MapPlacesChromeState,
    communityChrome: MapCommunityChromeState,
    basemapChrome: MapBasemapChromeState,
    activityChrome: MapActivityChromeState,
    tipSlot: MapTipSlotState,
    myLocationChrome: MapMyLocationChromeState,
    isChromeHidden: Boolean,
    isDimmed: Boolean,
    onOpenRecording: () -> Unit,
    onOpenMapModes: () -> Unit,
    onOpenAttributionDialog: () -> Unit,
    modifier: Modifier = Modifier
) {
    val safePadding = WindowInsets.safeDrawing.asPaddingValues()
    val layoutDirection = LocalLayoutDirection.current
    val topStartPadding = leadingChromePadding(shellLayout, sidePanelEdge, safePadding, layoutDirection)
    val topGap = if (topChromeInset > 0.dp) TopControlsGap else ControlsEdgePadding
    val topPadding = safePadding.calculateTopPadding() + topChromeInset + topGap
    val trailingEdgePadding = safePadding.calculateEndPadding(layoutDirection) + ToolbarEdgePadding
    val tipAnchors = rememberMapTipAnchorCollector()
    val toolbarBottomPx = remember { mutableFloatStateOf(Float.NaN) }

    Box(modifier = modifier.fillMaxSize()) {
        MapTopChromeLayer(
            isVisible = !isChromeHidden,
            walkChrome = walkChrome,
            basemapChrome = basemapChrome,
            placesChrome = placesChrome,
            communityChrome = communityChrome,
            topStartPadding = topStartPadding,
            topPadding = topPadding,
            onLeadingChromePositioned = tipAnchors::onLeadingChromePositioned,
            toolbar = {
                MapToolbarAndTips(
                    isMapModesOpen = isMapModesOpen,
                    showZoomButtons = shellLayout == ShellLayout.SIDE_PANEL,
                    cameraChrome = cameraChrome,
                    onOpenMapModes = onOpenMapModes,
                    insets = MapTopChromeInsets(start = topStartPadding, top = topPadding, end = trailingEdgePadding),
                    onToolbarBottomChanged = { toolbarBottomPx.floatValue = it },
                    tipSlot = tipSlot,
                    tipAnchors = tipAnchors,
                    walkChrome = walkChrome
                )
            }
        )
        MapBottomChrome(
            dock = MapBottomDock(
                shellLayout = shellLayout,
                sheetDetent = sheetDetent,
                sheetTopOffsetProvider = sheetTopOffsetProvider,
                toolbarBottomProvider = toolbarBottomPx::floatValue,
                startPadding = topStartPadding,
                safePadding = safePadding
            ),
            overlayState = overlayState,
            isRecordingActive = isRecordingActive,
            isOnHome = isOnHome,
            activityChrome = activityChrome,
            myLocationChrome = myLocationChrome,
            scaleFlow = cameraChrome.scaleFlow,
            tipSlot = tipSlot,
            isChromeHidden = isChromeHidden,
            isDimmed = isDimmed,
            onOpenRecording = onOpenRecording,
            onOpenAttributionDialog = onOpenAttributionDialog
        )
    }
}

/**
 * The floating map chrome that steps aside for the bare map: the status badges at the top leading
 * edge, and [toolbar] with whatever else [toolbar] places (the toolbar and the tips), faded out
 * together while the hiker looks at the bare map.
 */
@Composable
private fun BoxScope.MapTopChromeLayer(
    isVisible: Boolean,
    walkChrome: MapWalkChromeState,
    basemapChrome: MapBasemapChromeState,
    placesChrome: MapPlacesChromeState,
    communityChrome: MapCommunityChromeState,
    topStartPadding: Dp,
    topPadding: Dp,
    onLeadingChromePositioned: (LayoutCoordinates) -> Unit,
    toolbar: @Composable BoxScope.() -> Unit
) {
    AnimatedVisibility(
        visible = isVisible,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = Modifier.matchParentSize()
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            MapTopLeadingOverlays(
                walkChrome = walkChrome,
                basemapChrome = basemapChrome,
                placesChrome = placesChrome,
                communityChrome = communityChrome,
                topStartPadding = topStartPadding,
                topPadding = topPadding,
                onLeadingChromePositioned = onLeadingChromePositioned
            )
            toolbar()
        }
    }
}

/**
 * The secondary toolbar at the top trailing edge, reporting its bottom edge for the buttons below
 * it, and the first-run tips anchored to the chrome around it.
 */
@Composable
private fun BoxScope.MapToolbarAndTips(
    isMapModesOpen: Boolean,
    showZoomButtons: Boolean,
    cameraChrome: MapCameraChromeState,
    onOpenMapModes: () -> Unit,
    insets: MapTopChromeInsets,
    onToolbarBottomChanged: (Float) -> Unit,
    tipSlot: MapTipSlotState,
    tipAnchors: MapTipAnchorCollector,
    walkChrome: MapWalkChromeState
) {
    MapSecondaryToolbar(
        isMapModesOpen = isMapModesOpen,
        showZoomButtons = showZoomButtons,
        cameraChrome = cameraChrome,
        onOpenMapModes = onOpenMapModes,
        modifier = Modifier
            .align(Alignment.TopEnd)
            .padding(top = insets.top, end = insets.end)
            .onGloballyPositioned { onToolbarBottomChanged(it.boundsInParent().bottom) }
            .mapMarkerObstruction()
    )
    MapTipOverlaySlot(
        slot = tipSlot,
        anchorsState = tipAnchors.metricsState,
        walkChrome = walkChrome,
        topStartPadding = insets.start,
        topPadding = insets.top
    )
}

/** Where the top map chrome starts: the leading inset, the top inset, and the trailing inset. */
@Immutable
private data class MapTopChromeInsets(val start: Dp, val top: Dp, val end: Dp)

/** Leading inset of map chrome: beside the side panel when it is docked, else the safe area. */
private fun leadingChromePadding(
    shellLayout: ShellLayout,
    sidePanelEdge: Dp,
    safePadding: PaddingValues,
    layoutDirection: LayoutDirection
): Dp = if (shellLayout == ShellLayout.SIDE_PANEL) {
    sidePanelEdge + ControlsEdgePadding
} else {
    safePadding.calculateStartPadding(layoutDirection) + ControlsEdgePadding
}

@Composable
private fun BoxScope.MapTopLeadingOverlays(
    walkChrome: MapWalkChromeState,
    basemapChrome: MapBasemapChromeState,
    placesChrome: MapPlacesChromeState,
    communityChrome: MapCommunityChromeState,
    topStartPadding: Dp,
    topPadding: Dp,
    onLeadingChromePositioned: (LayoutCoordinates) -> Unit
) {
    val placesPill = placesChrome.searchAreaPill()?.takeIf { it.isVisible }
    // Measure the whole search notice, including wrapped lines, before placing the walk and map.
    Column(
        verticalArrangement = Arrangement.spacedBy(WalkStackSpacing),
        modifier = Modifier
            .align(Alignment.TopStart)
            .padding(top = topPadding)
            .onGloballyPositioned(onLeadingChromePositioned)
            .verticalScroll(rememberScrollState())
    ) {
        if (placesPill != null) {
            SearchAreaPillOverlay(pill = placesPill, topStartPadding = topStartPadding, topPadding = 0.dp)
        } else {
            CommunitySearchPillOverlay(chrome = communityChrome, topStartPadding = topStartPadding, topPadding = 0.dp)
        }
        val noticePadding = Modifier.padding(start = topStartPadding, end = MapTrailingControlsClearance)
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

/**
 * Where the bottom chrome rests: just above the bottom sheet's moving top edge on compact windows,
 * or along the window's bottom edge beside the side panel.
 *
 * [toolbarBottomProvider] reports the secondary toolbar's measured bottom edge, or `NaN` before
 * it is first placed. Like the sheet offset it is read during placement and by [wrappedActionCount]
 * so only a change in wrapping recomposes the bottom chrome.
 */
@Immutable
private data class MapBottomDock(
    val shellLayout: ShellLayout,
    val sheetDetent: SheetDetent,
    val sheetTopOffsetProvider: () -> Float,
    val toolbarBottomProvider: () -> Float,
    val startPadding: Dp,
    val safePadding: PaddingValues
) {
    val isHiddenBySheet: Boolean
        get() = shellLayout == ShellLayout.BOTTOM_SHEET && sheetDetent == SheetDetent.EXPANDED

    val isAboveSheet: Boolean
        get() = shellLayout == ShellLayout.BOTTOM_SHEET

    val bottomPadding: Dp
        get() = if (isAboveSheet) 0.dp else safePadding.calculateBottomPadding() + BottomActionInset
}

/**
 * Beside a panel, spill every button that cannot fit below the toolbar into a second column
 * alongside it. Even Record can need that column with both system bars and the compass showing.
 * Above a moving sheet only Warnings wraps, and only while a full row is still visible.
 */
@Composable
private fun wrappedActionCount(
    dock: MapBottomDock,
    hasWarnings: Boolean,
    showsRecord: Boolean,
    panelFloor: IntState
): Int {
    val density = LocalDensity.current
    if (dock.isAboveSheet && !hasWarnings) return 0
    val count by remember(dock, density, hasWarnings, showsRecord, panelFloor) {
        derivedStateOf {
            with(density) {
                val floor = if (dock.isAboveSheet) {
                    (dock.sheetTopOffsetProvider() - BottomDockSheetGap.toPx()).roundToInt()
                } else {
                    panelFloor.intValue
                }
                val available = floor - dock.toolbarBottomProvider() - TopControlsGap.toPx()
                val spacing = BottomEndStackSpacing.roundToPx()
                val capacity = ((available + spacing) / (MapActionSize.roundToPx() + spacing)).toInt()
                val actions = 1 + (if (hasWarnings) 1 else 0) + (if (showsRecord) 1 else 0)
                when {
                    available.isNaN() -> 0
                    !dock.isAboveSheet -> actions - capacity.coerceIn(0, actions)
                    capacity in 1 until actions -> 1
                    else -> 0
                }
            }
        }
    }
    return count
}

/**
 * Bottom row of map chrome. The leading stack holds the active-activity capsule, the attribution
 * pill, and the Record tip, with the scale bar floating just above the stack while zooming; the
 * trailing stack holds Junction Warnings during a walk, My Location and, on the home map, Record.
 *
 * Both stacks rest on the same baseline, so the Record tip at the bottom of the leading stack
 * lines up with the Record button without measuring either of them.
 */
@Composable
private fun BoxScope.MapBottomChrome(
    dock: MapBottomDock,
    overlayState: MapOverlayState,
    isRecordingActive: Boolean,
    isOnHome: Boolean,
    activityChrome: MapActivityChromeState,
    myLocationChrome: MapMyLocationChromeState,
    scaleFlow: StateFlow<MapScaleReading>,
    tipSlot: MapTipSlotState,
    isChromeHidden: Boolean,
    isDimmed: Boolean,
    onOpenRecording: () -> Unit,
    onOpenAttributionDialog: () -> Unit
) {
    if (dock.isHiddenBySheet) return
    val mayShowCapsule = MapActivityCapsulePolicy.resolveActivity(
        recordingActive = isRecordingActive,
        recordingOnTop = activityChrome.recordingOnTop,
        walkedHikeId = activityChrome.walkSession.walkedHikeId.takeIf { activityChrome.walkSession.isWalkActive },
        hikeOnTop = activityChrome.hikeOnTop
    ) != null
    val layoutDirection = LocalLayoutDirection.current
    val endPadding = dock.safePadding.calculateEndPadding(layoutDirection) + BottomActionInset

    val hasWarnings = !isRecordingActive && activityChrome.walkSession.junctionWarningsWalk != null
    val panelFloor = remember { mutableIntStateOf(0) }
    val wrappedCount = wrappedActionCount(dock, hasWarnings, isOnHome && !isRecordingActive, panelFloor)
    val extraClearance = if (wrappedCount > 0) MapActionSize + BottomEndStackSpacing else 0.dp
    MapBottomDockBox(
        dock = dock,
        startPadding = dock.startPadding,
        endPadding = endPadding,
        modifier = Modifier.matchParentSize()
    ) {
        Box(modifier = Modifier.padding(end = MapTrailingControlsClearance - BottomActionInset + extraClearance)) {
            MapBottomLeadingStack(
                overlayState = overlayState,
                activityChrome = activityChrome.takeIf { mayShowCapsule },
                tipSlot = tipSlot.takeIf { !isChromeHidden },
                isChromeHidden = isChromeHidden,
                isDimmed = isDimmed,
                onOpenAttributionDialog = onOpenAttributionDialog
            )
            MapScaleBarSlot(
                readingFlow = scaleFlow,
                distanceUnit = overlayState.distanceUnit,
                modifier = ScaleBarAboveStack
            )
        }
    }
    AnimatedVisibility(
        visible = !isChromeHidden,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = Modifier.matchParentSize()
    ) {
        MapTrailingActions(
            wrappedCount = wrappedCount,
            dock = dock,
            isOnHome = isOnHome,
            isRecordingActive = isRecordingActive,
            activityChrome = activityChrome,
            myLocationChrome = myLocationChrome,
            onOpenRecording = onOpenRecording,
            modifier = Modifier
                .fillMaxSize()
                .padding(end = endPadding, bottom = dock.bottomPadding)
                .onSizeChanged { panelFloor.intValue = it.height }
        )
    }
}

/** The bottom leading stack: the capsule of [activityChrome] and the tip of [tipSlot], where given, and the credits. */
@Composable
private fun MapBottomLeadingStack(
    overlayState: MapOverlayState,
    activityChrome: MapActivityChromeState?,
    tipSlot: MapTipSlotState?,
    isChromeHidden: Boolean,
    isDimmed: Boolean,
    onOpenAttributionDialog: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(BottomStartStackSpacing)) {
        if (activityChrome != null) {
            MapActivityCapsuleSlot(
                activityChrome = activityChrome,
                distanceUnit = overlayState.distanceUnit,
                isEnabled = !isDimmed
            )
        }
        if (overlayState.attribution.credits.isNotEmpty()) {
            val credits = remember { FocusRequester() }
            LaunchedEffect(isChromeHidden) {
                if (isChromeHidden) credits.requestFocus()
            }
            AttributionPill(
                compactText = overlayState.attribution.compactText,
                onClick = onOpenAttributionDialog,
                isEnabled = !isDimmed,
                modifier = Modifier.focusRequester(credits).mapMarkerObstruction()
            )
        }
        if (tipSlot != null) RecordTipSlot(slot = tipSlot)
    }
}

/**
 * Draws content directly above the spot it is laid out at, [gap] clear of it, while taking no
 * height there. The scale bar uses it to appear over the map just above the leading stack: it
 * comes and goes without moving the capsule or squeezing the attribution pill, whose credits
 * must stay readable in full.
 */
private fun Modifier.floatAbove(gap: Dp): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
    layout(placeable.width, 0) {
        placeable.placeRelative(x = 0, y = -placeable.height - gap.roundToPx())
    }
}

/** One object, so the scale bar's slot is left alone when the chrome around it changes. */
private val ScaleBarAboveStack = Modifier.floatAbove(gap = BottomStartStackSpacing)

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

/**
 * Stack [wrappedCount] actions beside the toolbar and the rest below it, both from the bottom
 * up. As the sheet rises, leave out any buttons below the toolbar that it covers.
 */
@Composable
private fun MapTrailingActions(
    wrappedCount: Int,
    dock: MapBottomDock,
    isOnHome: Boolean,
    isRecordingActive: Boolean,
    activityChrome: MapActivityChromeState,
    myLocationChrome: MapMyLocationChromeState,
    onOpenRecording: () -> Unit,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val sheetGapPx = with(density) { BottomDockSheetGap.toPx() }
    val toolbarGapPx = with(density) { TopControlsGap.toPx() }
    val spacingPx = with(density) { BottomEndStackSpacing.roundToPx() }
    Layout(
        content = {
            MapJunctionWarnings(activityChrome, isRecordingActive)
            MyLocationButton(chrome = myLocationChrome, modifier = Modifier.mapMarkerObstruction())
            if (isOnHome && !isRecordingActive) {
                RecordFloatingButton(
                    isWaitingFlow = activityChrome.isRecordWaitingFlow,
                    onOpenRecording = onOpenRecording,
                    modifier = Modifier.mapMarkerObstruction()
                )
            }
        },
        modifier = modifier
    ) { measurables, constraints ->
        val looseConstraints = constraints.copy(minWidth = 0, minHeight = 0)
        val buttons = measurables.map { it.measure(looseConstraints) }.asReversed()
        layout(constraints.maxWidth, constraints.maxHeight) {
            val floorPx = if (dock.isAboveSheet) {
                dock.sheetTopOffsetProvider() - sheetGapPx
            } else {
                constraints.maxHeight.toFloat()
            }
            val toolbarBottomPx = dock.toolbarBottomProvider()
            val ceilingPx = if (toolbarBottomPx.isNaN()) 0f else toolbarBottomPx + toolbarGapPx
            var bottomPx = floorPx.roundToInt()
            val stackSize = buttons.size - wrappedCount
            var wrappedBottomPx = bottomPx
            for (index in stackSize until buttons.size) {
                val button = buttons[index]
                wrappedBottomPx -= button.height
                button.placeRelative(
                    x = constraints.maxWidth - buttons.first().width - spacingPx - button.width,
                    y = wrappedBottomPx
                )
                wrappedBottomPx -= spacingPx
            }
            for (index in 0 until stackSize) {
                val button = buttons[index]
                bottomPx -= button.height
                if (bottomPx < ceilingPx) break
                button.placeRelative(x = constraints.maxWidth - button.width, y = bottomPx)
                bottomPx -= spacingPx
            }
        }
    }
}

/**
 * Hosts the bottom leading stack: just above the sheet on compact windows, or along the window's
 * bottom edge beside the side panel.
 */
@Composable
private fun MapBottomDockBox(
    dock: MapBottomDock,
    startPadding: Dp,
    endPadding: Dp,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    if (dock.isAboveSheet) {
        Box(
            contentAlignment = Alignment.TopStart,
            modifier = modifier
                .padding(start = startPadding, end = endPadding)
                .dockAboveSheet(sheetTopOffsetProvider = dock.sheetTopOffsetProvider)
        ) { content() }
    } else {
        Box(
            contentAlignment = Alignment.BottomStart,
            modifier = modifier.padding(
                start = startPadding,
                end = endPadding,
                bottom = dock.bottomPadding
            )
        ) { content() }
    }
}

/**
 * Places content just above the bottom sheet's top edge, reading the sheet offset only during
 * placement so dragging the sheet never recomposes map chrome.
 */
@Composable
private fun Modifier.dockAboveSheet(sheetTopOffsetProvider: () -> Float): Modifier {
    val density = LocalDensity.current
    val gapPx = with(density) { BottomDockSheetGap.toPx() }
    val minTopPx = with(density) { BottomDockMinTopClearance.toPx() }
    return layout { measurable, constraints ->
        val placeable = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
        layout(constraints.maxWidth, constraints.maxHeight) {
            val y = (sheetTopOffsetProvider() - gapPx - placeable.height).coerceAtLeast(minTopPx).roundToInt()
            placeable.placeRelative(0, y)
        }
    }
}

/** The *Search This Area* pill a places search (Places Around Trail, Places Nearby) puts over the map. */
@Composable
internal fun SearchAreaPillOverlay(pill: MapSearchAreaPillState, topStartPadding: Dp, topPadding: Dp) {
    SearchThisAreaPill(
        isSearching = pill.isSearching,
        isEnabled = pill.isEnabled,
        testTag = OpenHikesTestTags.MAP_SEARCH_AREA_BUTTON,
        topStartPadding = topStartPadding,
        topPadding = topPadding,
        onSearch = pill.onSearchArea
    )
}
