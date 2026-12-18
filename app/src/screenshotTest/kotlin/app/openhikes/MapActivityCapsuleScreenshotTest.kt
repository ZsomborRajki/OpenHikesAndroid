package app.openhikes

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.tooling.preview.Preview
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.NavigationEventDispatcherOwner
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import androidx.window.core.layout.WindowSizeClass
import androidx.window.core.layout.computeWindowSizeClass
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.location.RecordingSessionState
import app.openhikes.core.location.TrailWalkSessionState
import app.openhikes.core.map.MapWalkTimeLeft
import app.openhikes.core.map.CommunityMapInteractionHandler
import app.openhikes.core.map.MapCameraCommand
import app.openhikes.core.map.MapCameraState
import app.openhikes.core.map.MapCommunityOverlay
import app.openhikes.core.map.MapInteractionEvents
import app.openhikes.core.map.MapOverlayState
import app.openhikes.core.map.MapPlaceMarker
import app.openhikes.core.map.MapRouteEditOverlay
import app.openhikes.core.map.MapRouteHighlight
import app.openhikes.core.map.MapRouteOverlay
import app.openhikes.core.map.MapTrailDraftOverlay
import app.openhikes.core.map.MapTrailPhotosOverlay
import app.openhikes.core.map.MapTrailPlacesOverlay
import app.openhikes.core.map.MapWalkCoverageOverlay
import app.openhikes.core.map.RouteEditMapInteractionHandler
import app.openhikes.core.map.TrailDraftMapInteractionHandler
import app.openhikes.core.map.TrailMapRenderer
import app.openhikes.core.map.TrailPhotosMapInteractionHandler
import app.openhikes.core.map.TrailPlacesMapInteractionHandler
import app.openhikes.core.model.HikerTrackingMode
import app.openhikes.core.model.HikerPosition
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.MapStyleId
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingStatsSnapshot
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.feature.hikes.HikeLibraryScreen
import app.openhikes.feature.hikes.HikeLibraryUiState
import app.openhikes.shell.MapActivityChromeState
import app.openhikes.shell.MapChromeUiState
import app.openhikes.shell.OpenHikesShellContent
import com.android.tools.screenshot.PreviewTest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

@PreviewTest
@Preview(name = "Capsule Recording Portrait Light", showBackground = true, widthDp = 411, heightDp = 891)
@Composable
fun CapsuleRecordingPortraitLightPreview() {
    CapsuleShellPreviewHost(
        widthDp = 411f,
        heightDp = 891f,
        darkTheme = false,
        isRecordingActive = true,
        activityChrome = MapActivityChromeState(
            recordingSessionFlow = MutableStateFlow(
                RecordingSessionState(
                    phase = RecordingPhase.RECORDING,
                    sessionId = "rec-preview",
                    sessionStartedAtEpochMillis = 1_781_510_400_000L
                )
            ),
            recordingStatsFlow = MutableStateFlow(RecordingStatsSnapshot(distanceMeters = 3_420.0, pointCount = 42)),
            recordingElapsedSecondsProvider = { 2_520.0 }
        )
    )
}

@PreviewTest
@Preview(name = "Capsule Paused Recording Dark", showBackground = true, widthDp = 411, heightDp = 891)
@Composable
fun CapsulePausedRecordingDarkPreview() {
    CapsuleShellPreviewHost(
        widthDp = 411f,
        heightDp = 891f,
        darkTheme = true,
        mapStyleId = MapStyleId.OPENHIKES_DARK,
        isRecordingActive = true,
        activityChrome = MapActivityChromeState(
            recordingSessionFlow = MutableStateFlow(
                RecordingSessionState(
                    phase = RecordingPhase.PAUSED,
                    sessionId = "rec-preview",
                    sessionStartedAtEpochMillis = 1_781_510_400_000L
                )
            ),
            recordingStatsFlow = MutableStateFlow(RecordingStatsSnapshot(distanceMeters = 5_100.0, pointCount = 80)),
            recordingElapsedSecondsProvider = { 4_380.0 }
        )
    )
}

@PreviewTest
@Preview(name = "Capsule Walk Landscape Side Panel", showBackground = true, widthDp = 800, heightDp = 400)
@Composable
fun CapsuleWalkLandscapeSidePanelPreview() {
    val walkSession = TrailWalkSessionState(
        walkedHikeId = HikeId("thumsee"),
        walkedHikeTitle = "Thumsee Loop",
        phase = TrailWalkPhase.FOLLOWING,
        walkStartedAtEpochMillis = 1_781_510_400_000L
    )
    CapsuleShellPreviewHost(
        widthDp = 800f,
        heightDp = 400f,
        darkTheme = false,
        walkSession = walkSession,
        activityChrome = MapActivityChromeState(
            walkSession = walkSession,
            walkActiveSecondsProvider = { 1_860.0 }
        )
    )
}

@PreviewTest
@Preview(
    name = "Capsule Recording Font Scale 200",
    showBackground = true,
    widthDp = 411,
    heightDp = 891,
    fontScale = 2.0f
)
@Composable
fun CapsuleRecordingFontScale200Preview() {
    CapsuleShellPreviewHost(
        widthDp = 411f,
        heightDp = 891f,
        darkTheme = false,
        isRecordingActive = true,
        activityChrome = MapActivityChromeState(
            recordingSessionFlow = MutableStateFlow(
                RecordingSessionState(
                    phase = RecordingPhase.PAUSED,
                    sessionId = "rec-preview",
                    sessionStartedAtEpochMillis = 1_781_510_400_000L,
                    isAutoPaused = true
                )
            ),
            recordingStatsFlow = MutableStateFlow(RecordingStatsSnapshot(distanceMeters = 12_450.0, pointCount = 190)),
            recordingElapsedSecondsProvider = { 11_700.0 }
        )
    )
}

@PreviewTest
@Preview(name = "Capsule Saving Status Only Terrain Dark", showBackground = true, widthDp = 411, heightDp = 891)
@Composable
fun CapsuleSavingStatusOnlyTerrainDarkPreview() {
    CapsuleShellPreviewHost(
        widthDp = 411f,
        heightDp = 891f,
        darkTheme = false,
        mapStyleId = MapStyleId.OPENHIKES_TERRAIN_DARK,
        isRecordingActive = true,
        activityChrome = MapActivityChromeState(
            recordingSessionFlow = MutableStateFlow(
                RecordingSessionState(
                    phase = RecordingPhase.SAVING,
                    sessionId = "rec-preview",
                    sessionStartedAtEpochMillis = 1_781_510_400_000L
                )
            ),
            recordingStatsFlow = MutableStateFlow(RecordingStatsSnapshot(distanceMeters = 6_800.0, pointCount = 95)),
            recordingElapsedSecondsProvider = { 5_400.0 }
        )
    )
}

@Composable
private fun CapsuleShellPreviewHost(
    widthDp: Float,
    heightDp: Float,
    darkTheme: Boolean,
    mapStyleId: String = MapStyleId.OPENHIKES,
    isRecordingActive: Boolean = false,
    walkSession: TrailWalkSessionState = TrailWalkSessionState(),
    activityChrome: MapActivityChromeState = MapActivityChromeState()
) {
    val previewRenderer = remember { PreviewBlankMapRenderer() }
    val searchQueryState = remember { mutableStateOf("") }
    val viewModelStoreOwner = remember {
        object : ViewModelStoreOwner {
            override val viewModelStore = ViewModelStore()
        }
    }
    val navigationEventOwner = remember {
        object : NavigationEventDispatcherOwner {
            override val navigationEventDispatcher = NavigationEventDispatcher()
        }
    }
    val noOpUriHandler = remember {
        object : UriHandler {
            override fun openUri(uri: String) = Unit
        }
    }

    OpenHikesTheme(darkTheme = darkTheme, dynamicColor = false) {
        CompositionLocalProvider(
            LocalViewModelStoreOwner provides viewModelStoreOwner,
            LocalNavigationEventDispatcherOwner provides navigationEventOwner,
            LocalUriHandler provides noOpUriHandler
        ) {
            OpenHikesShellContent(
                trailMapRenderer = previewRenderer,
                entryProviderInstallers = emptySet(),
                launchConfig = LaunchConfig(
                    isUiTesting = true,
                    startsWithExpandedSheet = true,
                    simulatesOffline = true
                ),
                windowSizeClass = WindowSizeClass.BREAKPOINTS_V2.computeWindowSizeClass(widthDp, heightDp),
                chromeUiState = MapChromeUiState(overlayState = MapOverlayState(mapStyleId = mapStyleId)),
                searchQueryState = searchQueryState,
                initialCameraState = MapCameraState(),
                pendingCameraCommandState = MutableStateFlow(null),
                routeHighlightState = MutableStateFlow(null),
                isRecordingActive = isRecordingActive,
                walkSession = walkSession,
                activityChrome = activityChrome,
                onSyncBackStack = {},
                onSearchQueryChange = {},
                onClearSearch = {},
                homeContent = { scope ->
                    HikeLibraryScreen(
                        uiState = HikeLibraryUiState(),
                        searchQuery = scope.searchQueryState.value,
                        showSearchHeader = scope.showsInlineSearch,
                        onSearchQueryChange = scope.onSearchQueryChange,
                        onClearSearch = scope.onClearSearch,
                        onSearchFocusChanged = scope.onSearchFocusChanged,
                        onOpenSettings = scope.onOpenSettings,
                        onImportGpxClick = {},
                        onOpenHike = scope.onOpenHike,
                        onRequestDelete = {},
                        onConfirmDelete = {},
                        onCancelDelete = {}
                    )
                }
            )
        }
    }
}

private class PreviewBlankMapRenderer : TrailMapRenderer {
    @Composable
    override fun Render(
        cameraState: MapCameraState,
        cameraCommand: MapCameraCommand?,
        overlayState: MapOverlayState,
        viewportPadding: PaddingValues,
        interactions: MapInteractionEvents,
        onCameraCommandHandled: (Long) -> Unit,
        highlightState: StateFlow<MapRouteHighlight?>,
        liveRecordingOverlayState: StateFlow<MapRouteOverlay?>,
        modifier: Modifier,
        walkCoverageOverlayState: StateFlow<MapWalkCoverageOverlay?>,
        routeEditOverlayState: StateFlow<MapRouteEditOverlay?>,
        routeEditHandlerProvider: () -> RouteEditMapInteractionHandler?,
        trailDraftOverlayState: StateFlow<MapTrailDraftOverlay?>,
        trailDraftHandlerProvider: () -> TrailDraftMapInteractionHandler?,
        trailPlacesOverlayState: StateFlow<MapTrailPlacesOverlay?>,
        trailPlacesHandlerProvider: () -> TrailPlacesMapInteractionHandler?,
        trailPhotosOverlayState: StateFlow<MapTrailPhotosOverlay?>,
        trailPhotosHandlerProvider: () -> TrailPhotosMapInteractionHandler?,
        communityOverlayState: StateFlow<MapCommunityOverlay?>,
        communityHandlerProvider: () -> CommunityMapInteractionHandler?,
        hikerPositionState: StateFlow<HikerPosition?>,
        hikerTrackingModeState: StateFlow<HikerTrackingMode>,
        cameraFocusPadding: PaddingValues,
        placeMarkerState: StateFlow<MapPlaceMarker?>,
        sheetTopProvider: () -> Float,
        walkTimeLeftState: StateFlow<MapWalkTimeLeft?>
    ) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.surfaceVariant)
        )
    }
}
