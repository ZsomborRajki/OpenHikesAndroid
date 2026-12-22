package app.openhikes.feature.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.BackgroundTrailTrackingStatus
import com.android.tools.screenshot.PreviewTest

@PreviewTest
@Preview(name = "Background Tracking Needs Access Light", showBackground = true, widthDp = 411)
@Composable
fun SettingsBackgroundTrackingNeedsAccessPreview() {
    BackgroundTrackingPreviewSurface(
        darkTheme = false,
        setting = BackgroundTrackingSetting(status = BackgroundTrailTrackingStatus.NEEDS_LOCATION_ALL_THE_TIME)
    )
}

@PreviewTest
@Preview(name = "Background Tracking Watching Dark", showBackground = true, widthDp = 411)
@Composable
fun SettingsBackgroundTrackingWatchingDarkPreview() {
    BackgroundTrackingPreviewSurface(
        darkTheme = true,
        setting = BackgroundTrackingSetting(
            status = BackgroundTrailTrackingStatus.WATCHING,
            watchedTrailTitle = "Seealpsee Loop"
        )
    )
}

@PreviewTest
@Preview(
    name = "Background Tracking Approximate Large Font 200%",
    showBackground = true,
    widthDp = 411,
    fontScale = 2.0f
)
@Composable
fun SettingsBackgroundTrackingApproximateLargeFontPreview() {
    BackgroundTrackingPreviewSurface(
        darkTheme = false,
        setting = BackgroundTrackingSetting(status = BackgroundTrailTrackingStatus.NEEDS_PRECISE_LOCATION)
    )
}

@PreviewTest
@Preview(name = "Background Tracking Needs Notifications Dark", showBackground = true, widthDp = 411)
@Composable
fun SettingsBackgroundTrackingNeedsNotificationsDarkPreview() {
    BackgroundTrackingPreviewSurface(
        darkTheme = true,
        setting = BackgroundTrackingSetting(status = BackgroundTrailTrackingStatus.NEEDS_NOTIFICATIONS)
    )
}

@PreviewTest
@Preview(name = "Notifications Off Large Font 200%", showBackground = true, widthDp = 411, fontScale = 2.0f)
@Composable
fun SettingsNotificationsOffLargeFontPreview() {
    OpenHikesTheme(darkTheme = false, dynamicColor = false) {
        Surface {
            NotificationsOffWarning(onOpenNotificationSettings = {})
        }
    }
}

@Composable
private fun BackgroundTrackingPreviewSurface(darkTheme: Boolean, setting: BackgroundTrackingSetting) {
    OpenHikesTheme(darkTheme = darkTheme, dynamicColor = false) {
        Surface {
            Column {
                BackgroundTrailTrackingRows(
                    isOn = true,
                    setting = setting,
                    onCheckedChange = {},
                    onOpenAppSettings = {}
                )
            }
        }
    }
}
