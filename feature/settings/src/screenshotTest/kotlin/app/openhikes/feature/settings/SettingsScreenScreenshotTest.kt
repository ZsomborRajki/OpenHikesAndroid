package app.openhikes.feature.settings

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.designsystem.theme.mapSheetSurface
import app.openhikes.core.ui.navigation.SettingsCategory
import com.android.tools.screenshot.PreviewTest

@PreviewTest
@Preview(name = "Settings Light", showBackground = true, widthDp = 411, heightDp = 891)
@Composable
fun SettingsScreenLightPreview() {
    SettingsPreviewSurface(darkTheme = false)
}

@PreviewTest
@Preview(name = "Settings Dark", showBackground = true, widthDp = 411, heightDp = 891)
@Composable
fun SettingsScreenDarkPreview() {
    SettingsPreviewSurface(darkTheme = true)
}

@PreviewTest
@Preview(name = "Settings Large Font 200%", showBackground = true, widthDp = 411, heightDp = 891, fontScale = 2.0f)
@Composable
fun SettingsScreenLargeFontPreview() {
    SettingsPreviewSurface(darkTheme = false)
}

@PreviewTest
@Preview(name = "Settings Narrow Panel", showBackground = true, widthDp = 320, heightDp = 336)
@Composable
fun SettingsNarrowPanelPreview() {
    SettingsPreviewSurface(darkTheme = true)
}

@PreviewTest
@Preview(name = "Hiking", showBackground = true, widthDp = 411, heightDp = 740)
@Composable
fun HikingSettingsPreview() {
    SettingsPreviewSurface(darkTheme = false, category = SettingsCategory.HIKING)
}

@PreviewTest
@Preview(name = "Hiking Large Font", showBackground = true, widthDp = 336, heightDp = 740, fontScale = 2f)
@Composable
fun HikingSettingsLargeFontPreview() {
    SettingsPreviewSurface(darkTheme = true, category = SettingsCategory.HIKING)
}

@PreviewTest
@Preview(name = "Notifications and Tracking", showBackground = true, widthDp = 411, heightDp = 740)
@Composable
fun NotificationSettingsPreview() {
    SettingsPreviewSurface(darkTheme = false, category = SettingsCategory.NOTIFICATIONS)
}

@PreviewTest
@Preview(name = "Health and Photos", showBackground = true, widthDp = 360, heightDp = 740)
@Composable
fun HealthAndPhotosSettingsPreview() {
    SettingsPreviewSurface(darkTheme = true, category = SettingsCategory.HEALTH_PHOTOS)
}

@PreviewTest
@Preview(name = "About", showBackground = true, widthDp = 360, heightDp = 660)
@Composable
fun AboutSettingsPreview() {
    SettingsPreviewSurface(darkTheme = false, category = SettingsCategory.ABOUT)
}

@Composable
private fun SettingsPreviewSurface(darkTheme: Boolean, category: SettingsCategory? = null) {
    OpenHikesTheme(darkTheme = darkTheme, dynamicColor = false) {
        Surface(color = MaterialTheme.colorScheme.mapSheetSurface) {
            val state = SettingsUiState(
                appVersion = "0.1.0 (1)",
                offlineInstalledBytes = if (darkTheme) 2_410_000_000L else 0L,
                isLoaded = true,
                motionSensors = MotionSensorsSetting(isSupported = true, isGranted = false)
            )
            if (category == null) {
                SettingsScreen(
                    uiState = state,
                    onClose = {},
                    onOpenCategory = {},
                    onOpenOfflineMaps = {}
                )
            } else {
                SettingsCategoryScreen(
                    category = category,
                    uiState = state,
                    onBack = {},
                    onAutoPauseChange = {},
                    onHikeRemindersChange = {},
                    onLiveUpdatesChange = {},
                    onKeepScreenAwakeChange = {},
                    onSavePhotosToLibraryChange = {},
                    onOpenUrl = {}
                )
            }
        }
    }
}
