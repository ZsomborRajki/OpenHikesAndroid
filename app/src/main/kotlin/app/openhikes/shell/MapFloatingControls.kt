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
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.openhikes.R
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.designsystem.theme.OpenHikesMapChromeTheme
import app.openhikes.core.map.MapCameraState
import app.openhikes.core.map.MapOverlayState
import app.openhikes.core.map.MapSearchAreaPillState
import app.openhikes.core.map.mapMarkerObstruction
import app.openhikes.core.model.MapActivityCapsulePolicy
import app.openhikes.core.model.MapScaleBarPolicy
import app.openhikes.core.model.MapScaleReading
import app.openhikes.core.model.MapStyleCatalog
import app.openhikes.core.model.TemperatureUnit
import app.openhikes.core.model.WeatherBadgeState
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.feature.weather.WeatherBadgeSlot
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

private val ControlsEdgePadding = 12.dp
private val ToolbarEdgePadding = 10.dp
private val TopControlsGap = 8.dp
private val BottomActionInset = 16.dp
private val TouchTargetMinSize = 48.dp
private val BottomDockSheetGap = 16.dp
private val BottomStartStackSpacing = 8.dp
private val BottomEndStackSpacing = 16.dp
private val BottomDockMinTopClearance = 88.dp
private val PillIconSize = 18.dp
private val WalkStackSpacing = 8.dp

/** Keep leading chrome at least 8dp away from the trailing buttons. */
internal val MapTrailingControlsClearance = BottomActionInset + MapActionSize + 8.dp
private val TopSearchPillClearance = 56.dp
private val EmptyWeatherBadgeFlow: StateFlow<WeatherBadgeState> = MutableStateFlow(WeatherBadgeState.Idle)
private val MapNotRotatedFlow: StateFlow<Boolean> = MutableStateFlow(false)
private val NorthUpBearingFlow: StateFlow<Double> = MutableStateFlow(0.0)
private val DefaultMapScaleFlow: StateFlow<MapScaleReading> = MutableStateFlow(
    MapScaleBarPolicy.reading(latitude = MapCameraState.DEFAULT_CENTER.latitude, zoom = MapCameraState.DEFAULT_ZOOM)
)

/**
 * Isolated floating weather badge state and tap action hosted inside [MapFloatingControls].
 */
@Immutable
data class MapWeatherChromeState(
    val temperatureUnit: TemperatureUnit = TemperatureUnit.CELSIUS,
    val badgeStateFlow: StateFlow<WeatherBadgeState> = EmptyWeatherBadgeFlow,
    val onOpenWeather: () -> Unit = {},
    val nowEpochMillisProvider: () -> Long = { System.currentTimeMillis() }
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
 * top trailing edge, and the My Location and Record buttons at the bottom trailing edge just above
 * the sheet. The clickable data attribution pill and the active-activity capsule share the bottom
 * leading edge.
 *
 * [topChromeInset] leaves room for home search and chips or the hike detail chips. [isOnHome]
 * and [showsCommunityChip] say whether the home chips are on screen, which decides where the tips
 * explaining them may go.
 *
 * [isChromeHidden] fades out everything but the map credits, the scale bar, and an activity under
 * way, for the hiker who tapped the map to see it bare.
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
    weatherChrome: MapWeatherChromeState = MapWeatherChromeState(),
    basemapChrome: MapBasemapChromeState = MapBasemapChromeState(),
    activityChrome: MapActivityChromeState = MapActivityChromeState(),
    tipChrome: MapTipChromeState = MapTipChromeState(),
    myLocationChrome: MapMyLocationChromeState = MapMyLocationChromeState(),
    isChromeHidden: Boolean = false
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
            topChromeInset = topChromeInset,
            cameraChrome = cameraChrome,
            walkChrome = walkChrome,
            placesChrome = placesChrome,
            communityChrome = communityChrome,
            weatherChrome = weatherChrome,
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
            isChromeHidden = isChromeHidden,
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
    topChromeInset: Dp,
    cameraChrome: MapCameraChromeState,
    walkChrome: MapWalkChromeState,
    placesChrome: MapPlacesChromeState,
    communityChrome: MapCommunityChromeState,
    weatherChrome: MapWeatherChromeState,
    basemapChrome: MapBasemapChromeState,
    activityChrome: MapActivityChromeState,
    tipSlot: MapTipSlotState,
    myLocationChrome: MapMyLocationChromeState,
    isChromeHidden: Boolean,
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
            weatherChrome = weatherChrome,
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
                    walkChrome = walkChrome,
                    weatherChrome = weatherChrome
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
            activityChrome = activityChrome,
            myLocationChrome = myLocationChrome,
            scaleFlow = cameraChrome.scaleFlow,
            tipSlot = tipSlot,
            isChromeHidden = isChromeHidden,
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
    weatherChrome: MapWeatherChromeState,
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
                weatherChrome = weatherChrome,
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
    walkChrome: MapWalkChromeState,
    weatherChrome: MapWeatherChromeState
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
        weatherChrome = weatherChrome,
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
    weatherChrome: MapWeatherChromeState,
    basemapChrome: MapBasemapChromeState,
    placesChrome: MapPlacesChromeState,
    communityChrome: MapCommunityChromeState,
    topStartPadding: Dp,
    topPadding: Dp,
    onLeadingChromePositioned: (LayoutCoordinates) -> Unit
) {
    val hasTopSearchPill = placesChrome.searchAreaPill?.isVisible == true ||
        communityChrome.searchPill?.isVisible == true
    val topStartStackPadding = if (hasTopSearchPill) topPadding + TopSearchPillClearance else topPadding
    WalkChromeStack(
        walkChrome = walkChrome,
        weatherChrome = weatherChrome,
        basemapChrome = basemapChrome,
        topStartPadding = topStartPadding,
        topPadding = topStartStackPadding,
        onContentPositioned = onLeadingChromePositioned,
        modifier = Modifier.align(Alignment.TopStart)
    )
    val placesPill = placesChrome.searchAreaPill?.takeIf { it.isVisible }
    if (placesPill != null) {
        SearchAreaPillOverlay(
            pill = placesPill,
            topStartPadding = topStartPadding,
            topPadding = topPadding
        )
    } else if (communityChrome.searchPill?.isVisible == true) {
        CommunitySearchPillOverlay(
            chrome = communityChrome,
            topStartPadding = topStartPadding,
            topPadding = topPadding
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

/**
 * Bottom row of map chrome. The leading stack holds the active-activity capsule, the attribution
 * pill, and the Record tip, with the scale bar floating just above the stack while zooming; the
 * trailing stack holds My Location above the primary Record button, where the thumb rests and
 * where hikers coming from Google Maps look for them.
 *
 * Both stacks rest on the same baseline, so the Record tip at the bottom of the leading stack
 * lines up with the Record button without measuring either of them.
 */
@Composable
private fun BoxScope.MapBottomChrome(
    dock: MapBottomDock,
    overlayState: MapOverlayState,
    isRecordingActive: Boolean,
    activityChrome: MapActivityChromeState,
    myLocationChrome: MapMyLocationChromeState,
    scaleFlow: StateFlow<MapScaleReading>,
    tipSlot: MapTipSlotState,
    isChromeHidden: Boolean,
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

    MapBottomDockBox(
        dock = dock,
        startPadding = dock.startPadding,
        endPadding = endPadding,
        modifier = Modifier.matchParentSize()
    ) {
        Box(modifier = Modifier.padding(end = MapTrailingControlsClearance - BottomActionInset)) {
            Column(verticalArrangement = Arrangement.spacedBy(BottomStartStackSpacing)) {
                if (mayShowCapsule) {
                    MapActivityCapsuleSlot(activityChrome = activityChrome, distanceUnit = overlayState.distanceUnit)
                }
                if (overlayState.attribution.credits.isNotEmpty()) {
                    AttributionPill(
                        compactText = overlayState.attribution.compactText,
                        onClick = onOpenAttributionDialog,
                        modifier = Modifier.mapMarkerObstruction()
                    )
                }
                if (!isChromeHidden) RecordTipSlot(slot = tipSlot)
            }
            MapScaleBarSlot(
                readingFlow = scaleFlow,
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
            dock = dock,
            showRecordButton = !isRecordingActive,
            isRecordWaitingFlow = activityChrome.isRecordWaitingFlow,
            myLocationChrome = myLocationChrome,
            onOpenRecording = onOpenRecording,
            modifier = Modifier
                .fillMaxSize()
                .padding(end = endPadding, bottom = trailingBottomPadding)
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
 * My Location above the primary Record button at the trailing edge, resting on the sheet's top
 * edge (or the window's bottom edge beside the side panel) and never rising into the secondary
 * toolbar above them.
 *
 * When the sheet climbs so high, or the window is so short, that both buttons no longer fit
 * between the toolbar and that edge, only the one hikers came for stays: Record, or My Location
 * while a recording is under way. When not even that fits, the buttons step aside entirely, as
 * they do for the fully expanded sheet, rather than covering the toolbar or sliding under the
 * sheet. The decision is made while placing, so dragging the sheet never recomposes map chrome.
 */
@Composable
private fun MapTrailingActions(
    dock: MapBottomDock,
    showRecordButton: Boolean,
    isRecordWaitingFlow: StateFlow<Boolean>,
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
            MyLocationButton(chrome = myLocationChrome, modifier = Modifier.mapMarkerObstruction())
            if (showRecordButton) {
                RecordFloatingButton(
                    isWaitingFlow = isRecordWaitingFlow,
                    onOpenRecording = onOpenRecording,
                    modifier = Modifier.mapMarkerObstruction()
                )
            }
        },
        modifier = modifier
    ) { measurables, constraints ->
        val looseConstraints = constraints.copy(minWidth = 0, minHeight = 0)
        val myLocation = measurables[0].measure(looseConstraints)
        val record = measurables.getOrNull(1)?.measure(looseConstraints)
        layout(constraints.maxWidth, constraints.maxHeight) {
            val floorPx = if (dock.isAboveSheet) {
                dock.sheetTopOffsetProvider() - sheetGapPx
            } else {
                constraints.maxHeight.toFloat()
            }
            val toolbarBottomPx = dock.toolbarBottomProvider()
            val ceilingPx = if (toolbarBottomPx.isNaN()) 0f else toolbarBottomPx + toolbarGapPx
            val shown = trailingActionsThatFit(
                availableHeightPx = floorPx - ceilingPx,
                myLocation = myLocation,
                record = record,
                spacingPx = spacingPx
            )
            var bottomPx = floorPx.roundToInt()
            shown.asReversed().forEach { placeable ->
                bottomPx -= placeable.height
                placeable.placeRelative(x = constraints.maxWidth - placeable.width, y = bottomPx)
                bottomPx -= spacingPx
            }
        }
    }
}

/**
 * The trailing buttons that fit in [availableHeightPx], top to bottom: both stacked, else the
 * primary one alone ([record] when offered), else none.
 */
private fun trailingActionsThatFit(
    availableHeightPx: Float,
    myLocation: Placeable,
    record: Placeable?,
    spacingPx: Int
): List<Placeable> {
    val both = listOfNotNull(myLocation, record)
    val primary = record ?: myLocation
    return when {
        both.sumOf { it.height } + spacingPx * (both.size - 1) <= availableHeightPx -> both
        primary.height <= availableHeightPx -> listOf(primary)
        else -> emptyList()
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

@Composable
private fun WalkChromeStack(
    walkChrome: MapWalkChromeState,
    weatherChrome: MapWeatherChromeState,
    basemapChrome: MapBasemapChromeState,
    topStartPadding: Dp,
    topPadding: Dp,
    onContentPositioned: (LayoutCoordinates) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(WalkStackSpacing),
        modifier = modifier
            .padding(
                start = topStartPadding,
                top = topPadding,
                end = MapTrailingControlsClearance
            )
            .onGloballyPositioned(onContentPositioned)
    ) {
        WeatherBadgeSlot(
            badgeStateFlow = weatherChrome.badgeStateFlow,
            temperatureUnit = weatherChrome.temperatureUnit,
            onClick = weatherChrome.onOpenWeather,
            nowEpochMillisProvider = weatherChrome.nowEpochMillisProvider
        )
        walkChrome.session.startNotice?.let { notice ->
            WalkStartedPill(
                notice = notice,
                onOpenHike = walkChrome.onOpenWalkedHike,
                onDismiss = walkChrome.onDismissStartNotice
            )
        }
        // Below the walk: an activity under way always reads first.
        MapBasemapNoticeSlot(chrome = basemapChrome)
    }
}

/** The *Search This Area* pill a places search (Places Around Trail, Places Nearby) puts over the map. */
@Composable
internal fun SearchAreaPillOverlay(pill: MapSearchAreaPillState, topStartPadding: Dp, topPadding: Dp) {
    Box(
        contentAlignment = Alignment.TopCenter,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = topStartPadding, top = topPadding, end = MapTrailingControlsClearance)
    ) {
        FilledTonalButton(
            onClick = pill.onSearchArea,
            enabled = pill.isEnabled && !pill.isSearching,
            shape = CircleShape,
            modifier = Modifier
                .defaultMinSize(minHeight = TouchTargetMinSize)
                .testTag(OpenHikesTestTags.MAP_SEARCH_AREA_BUTTON)
        ) {
            Icon(
                painter = painterResource(OpenHikesIcons.Search),
                contentDescription = null,
                modifier = Modifier
                    .padding(end = 6.dp)
                    .size(PillIconSize)
            )
            Text(
                text = if (pill.isSearching) {
                    stringResource(R.string.map_search_area_searching)
                } else {
                    stringResource(R.string.map_search_area_label)
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
