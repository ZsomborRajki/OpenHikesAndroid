package app.openhikes

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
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
import app.openhikes.core.designsystem.theme.mapSheetSurface
import app.openhikes.core.map.CommunityMapInteractionHandler
import app.openhikes.core.map.MapCameraCommand
import app.openhikes.core.map.MapCameraState
import app.openhikes.core.map.MapCommunityOverlay
import app.openhikes.core.map.MapCommunitySearchPillState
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
import app.openhikes.core.map.MapWalkTimeLeft
import app.openhikes.core.map.RouteEditMapInteractionHandler
import app.openhikes.core.map.TrailDraftMapInteractionHandler
import app.openhikes.core.map.TrailMapRenderer
import app.openhikes.core.map.TrailPhotosMapInteractionHandler
import app.openhikes.core.map.TrailPlacesMapInteractionHandler
import app.openhikes.core.model.CreationTipsAudience
import app.openhikes.core.model.FirstRunTip
import app.openhikes.core.model.FirstRunTipsState
import app.openhikes.core.model.HikerPosition
import app.openhikes.core.model.HikerTrackingMode
import app.openhikes.core.model.MapStyleId
import app.openhikes.core.ui.components.FirstRunTipCard
import app.openhikes.feature.hikes.HikeLibraryScreen
import app.openhikes.feature.hikes.HikeLibraryUiState
import app.openhikes.shell.MapChromeUiState
import app.openhikes.shell.MapCommunityChromeState
import app.openhikes.shell.MapTipChromeState
import app.openhikes.shell.OpenHikesShellContent
import com.android.tools.screenshot.PreviewTest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

@PreviewTest
@Preview(name = "First Run Tip Record Portrait Light", showBackground = true, widthDp = 411, heightDp = 891)
@Composable
fun FirstRunTipRecordPortraitLightPreview() {
    FirstRunTipShellPreviewHost(
        widthDp = 411f,
        heightDp = 891f,
        darkTheme = false,
        tipsState = FirstRunTipsState(
            isEnabled = true,
            audience = CreationTipsAudience(library = CreationTipsAudience.LibraryStatus.EMPTY)
        )
    )
}

@PreviewTest
@Preview(name = "First Run Tip Make Trail Portrait Dark", showBackground = true, widthDp = 411, heightDp = 891)
@Composable
fun FirstRunTipMakeTrailPortraitDarkPreview() {
    FirstRunTipShellPreviewHost(
        widthDp = 411f,
        heightDp = 891f,
        darkTheme = true,
        mapStyleId = MapStyleId.OPENHIKES_DARK,
        tipsState = FirstRunTipsState(
            isEnabled = true,
            retiredTips = setOf(FirstRunTip.RECORD_HIKE),
            audience = CreationTipsAudience(isNewHiker = true, library = CreationTipsAudience.LibraryStatus.HAS_HIKES)
        )
    )
}

@PreviewTest
@Preview(name = "First Run Tip Area Search Landscape", showBackground = true, widthDp = 800, heightDp = 400)
@Composable
fun FirstRunTipAreaSearchLandscapePreview() {
    FirstRunTipShellPreviewHost(
        widthDp = 800f,
        heightDp = 400f,
        darkTheme = false,
        tipsState = FirstRunTipsState(
            isEnabled = true,
            retiredTips = setOf(
                FirstRunTip.RECORD_HIKE,
                FirstRunTip.MAKE_TRAIL,
                FirstRunTip.COMMUNITY_TAB
            )
        ),
        communityChrome = MapCommunityChromeState(
            searchPill = MapCommunitySearchPillState(
                isVisible = true,
                isEnabled = true,
                isSearching = false
            )
        )
    )
}

@PreviewTest
@Preview(
    name = "First Run Tip Record Font Scale 200",
    showBackground = true,
    widthDp = 411,
    heightDp = 891,
    fontScale = 2.0f
)
@Composable
fun FirstRunTipRecordFontScale200Preview() {
    FirstRunTipShellPreviewHost(
        widthDp = 411f,
        heightDp = 891f,
        darkTheme = false,
        tipsState = FirstRunTipsState(
            isEnabled = true,
            audience = CreationTipsAudience(library = CreationTipsAudience.LibraryStatus.EMPTY)
        )
    )
}

@PreviewTest
@Preview(name = "First Run Inline Tips Sheet Light", showBackground = true, widthDp = 411, heightDp = 640)
@Composable
fun FirstRunInlineTipsSheetLightPreview() {
    OpenHikesTheme(darkTheme = false, dynamicColor = false) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.mapSheetSurface)
                .padding(16.dp)
        ) {
            FirstRunTipCard(tip = FirstRunTip.COMMUNITY_TAB, onDismiss = {})
            Spacer(modifier = Modifier.height(12.dp))
            FirstRunTipCard(tip = FirstRunTip.ADD_PLACE, onDismiss = {})
            Spacer(modifier = Modifier.height(12.dp))
            FirstRunTipCard(tip = FirstRunTip.OFFLINE_MAPS, onDismiss = {})
            Spacer(modifier = Modifier.height(12.dp))
            FirstRunTipCard(tip = FirstRunTip.MAKER_MAP_STOPS, onDismiss = {})
        }
    }
}

@Composable
private fun FirstRunTipShellPreviewHost(
    widthDp: Float,
    heightDp: Float,
    darkTheme: Boolean,
    tipsState: FirstRunTipsState,
    mapStyleId: String = MapStyleId.OPENHIKES,
    communityChrome: MapCommunityChromeState = MapCommunityChromeState()
) {
    val windowSizeClass = WindowSizeClass.BREAKPOINTS_V2.computeWindowSizeClass(widthDp, heightDp)
    val searchState = remember { mutableStateOf("") }
    val noOpUriHandler = remember {
        object : UriHandler {
            override fun openUri(uri: String) = Unit
        }
    }
    val previewViewModelStoreOwner = remember {
        object : ViewModelStoreOwner {
            override val viewModelStore: ViewModelStore = ViewModelStore()
        }
    }
    val previewNavOwner = remember {
        object : NavigationEventDispatcherOwner {
            override val navigationEventDispatcher: NavigationEventDispatcher = NavigationEventDispatcher()
        }
    }
    val tipsFlow = remember(tipsState) { MutableStateFlow(tipsState) }
    OpenHikesTheme(darkTheme = darkTheme, dynamicColor = false) {
        CompositionLocalProvider(
            LocalUriHandler provides noOpUriHandler,
            LocalViewModelStoreOwner provides previewViewModelStoreOwner,
            LocalNavigationEventDispatcherOwner provides previewNavOwner
        ) {
            OpenHikesShellContent(
                trailMapRenderer = TipScreenshotPreviewMapRenderer,
                entryProviderInstallers = emptySet(),
                launchConfig = LaunchConfig(isUiTesting = true, startsWithExpandedSheet = true),
                windowSizeClass = windowSizeClass,
                chromeUiState = MapChromeUiState(overlayState = MapOverlayState(mapStyleId = mapStyleId)),
                searchQueryState = searchState,
                initialCameraState = MapCameraState(),
                pendingCameraCommandState = MutableStateFlow(null),
                routeHighlightState = MutableStateFlow(null),
                communityChrome = communityChrome,
                tipChrome = MapTipChromeState(tipsStateFlow = tipsFlow),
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

private object TipScreenshotPreviewMapRenderer : TrailMapRenderer {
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
        walkTimeLeftState: StateFlow<MapWalkTimeLeft?>,
        isMapCovered: () -> Boolean
    ) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.surfaceVariant)
        )
    }
}
