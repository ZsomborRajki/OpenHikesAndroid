package app.openhikes

import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.tooling.preview.Preview
import androidx.window.core.layout.WindowSizeClass
import androidx.window.core.layout.computeWindowSizeClass
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.map.MapCameraState
import app.openhikes.core.map.MapOverlayState
import app.openhikes.core.model.MapStyleId
import app.openhikes.feature.hikes.HikeLibraryScreen
import app.openhikes.feature.hikes.HikeLibraryUiState
import app.openhikes.shell.MapChromeUiState
import app.openhikes.shell.OpenHikesShellContent
import com.android.tools.screenshot.PreviewTest
import kotlinx.coroutines.flow.MutableStateFlow

@PreviewTest
@Preview(name = "Shell Compact Portrait", showBackground = true, widthDp = 411, heightDp = 891)
@Composable
fun ShellCompactPortraitPreview() {
    ShellPreviewHost(widthDp = 411f, heightDp = 891f, darkTheme = false)
}

@PreviewTest
@Preview(name = "Shell Landscape Phone", showBackground = true, widthDp = 800, heightDp = 400)
@Composable
fun ShellLandscapePhonePreview() {
    ShellPreviewHost(widthDp = 800f, heightDp = 400f, darkTheme = false)
}

@PreviewTest
@Preview(name = "Shell Expanded Tablet Dark", showBackground = true, widthDp = 1024, heightDp = 768)
@Composable
fun ShellExpandedTabletDarkPreview() {
    ShellPreviewHost(
        widthDp = 1024f,
        heightDp = 768f,
        darkTheme = true,
        mapStyleId = MapStyleId.OPENHIKES_DARK
    )
}

@PreviewTest
@Preview(name = "Shell Light Phone Dark Terrain Map", showBackground = true, widthDp = 411, heightDp = 891)
@Composable
fun ShellLightPhoneTerrainDarkPreview() {
    ShellPreviewHost(
        widthDp = 411f,
        heightDp = 891f,
        darkTheme = false,
        mapStyleId = MapStyleId.OPENHIKES_TERRAIN_DARK
    )
}

@Composable
private fun ShellPreviewHost(
    widthDp: Float,
    heightDp: Float,
    darkTheme: Boolean,
    mapStyleId: String = MapStyleId.OPENHIKES
) {
    val previewRenderer = remember { PreviewBlankMapRenderer() }
    val searchQueryState = remember { mutableStateOf("") }

    OpenHikesTheme(darkTheme = darkTheme, dynamicColor = false) {
        ShellPreviewOwners {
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
