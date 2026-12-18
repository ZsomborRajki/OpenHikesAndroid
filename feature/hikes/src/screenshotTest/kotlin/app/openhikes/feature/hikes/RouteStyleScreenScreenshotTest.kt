package app.openhikes.feature.hikes

import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.MapChrome
import app.openhikes.core.model.RouteBorder
import app.openhikes.core.model.RouteLinePattern
import app.openhikes.core.model.RouteTint
import com.android.tools.screenshot.PreviewTest

@PreviewTest
@Preview(name = "Route Style Light", showBackground = true, widthDp = 411, heightDp = 720)
@Composable
fun RouteStyleLightPreview() {
    RouteStylePreviewSurface(darkTheme = false)
}

@PreviewTest
@Preview(name = "Route Style Dark", showBackground = true, widthDp = 411, heightDp = 720)
@Composable
fun RouteStyleDarkPreview() {
    RouteStylePreviewSurface(darkTheme = true)
}

@PreviewTest
@Preview(
    name = "Route Style Large Font 200%",
    showBackground = true,
    widthDp = 411,
    heightDp = 720,
    fontScale = 2.0f
)
@Composable
fun RouteStyleLargeFontPreview() {
    RouteStylePreviewSurface(darkTheme = false)
}

// At 200% in a side panel the border's caption cannot stand beside its label, so it goes under it.
@PreviewTest
@Preview(
    name = "Route Style Side Panel Large Font 200%",
    showBackground = true,
    widthDp = 242,
    heightDp = 720,
    fontScale = 2.0f
)
@Composable
fun RouteStyleSidePanelLargeFontPreview() {
    RouteStylePreviewSurface(darkTheme = false, borderHex = RouteBorder.NONE_HEX)
}

// No border picked, over OpenHikes Dark with the phone light: the swatches stand on the dark map's
// land, outlined in the white that map draws, and the map default swatch is the one selected.
@PreviewTest
@Preview(name = "Route Style Dark Map Light Phone", showBackground = true, widthDp = 411, heightDp = 720)
@Composable
fun RouteStyleDarkMapPreview() {
    RouteStylePreviewSurface(darkTheme = false, mapChrome = MapChrome.DARK, borderHex = RouteBorder.NONE_HEX)
}

@Composable
private fun RouteStylePreviewSurface(
    darkTheme: Boolean,
    mapChrome: MapChrome = MapChrome.LIGHT,
    borderHex: String = RouteBorder.BLACK_HEX
) {
    OpenHikesTheme(darkTheme = darkTheme, dynamicColor = false) {
        Surface {
            RouteStyleScreen(
                uiState = RouteStyleUiState(
                    hikeId = HikeId("preview-thumsee"),
                    title = "Thumsee Loop",
                    tintHex = RouteTint.DEFAULT_HEX,
                    borderHex = borderHex,
                    widthDp = 4.0,
                    linePattern = RouteLinePattern.DIRECTIONAL,
                    mapChrome = mapChrome,
                    isLoaded = true
                ),
                onBack = {},
                onTintSelected = {},
                onBorderSelected = {},
                onWidthChanged = {},
                onPatternSelected = {}
            )
        }
    }
}
