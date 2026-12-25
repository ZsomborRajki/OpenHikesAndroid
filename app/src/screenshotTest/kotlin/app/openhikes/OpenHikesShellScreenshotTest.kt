package app.openhikes

import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.tooling.preview.Preview
import androidx.window.core.layout.WindowSizeClass
import androidx.window.core.layout.computeWindowSizeClass
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.data.CommunityScenarios
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.map.MapCameraState
import app.openhikes.core.map.MapOverlayState
import app.openhikes.core.model.MapStyleId
import app.openhikes.shell.MapCameraChromeState
import app.openhikes.shell.MapChromeUiState
import app.openhikes.shell.OpenHikesShellContent
import app.openhikes.shell.ShellMapState
import com.android.tools.screenshot.PreviewTest
import kotlinx.coroutines.flow.MutableStateFlow

@PreviewTest
@Preview(name = "Shell Compact Portrait", showBackground = true, widthDp = 411, heightDp = 891)
@Composable
fun ShellCompactPortraitPreview() {
    ShellPreviewHost(widthDp = 411f, heightDp = 891f, darkTheme = false)
}

@PreviewTest
@Preview(name = "Shell Home Peek", showBackground = true, widthDp = 360, heightDp = 880)
@Composable
fun ShellHomePeekPreview() {
    ShellPreviewHost(widthDp = 360f, heightDp = 880f, darkTheme = false, startsRaised = false)
}

@PreviewTest
@Preview(name = "Shell Home Dark Compass", showBackground = true, widthDp = 360, heightDp = 880)
@Composable
fun ShellHomeDarkCompassPreview() {
    ShellPreviewHost(
        widthDp = 360f,
        heightDp = 880f,
        darkTheme = true,
        mapStyleId = MapStyleId.OPENHIKES_DARK,
        camera = MapCameraState(bearing = 10.0)
    )
}

@PreviewTest
@Preview(name = "Shell Compact Dark Large Text", showBackground = true, widthDp = 360, heightDp = 880, fontScale = 2f)
@Composable
fun ShellCompactDarkLargeTextPreview() {
    ShellPreviewHost(widthDp = 360f, heightDp = 880f, darkTheme = true, mapStyleId = MapStyleId.OPENHIKES_DARK)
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
    mapStyleId: String = MapStyleId.OPENHIKES,
    startsRaised: Boolean = true,
    camera: MapCameraState = MapCameraState()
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
                    startsWithExpandedSheet = startsRaised,
                    communityScenarioName = CommunityScenarios.CURATED,
                    simulatesOffline = true
                ),
                windowSizeClass = WindowSizeClass.BREAKPOINTS_V2.computeWindowSizeClass(widthDp, heightDp),
                chromeUiState = ShellMapState(
                    rememberUpdatedState(MapChromeUiState(overlayState = MapOverlayState(mapStyleId = mapStyleId)))
                ),
                searchQueryState = searchQueryState,
                initialCameraState = camera,
                cameraChrome = MapCameraChromeState(
                    isRotatedFlow = MutableStateFlow(camera.isRotatedOrTilted),
                    bearingFlow = MutableStateFlow(camera.bearing)
                ),
                pendingCameraCommandState = MutableStateFlow(null),
                routeHighlightState = MutableStateFlow(null),
                onSyncBackStack = {},
                onSearchQueryChange = {},
                onClearSearch = {},
                homeContent = { scope -> PreviewHomeContent(scope) }
            )
        }
    }
}
