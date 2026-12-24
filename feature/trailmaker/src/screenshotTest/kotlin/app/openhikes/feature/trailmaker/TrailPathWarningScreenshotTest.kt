package app.openhikes.feature.trailmaker

import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.TrailLegGap
import app.openhikes.core.model.TrailLegOutage
import app.openhikes.core.model.TrailLegSnap
import com.android.tools.screenshot.PreviewTest

@PreviewTest
@Preview(name = "Trail Path Warning Light Offline", showBackground = true, widthDp = 411, heightDp = 640)
@Composable
fun TrailPathWarningLightOfflinePreview() {
    TrailPathWarningPreviewHost(darkTheme = false, snap = TrailLegSnap.Refused(TrailLegOutage.OFFLINE))
}

@PreviewTest
@Preview(name = "Trail Path Warning Dark No Path", showBackground = true, widthDp = 411, heightDp = 640)
@Composable
fun TrailPathWarningDarkNoPathPreview() {
    TrailPathWarningPreviewHost(darkTheme = true, snap = TrailLegSnap.Unmapped(TrailLegGap.NO_PATH_BETWEEN))
}

@PreviewTest
@Preview(
    name = "Trail Path Warning Low Window 200%",
    showBackground = true,
    widthDp = 800,
    heightDp = 400,
    fontScale = 2.0f
)
@Composable
fun TrailPathWarningLowWindowLargeFontPreview() {
    TrailPathWarningPreviewHost(darkTheme = false, snap = TrailLegSnap.Refused(TrailLegOutage.OFFLINE))
}

@Composable
private fun TrailPathWarningPreviewHost(darkTheme: Boolean, snap: TrailLegSnap) {
    OpenHikesTheme(darkTheme = darkTheme, dynamicColor = false) {
        Surface {
            TrailMakerScreen(
                uiState = TrailMakerUiState(savePathWarning = snap),
                onBack = {},
                onCloseRequested = {},
                onDiscardTrail = {},
                onKeepForLater = {},
                onConfirmSave = {},
                onRetryClose = {},
                onSharePlace = { _, _ -> },
                onAction = {}
            )
        }
    }
}
