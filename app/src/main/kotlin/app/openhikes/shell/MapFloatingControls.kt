package app.openhikes.shell

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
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
internal val WalkStackSpacing = 8.dp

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
 * [bearingFlow] and [scaleFlow] do change with every camera frame. Only the compass needle
 * and scale bar state collect them.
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
            onOpenAttributionDialog = onOpenAttributionDialog
        ).Content(modifier)
    }

    if (showAttributionDialog) {
        MapAttributionDialog(
            attribution = overlayState.attribution,
            onDismiss = onDismissAttributionDialog,
            onOpenUrl = onOpenUrl
        )
    }
}

@Immutable
private data class MapChromeLayers(
    val shellLayout: ShellLayout,
    val sheetDetent: SheetDetent,
    val sheetTopOffsetProvider: () -> Float,
    val sidePanelEdge: Dp,
    val overlayState: MapOverlayState,
    val isMapModesOpen: Boolean,
    val isRecordingActive: Boolean,
    val isOnHome: Boolean,
    val topChromeInset: Dp,
    val cameraChrome: MapCameraChromeState,
    val walkChrome: MapWalkChromeState,
    val placesChrome: MapPlacesChromeState,
    val communityChrome: MapCommunityChromeState,
    val basemapChrome: MapBasemapChromeState,
    val activityChrome: MapActivityChromeState,
    val tipSlot: MapTipSlotState,
    val myLocationChrome: MapMyLocationChromeState,
    val isChromeHidden: Boolean,
    val isDimmed: Boolean,
    val onOpenRecording: () -> Unit,
    val onOpenMapModes: () -> Unit,
    val onOpenAttributionDialog: () -> Unit
) {
    @Composable
    fun Content(modifier: Modifier = Modifier) {
        val scale = rememberMapScaleBarState(cameraChrome.scaleFlow)
        if (shellLayout != ShellLayout.SIDE_PANEL || isChromeHidden) {
            Box(modifier = modifier.fillMaxSize()) { RegularChrome(scale) }
            return
        }
        val safePadding = WindowInsets.safeDrawing.asPaddingValues()
        val layoutDirection = LocalLayoutDirection.current
        val safeTop = safePadding.calculateTopPadding() + topChromeInset
        val safeBottom = safePadding.calculateBottomPadding()
        val hasWarnings = !isRecordingActive && activityChrome.walkSession.junctionWarningsWalk != null
        val showsRecord = isOnHome && !isRecordingActive
        val count = 1 + (if (hasWarnings) 1 else 0) + (if (showsRecord) 1 else 0)
        val rotated by cameraChrome.isRotatedFlow.collectAsStateWithLifecycle()
        val density = LocalDensity.current
        // Match the individually rounded buttons and padding used during placement. The
        // compass only takes a fourth toolbar slot while the map is rotated or tilted.
        val requiredHeight = with(density) {
            val topGap = if (topChromeInset > 0.dp) TopControlsGap else ControlsEdgePadding
            val toolbar = MapActionSize.roundToPx() * if (rotated) 4 else 3
            val stack = MapActionSize.roundToPx() * count + BottomEndStackSpacing.roundToPx() * (count - 1)
            (safeTop + topGap).roundToPx() + toolbar + TopControlsGap.toPx() + stack +
                (safeBottom + BottomActionInset).roundToPx()
        }
        // Even when the toolbar fits, side insets can squeeze the capsule and credits.
        val start = maxOf(sidePanelEdge, safePadding.calculateStartPadding(layoutDirection))
        val end = safePadding.calculateEndPadding(layoutDirection)
        val capsule = activityChrome.visibleCapsule(isRecordingActive)
        val leadingWidth = with(density) { if (capsule != null) capsuleMinWidthPx else MapActionSize.roundToPx() }
        val requiredWidth = with(density) {
            (start + ControlsEdgePadding).roundToPx() + leadingWidth +
                (MapTrailingControlsClearance - BottomActionInset).roundToPx() + (end + BottomActionInset).roundToPx()
        }
        BoxWithConstraints(modifier = modifier.fillMaxSize()) {
            if (constraints.maxWidth < requiredWidth || constraints.maxHeight < requiredHeight) {
                CompactChrome(
                    scale = scale,
                    count = count,
                    leadingWidthPx = leadingWidth,
                    modifier = Modifier.padding(start = start, end = end, top = safeTop, bottom = safeBottom)
                )
            } else {
                RegularChrome(scale)
            }
        }
    }

    @Composable
    private fun CompactChrome(scale: MapScaleBarState, count: Int, leadingWidthPx: Int, modifier: Modifier = Modifier) {
        ShortPanelChrome(
            actionCount = count,
            leadingWidthPx = leadingWidthPx,
            notices = {
                MapNotices(walkChrome, basemapChrome, placesChrome, communityChrome, 0.dp, 0.dp)
                PanelSearchTipSlot(tipSlot)
            },
            scale = { MapScaleBarSlot(scale, overlayState.distanceUnit) },
            activity = {
                Column {
                    activityChrome.visibleCapsule(isRecordingActive)?.let {
                        MapActivityCapsuleSlot(activityChrome = it, distanceUnit = overlayState.distanceUnit)
                    }
                    RecordTipSlot(slot = tipSlot)
                }
            },
            credits = {
                MapCredits(overlayState, isChromeHidden = false, isDimmed = false, onOpenAttributionDialog)
            },
            toolbar = {
                MapSecondaryToolbar(
                    isMapModesOpen = isMapModesOpen,
                    showZoomButtons = true,
                    cameraChrome = cameraChrome,
                    onOpenMapModes = onOpenMapModes,
                    modifier = Modifier.mapMarkerObstruction()
                )
            },
            actions = {
                MapActionButtons(activityChrome, isRecordingActive, isOnHome, myLocationChrome, onOpenRecording)
            },
            modifier = modifier
        )
    }

    @Composable
    private fun BoxScope.RegularChrome(scale: MapScaleBarState) {
        val safePadding = WindowInsets.safeDrawing.asPaddingValues()
        val layoutDirection = LocalLayoutDirection.current
        val topStartPadding = leadingChromePadding(shellLayout, sidePanelEdge, safePadding, layoutDirection)
        val topGap = if (topChromeInset > 0.dp) TopControlsGap else ControlsEdgePadding
        val topPadding = safePadding.calculateTopPadding() + topChromeInset + topGap
        val trailingEdgePadding = safePadding.calculateEndPadding(layoutDirection) + ToolbarEdgePadding
        val tipAnchors = rememberMapTipAnchorCollector()
        val toolbarBottomPx = remember { mutableFloatStateOf(Float.NaN) }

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
            scale = scale,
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
    // Measure the whole search notice, including wrapped lines, before placing the walk and map.
    Column(
        verticalArrangement = Arrangement.spacedBy(WalkStackSpacing),
        modifier = Modifier
            .align(Alignment.TopStart)
            .padding(top = topPadding)
            .onGloballyPositioned(onLeadingChromePositioned)
            .verticalScroll(rememberScrollState())
    ) {
        MapNotices(
            walkChrome,
            basemapChrome,
            placesChrome,
            communityChrome,
            topStartPadding,
            MapTrailingControlsClearance
        )
    }
}

/**
 * Where the bottom chrome rests: just above the bottom sheet's moving top edge on compact windows,
 * or along the window's bottom edge beside the side panel.
 *
 * [toolbarBottomProvider] reports the secondary toolbar's measured bottom edge, which the trailing
 * buttons must stay below, or `NaN` before it is first placed. Like the sheet offset it is read
 * only while placing, so the toolbar growing (the compass appearing, a larger font in the search
 * bar above it) moves the buttons without recomposing map chrome.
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
}

/** Reserve a second column beside the credits only when the walk controls need to wrap. */
@Composable
private fun shouldWrapWarnings(dock: MapBottomDock, hasWarnings: Boolean, isOnHome: Boolean): Boolean {
    val density = LocalDensity.current
    val wrapWarnings by remember(dock, density, hasWarnings, isOnHome) {
        derivedStateOf {
            if (!hasWarnings || !dock.isAboveSheet) return@derivedStateOf false
            with(density) {
                val floor = (dock.sheetTopOffsetProvider() - BottomDockSheetGap.toPx()).roundToInt()
                val available = floor - dock.toolbarBottomProvider() - TopControlsGap.toPx()
                val step = MapActionSize.roundToPx() + BottomEndStackSpacing.roundToPx()
                val stack = MapActionSize.roundToPx() + if (isOnHome) 2 * step else step
                available >= MapActionSize.roundToPx() && available < stack
            }
        }
    }
    return wrapWarnings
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
    scale: MapScaleBarState,
    tipSlot: MapTipSlotState,
    isChromeHidden: Boolean,
    isDimmed: Boolean,
    onOpenRecording: () -> Unit,
    onOpenAttributionDialog: () -> Unit
) {
    if (dock.isHiddenBySheet) return
    val layoutDirection = LocalLayoutDirection.current
    val endPadding = dock.safePadding.calculateEndPadding(layoutDirection) + BottomActionInset

    val hasWarnings = !isRecordingActive && activityChrome.walkSession.junctionWarningsWalk != null
    val wrapWarnings = shouldWrapWarnings(dock, hasWarnings, isOnHome)
    val extraClearance = if (wrapWarnings) MapActionSize + BottomEndStackSpacing else 0.dp
    MapBottomDockBox(
        dock = dock,
        startPadding = dock.startPadding,
        endPadding = endPadding,
        modifier = Modifier.matchParentSize()
    ) {
        Box(modifier = Modifier.padding(end = MapTrailingControlsClearance - BottomActionInset + extraClearance)) {
            MapBottomLeadingStack(
                overlayState = overlayState,
                activityChrome = activityChrome.visibleCapsule(isRecordingActive),
                tipSlot = tipSlot.takeIf { !isChromeHidden },
                isChromeHidden = isChromeHidden,
                isDimmed = isDimmed,
                onOpenAttributionDialog = onOpenAttributionDialog
            )
            MapScaleBarSlot(
                state = scale,
                distanceUnit = overlayState.distanceUnit,
                modifier = ScaleBarAboveStack
            )
        }
    }
    val trailingBottomPadding = if (dock.isAboveSheet) {
        0.dp
    } else {
        dock.safePadding.calculateBottomPadding() + BottomActionInset
    }
    AnimatedVisibility(
        visible = !isChromeHidden,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = Modifier.matchParentSize()
    ) {
        MapTrailingActions(
            wrapWarnings = wrapWarnings,
            dock = dock,
            isOnHome = isOnHome,
            isRecordingActive = isRecordingActive,
            activityChrome = activityChrome,
            myLocationChrome = myLocationChrome,
            onOpenRecording = onOpenRecording,
            modifier = Modifier
                .fillMaxSize()
                .padding(end = endPadding, bottom = trailingBottomPadding)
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
        MapCredits(overlayState, isChromeHidden, isDimmed, onOpenAttributionDialog)
        if (tipSlot != null) RecordTipSlot(slot = tipSlot)
    }
}

@Composable
private fun MapCredits(
    overlayState: MapOverlayState,
    isChromeHidden: Boolean,
    isDimmed: Boolean,
    onOpenAttributionDialog: () -> Unit
) {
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

/**
 * Fill the trailing edge from the bottom up, leaving the top buttons out as the gap between
 * the sheet and toolbar shrinks. Reading the moving edges during placement keeps a sheet drag
 * from recomposing the map controls.
 */
@Composable
private fun MapTrailingActions(
    wrapWarnings: Boolean,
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
            MapActionButtons(activityChrome, isRecordingActive, isOnHome, myLocationChrome, onOpenRecording)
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
            if (wrapWarnings) {
                val warnings = buttons.last()
                warnings.placeRelative(
                    x = constraints.maxWidth - buttons.first().width - spacingPx - warnings.width,
                    y = bottomPx - warnings.height
                )
            }
            val stackSize = if (wrapWarnings) buttons.lastIndex else buttons.size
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
                bottom = dock.safePadding.calculateBottomPadding() + BottomActionInset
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
internal fun SearchAreaPillOverlay(
    pill: MapSearchAreaPillState,
    topStartPadding: Dp,
    topPadding: Dp,
    endPadding: Dp = MapTrailingControlsClearance
) {
    SearchThisAreaPill(
        isSearching = pill.isSearching,
        isEnabled = pill.isEnabled,
        testTag = OpenHikesTestTags.MAP_SEARCH_AREA_BUTTON,
        topStartPadding = topStartPadding,
        topPadding = topPadding,
        endPadding = endPadding,
        onSearch = pill.onSearchArea
    )
}
