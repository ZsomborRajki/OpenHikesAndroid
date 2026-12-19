package app.openhikes.feature.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import com.android.tools.screenshot.PreviewTest

@PreviewTest
@Preview(name = "OpenHikes Pro Light", showBackground = true, widthDp = 411)
@Composable
fun SettingsProNotSubscribedPreview() {
    ProSectionPreviewSurface(darkTheme = false, isSubscribed = false)
}

@PreviewTest
@Preview(name = "OpenHikes Pro Subscribed Dark", showBackground = true, widthDp = 411)
@Composable
fun SettingsProSubscribedDarkPreview() {
    ProSectionPreviewSurface(darkTheme = true, isSubscribed = true)
}

@PreviewTest
@Preview(name = "OpenHikes Pro Subscribed Large Font 200%", showBackground = true, widthDp = 411, fontScale = 2.0f)
@Composable
fun SettingsProSubscribedLargeFontPreview() {
    ProSectionPreviewSurface(darkTheme = false, isSubscribed = true)
}

@Composable
private fun ProSectionPreviewSurface(darkTheme: Boolean, isSubscribed: Boolean) {
    OpenHikesTheme(darkTheme = darkTheme, dynamicColor = false) {
        Surface {
            Box(modifier = Modifier.padding(16.dp)) {
                SettingsProSection(isSubscribed = isSubscribed, onOpenPro = {})
            }
        }
    }
}
