package app.openhikes.feature.map

import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.MapProviderKeys
import app.openhikes.core.model.ProEntitlement
import com.android.tools.screenshot.PreviewTest

// Map Modes for a hiker without OpenHikes Pro: its styles carry a lock and the footer says why.

@PreviewTest
@Preview(name = "Map Modes Pro Locked Light", showBackground = true, widthDp = 411, heightDp = 760)
@Composable
fun MapModesProLockedLightPreview() {
    MapModesProPreviewHost(darkTheme = false)
}

@PreviewTest
@Preview(name = "Map Modes Pro Locked Dark", showBackground = true, widthDp = 411, heightDp = 760)
@Composable
fun MapModesProLockedDarkPreview() {
    MapModesProPreviewHost(darkTheme = true)
}

@PreviewTest
@Preview(
    name = "Map Modes Pro Locked Large Font 200%",
    showBackground = true,
    widthDp = 411,
    heightDp = 891,
    fontScale = 2.0f
)
@Composable
fun MapModesProLockedLargeFontPreview() {
    MapModesProPreviewHost(darkTheme = false)
}

@Composable
private fun MapModesProPreviewHost(darkTheme: Boolean) {
    val keys = MapProviderKeys(stadiaApiKey = "preview", thunderforestApiKey = "preview")
    OpenHikesTheme(darkTheme = darkTheme, dynamicColor = false) {
        Surface {
            MapModesScreen(
                uiState = MapModesUiState(
                    styles = defaultStyleCards(keys = keys, entitlement = ProEntitlement.NOT_ENTITLED),
                    hasMissingApiKeyStyles = false,
                    hasLockedStyles = true
                ),
                onClose = {},
                onSelectStyle = {},
                onSetShowsHikingRoutes = {},
                onOpenOfflineMaps = {},
                onOpenUrl = {}
            )
        }
    }
}
