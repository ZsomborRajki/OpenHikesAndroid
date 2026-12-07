package app.openhikes.shell

import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalFloatingToolbar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.openhikes.R
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.designsystem.theme.OpenHikesMapChromeTheme
import app.openhikes.core.map.MapOverlayState
import app.openhikes.core.map.MapSearchAreaPillState
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.MapActivityCapsulePolicy
import app.openhikes.core.model.MapAttribution
import app.openhikes.core.model.MapAttributionCredit
import app.openhikes.core.model.MapStyleCatalog
import app.openhikes.core.model.WeatherBadgeState
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.feature.weather.WeatherBadgeSlot
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

private val ControlsEdgePadding = 12.dp
private val TouchTargetMinSize = 48.dp
private val AttributionMinHeight = 48.dp
private val AttributionInnerPaddingHorizontal = 14.dp
private val AttributionInnerPaddingVertical = 8.dp
private val BottomStartSheetGap = 8.dp
private val BottomStartStackSpacing = 8.dp
private val AttributionMinTopClearance = 88.dp
private val DialogRowMinHeight = 48.dp
private val DialogIconSize = 18.dp
private val DialogSpacing = 8.dp
private val PillElevation = 3.dp
private val WalkStackSpacing = 8.dp
private val WalkStackEndClearance = 76.dp
private val TopSearchPillClearance = 56.dp
private val EmptyWeatherBadgeFlow: StateFlow<WeatherBadgeState> = MutableStateFlow(WeatherBadgeState.Idle)

/**
 * Isolated floating weather badge state and tap action hosted inside [MapFloatingControls].
 */
@Immutable
data class MapWeatherChromeState(
    val badgeStateFlow: StateFlow<WeatherBadgeState> = EmptyWeatherBadgeFlow,
    val onOpenWeather: () -> Unit = {},
    val nowEpochMillisProvider: () -> Long = { System.currentTimeMillis() }
)

/**
 * Floating map controls (Material 3 Expressive [VerticalFloatingToolbar]) and clickable
 * data attribution pill + dialog, positioned cleanly around either the bottom sheet or side panel.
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
    onZoomIn: () -> Unit,
    onZoomOut: () -> Unit,
    onResetNorth: () -> Unit,
    onOpenAttributionDialog: () -> Unit,
    onDismissAttributionDialog: () -> Unit,
    onOpenUrl: (String) -> Unit,
    modifier: Modifier = Modifier,
    isMapModesOpen: Boolean = false,
    isRecordingActive: Boolean = false,
    onOpenRecording: () -> Unit = {},
    showTrailMakerButton: Boolean = false,
    onOpenTrailMaker: () -> Unit = {},
    walkChrome: MapWalkChromeState = MapWalkChromeState(),
    placesChrome: MapPlacesChromeState = MapPlacesChromeState(),
    photosChrome: MapPhotosChromeState = MapPhotosChromeState(),
    communityChrome: MapCommunityChromeState = MapCommunityChromeState(),
    weatherChrome: MapWeatherChromeState = MapWeatherChromeState(),
    activityChrome: MapActivityChromeState = MapActivityChromeState(),
    tipChrome: MapTipChromeState = MapTipChromeState()
) {
    val safePadding = WindowInsets.safeDrawing.asPaddingValues()
    val layoutDirection = LocalLayoutDirection.current
    val topStartPadding = if (shellLayout == ShellLayout.SIDE_PANEL) {
        sidePanelEdge + ControlsEdgePadding
    } else {
        safePadding.calculateStartPadding(layoutDirection) + ControlsEdgePadding
    }
    val chromeDarkTheme = MapStyleCatalog.style(overlayState.mapStyleId)
        .chrome
        .resolveDarkTheme(isSystemInDarkTheme())

    OpenHikesMapChromeTheme(darkTheme = chromeDarkTheme) {
        MapFloatingChromeBox(
            shellLayout = shellLayout,
            sheetDetent = sheetDetent,
            sheetTopOffsetProvider = sheetTopOffsetProvider,
            sidePanelEdge = sidePanelEdge,
            topStartPadding = topStartPadding,
            safePadding = safePadding,
            layoutDirection = layoutDirection,
            overlayState = overlayState,
            isMapModesOpen = isMapModesOpen,
            isRecordingActive = isRecordingActive,
            showTrailMakerButton = showTrailMakerButton,
            walkChrome = walkChrome,
            placesChrome = placesChrome,
            photosChrome = photosChrome,
            communityChrome = communityChrome,
            weatherChrome = weatherChrome,
            activityChrome = activityChrome,
            tipChrome = tipChrome,
            onOpenRecording = onOpenRecording,
            onOpenTrailMaker = onOpenTrailMaker,
            onOpenMapModes = onOpenMapModes,
            onZoomIn = onZoomIn,
            onZoomOut = onZoomOut,
            onResetNorth = onResetNorth,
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
private fun MapFloatingChromeBox(
    shellLayout: ShellLayout,
    sheetDetent: SheetDetent,
    sheetTopOffsetProvider: () -> Float,
    sidePanelEdge: Dp,
    topStartPadding: Dp,
    safePadding: PaddingValues,
    layoutDirection: LayoutDirection,
    overlayState: MapOverlayState,
    isMapModesOpen: Boolean,
    isRecordingActive: Boolean,
    showTrailMakerButton: Boolean,
    walkChrome: MapWalkChromeState,
    placesChrome: MapPlacesChromeState,
    photosChrome: MapPhotosChromeState,
    communityChrome: MapCommunityChromeState,
    weatherChrome: MapWeatherChromeState,
    activityChrome: MapActivityChromeState,
    tipChrome: MapTipChromeState,
    onOpenRecording: () -> Unit,
    onOpenTrailMaker: () -> Unit,
    onOpenMapModes: () -> Unit,
    onZoomIn: () -> Unit,
    onZoomOut: () -> Unit,
    onResetNorth: () -> Unit,
    onOpenAttributionDialog: () -> Unit,
    modifier: Modifier = Modifier
) {
    val tipAnchors = rememberMapTipAnchorCollector()
    Box(modifier = modifier.fillMaxSize().onGloballyPositioned(tipAnchors::onContainerPositioned)) {
        val topPadding = safePadding.calculateTopPadding() + ControlsEdgePadding
        MapTopLeadingOverlays(
            walkChrome = walkChrome,
            weatherChrome = weatherChrome,
            placesChrome = placesChrome,
            communityChrome = communityChrome,
            distanceUnit = overlayState.distanceUnit,
            topStartPadding = topStartPadding,
            topPadding = topPadding,
            onLeadingChromePositioned = tipAnchors::onLeadingChromePositioned
        )
        MapActionToolbar(
            isMapModesOpen = isMapModesOpen,
            isRecordingActive = isRecordingActive,
            showTrailMakerButton = showTrailMakerButton,
            showAddPlaceButton = placesChrome.showAddPlaceButton,
            walkChrome = walkChrome,
            photosChrome = photosChrome,
            onOpenRecording = onOpenRecording,
            onOpenTrailMaker = onOpenTrailMaker,
            onAddPlace = placesChrome.onAddPlace,
            onOpenMapModes = onOpenMapModes,
            onZoomIn = onZoomIn,
            onZoomOut = onZoomOut,
            onResetNorth = onResetNorth,
            tipAnchors = tipAnchors,
            modifier = Modifier.align(Alignment.TopEnd).padding(safePadding).padding(ControlsEdgePadding)
        )
        MapBottomStartChrome(
            shellLayout = shellLayout,
            sheetDetent = sheetDetent,
            sheetTopOffsetProvider = sheetTopOffsetProvider,
            sidePanelEdge = sidePanelEdge,
            safeStart = safePadding.calculateStartPadding(layoutDirection),
            safeEnd = safePadding.calculateEndPadding(layoutDirection),
            safeBottom = safePadding.calculateBottomPadding(),
            overlayState = overlayState,
            isRecordingActive = isRecordingActive,
            activityChrome = activityChrome,
            onOpenAttributionDialog = onOpenAttributionDialog
        )
        MapTipOverlaySlot(
            tipChrome = tipChrome,
            anchorsState = tipAnchors.metricsState,
            shellLayout = shellLayout,
            sheetDetent = sheetDetent,
            isOnRoot = showTrailMakerButton,
            isRecordingActive = isRecordingActive,
            placesChrome = placesChrome,
            communityChrome = communityChrome,
            walkChrome = walkChrome,
            weatherChrome = weatherChrome,
            topStartPadding = topStartPadding,
            topPadding = topPadding
        )
    }
}

@Composable
private fun BoxScope.MapTopLeadingOverlays(
    walkChrome: MapWalkChromeState,
    weatherChrome: MapWeatherChromeState,
    placesChrome: MapPlacesChromeState,
    communityChrome: MapCommunityChromeState,
    distanceUnit: DistanceUnit,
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
        distanceUnit = distanceUnit,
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

@Composable
private fun MapBottomStartChrome(
    shellLayout: ShellLayout,
    sheetDetent: SheetDetent,
    sheetTopOffsetProvider: () -> Float,
    sidePanelEdge: Dp,
    safeStart: Dp,
    safeEnd: Dp,
    safeBottom: Dp,
    overlayState: MapOverlayState,
    isRecordingActive: Boolean,
    activityChrome: MapActivityChromeState,
    onOpenAttributionDialog: () -> Unit
) {
    if (shellLayout == ShellLayout.BOTTOM_SHEET && sheetDetent == SheetDetent.EXPANDED) return
    val mayShowCapsule = MapActivityCapsulePolicy.resolveActivity(
        recordingActive = isRecordingActive,
        recordingOnTop = activityChrome.recordingOnTop,
        walkedHikeId = activityChrome.walkSession.walkedHikeId.takeIf { activityChrome.walkSession.isWalkActive },
        hikeOnTop = activityChrome.hikeOnTop
    ) != null
    val showAttribution = overlayState.attribution.credits.isNotEmpty()
    if (!mayShowCapsule && !showAttribution) return

    val density = LocalDensity.current
    val capsuleEndPadding = if (shellLayout == ShellLayout.SIDE_PANEL) {
        WalkStackEndClearance - ControlsEdgePadding
    } else {
        0.dp
    }
    val containerModifier = if (shellLayout == ShellLayout.BOTTOM_SHEET) {
        val bottomGapPx = with(density) { BottomStartSheetGap.toPx() }
        val minTopPx = with(density) { AttributionMinTopClearance.toPx() }
        Modifier
            .fillMaxSize()
            .padding(start = safeStart + ControlsEdgePadding, end = safeEnd + ControlsEdgePadding)
            .layout { measurable, constraints ->
                val placeable = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
                layout(constraints.maxWidth, constraints.maxHeight) {
                    val y = (sheetTopOffsetProvider() - bottomGapPx - placeable.height)
                        .coerceAtLeast(minTopPx).roundToInt()
                    placeable.placeRelative(0, y)
                }
            }
    } else {
        Modifier
            .fillMaxSize()
            .padding(
                start = sidePanelEdge + ControlsEdgePadding,
                end = safeEnd + ControlsEdgePadding,
                bottom = safeBottom + ControlsEdgePadding
            )
    }
    Box(
        contentAlignment = if (shellLayout == ShellLayout.BOTTOM_SHEET) Alignment.TopStart else Alignment.BottomStart,
        modifier = containerModifier
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(BottomStartStackSpacing)) {
            if (mayShowCapsule) {
                MapActivityCapsuleSlot(
                    activityChrome = activityChrome,
                    distanceUnit = overlayState.distanceUnit,
                    modifier = Modifier.padding(end = capsuleEndPadding)
                )
            }
            if (showAttribution) {
                AttributionPill(compactText = overlayState.attribution.compactText, onClick = onOpenAttributionDialog)
            }
        }
    }
}

@Composable
private fun WalkChromeStack(
    walkChrome: MapWalkChromeState,
    weatherChrome: MapWeatherChromeState,
    distanceUnit: app.openhikes.core.model.DistanceUnit,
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
                end = WalkStackEndClearance
            )
            .onGloballyPositioned(onContentPositioned)
    ) {
        WeatherBadgeSlot(
            badgeStateFlow = weatherChrome.badgeStateFlow,
            distanceUnit = distanceUnit,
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
        WalkTimeLeftBubble(timeLeftFlow = walkChrome.timeLeftMarkFlow)
    }
}

@Composable
private fun SearchAreaPillOverlay(pill: MapSearchAreaPillState, topStartPadding: Dp, topPadding: Dp) {
    Box(
        contentAlignment = Alignment.TopCenter,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = topStartPadding, top = topPadding, end = WalkStackEndClearance)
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
                    .size(DialogIconSize)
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

@Suppress("LongParameterList")
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun MapActionToolbar(
    isMapModesOpen: Boolean,
    isRecordingActive: Boolean,
    showTrailMakerButton: Boolean,
    showAddPlaceButton: Boolean,
    walkChrome: MapWalkChromeState,
    photosChrome: MapPhotosChromeState,
    onOpenRecording: () -> Unit,
    onOpenTrailMaker: () -> Unit,
    onAddPlace: () -> Unit,
    onOpenMapModes: () -> Unit,
    onZoomIn: () -> Unit,
    onZoomOut: () -> Unit,
    onResetNorth: () -> Unit,
    tipAnchors: MapTipAnchorCollector,
    modifier: Modifier = Modifier
) {
    VerticalFloatingToolbar(
        expanded = true,
        colors = FloatingToolbarDefaults.standardFloatingToolbarColors(),
        modifier = modifier
    ) {
        if (!isRecordingActive) {
            RecordActionButton(
                onOpenRecording = onOpenRecording,
                modifier = Modifier.onGloballyPositioned(tipAnchors::onRecordPositioned)
            )
        }
        if (showTrailMakerButton) {
            MapToolbarIconButton(
                iconRes = OpenHikesIcons.Route,
                contentDescription = stringResource(R.string.action_make_trail),
                testTag = OpenHikesTestTags.MAP_TRAIL_MAKER_BUTTON,
                onClick = onOpenTrailMaker,
                modifier = Modifier.onGloballyPositioned(tipAnchors::onMakeTrailPositioned)
            )
        }
        if (photosChrome.showPhotoButtons) {
            MapPhotoToolbarButtons(photosChrome = photosChrome)
        }
        if (showAddPlaceButton) {
            MapToolbarIconButton(
                iconRes = OpenHikesIcons.AddLocation,
                contentDescription = stringResource(R.string.action_add_place),
                testTag = OpenHikesTestTags.MAP_ADD_PLACE_BUTTON,
                onClick = onAddPlace
            )
        }
        if (walkChrome.session.isJunctionWarningsOffered) {
            JunctionWarningsToolbarButton(
                enabled = walkChrome.session.isJunctionWarningsEnabled,
                onToggle = walkChrome.onToggleJunctionWarnings
            )
        }
        MapModesToolbarButton(isOpen = isMapModesOpen, onClick = onOpenMapModes)
        MapZoomToolbarButtons(onZoomIn = onZoomIn, onZoomOut = onZoomOut, onResetNorth = onResetNorth)
    }
}

@Composable
private fun ColumnScope.MapPhotoToolbarButtons(photosChrome: MapPhotosChromeState) {
    MapToolbarIconButton(
        iconRes = OpenHikesIcons.PhotoCamera,
        contentDescription = stringResource(R.string.action_take_photo),
        testTag = OpenHikesTestTags.MAP_CAMERA_BUTTON,
        onClick = photosChrome.onTakePhoto
    )
    MapToolbarIconButton(
        iconRes = OpenHikesIcons.PhotoLibrary,
        contentDescription = stringResource(R.string.action_add_photo_from_library),
        testTag = OpenHikesTestTags.MAP_PHOTO_LIBRARY_BUTTON,
        onClick = photosChrome.onAddFromLibrary
    )
}

@Composable
private fun ColumnScope.MapZoomToolbarButtons(onZoomIn: () -> Unit, onZoomOut: () -> Unit, onResetNorth: () -> Unit) {
    MapToolbarIconButton(
        iconRes = OpenHikesIcons.Add,
        contentDescription = stringResource(R.string.map_zoom_in_description),
        testTag = OpenHikesTestTags.MAP_ZOOM_IN_BUTTON,
        onClick = onZoomIn
    )
    MapToolbarIconButton(
        iconRes = OpenHikesIcons.Remove,
        contentDescription = stringResource(R.string.map_zoom_out_description),
        testTag = OpenHikesTestTags.MAP_ZOOM_OUT_BUTTON,
        onClick = onZoomOut
    )
    MapToolbarIconButton(
        iconRes = OpenHikesIcons.Explore,
        contentDescription = stringResource(R.string.map_reset_north_description),
        testTag = OpenHikesTestTags.MAP_RESET_NORTH_BUTTON,
        onClick = onResetNorth
    )
}

@Composable
private fun MapModesToolbarButton(isOpen: Boolean, onClick: () -> Unit) {
    val label = stringResource(R.string.action_map_modes)
    if (isOpen) {
        FilledTonalIconButton(
            onClick = onClick,
            modifier = Modifier
                .defaultMinSize(minWidth = TouchTargetMinSize, minHeight = TouchTargetMinSize)
                .testTag(OpenHikesTestTags.MAP_MODES_BUTTON)
        ) {
            Icon(
                painter = painterResource(OpenHikesIcons.Layers),
                contentDescription = label
            )
        }
    } else {
        IconButton(
            onClick = onClick,
            modifier = Modifier
                .defaultMinSize(minWidth = TouchTargetMinSize, minHeight = TouchTargetMinSize)
                .testTag(OpenHikesTestTags.MAP_MODES_BUTTON)
        ) {
            Icon(
                painter = painterResource(OpenHikesIcons.Layers),
                contentDescription = label
            )
        }
    }
}

@Composable
private fun MapToolbarIconButton(
    iconRes: Int,
    contentDescription: String,
    testTag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    IconButton(
        onClick = onClick,
        modifier = modifier
            .defaultMinSize(minWidth = TouchTargetMinSize, minHeight = TouchTargetMinSize)
            .testTag(testTag)
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = contentDescription
        )
    }
}

@Composable
private fun RecordActionButton(onOpenRecording: () -> Unit, modifier: Modifier = Modifier) {
    IconButton(
        onClick = onOpenRecording,
        modifier = modifier
            .defaultMinSize(minWidth = TouchTargetMinSize, minHeight = TouchTargetMinSize)
            .testTag(OpenHikesTestTags.RECORD_BUTTON)
    ) {
        Icon(
            painter = painterResource(OpenHikesIcons.Record),
            contentDescription = stringResource(R.string.action_record_hike)
        )
    }
}

@Composable
private fun AttributionPill(compactText: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val accessibilityText = stringResource(R.string.map_attribution_button_description, compactText)
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shadowElevation = PillElevation,
        modifier = modifier
            .defaultMinSize(minHeight = AttributionMinHeight)
            .semantics { contentDescription = accessibilityText }
            .testTag(OpenHikesTestTags.MAP_ATTRIBUTION)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(
                horizontal = AttributionInnerPaddingHorizontal,
                vertical = AttributionInnerPaddingVertical
            )
        ) {
            Text(
                text = compactText,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun MapAttributionDialog(attribution: MapAttribution, onDismiss: () -> Unit, onOpenUrl: (String) -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(OpenHikesTestTags.MAP_ATTRIBUTION_DIALOG),
        title = { Text(text = stringResource(R.string.map_attribution_dialog_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(DialogSpacing)) {
                attribution.credits.forEachIndexed { index, credit ->
                    if (index > 0) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                    AttributionCreditRow(credit = credit, onOpenUrl = onOpenUrl)
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.defaultMinSize(minHeight = TouchTargetMinSize)
            ) {
                Text(text = stringResource(R.string.map_attribution_dialog_close))
            }
        }
    )
}

@Composable
private fun AttributionCreditRow(credit: MapAttributionCredit, onOpenUrl: (String) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = DialogRowMinHeight)
            .clickable(role = Role.Button) { onOpenUrl(credit.url) }
            .semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = credit.plainText,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = credit.url,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Icon(
            painter = painterResource(OpenHikesIcons.OpenInNew),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(DialogIconSize)
        )
    }
}
