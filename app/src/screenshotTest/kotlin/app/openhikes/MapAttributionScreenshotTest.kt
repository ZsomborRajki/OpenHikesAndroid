package app.openhikes

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.location.RecordingSessionState
import app.openhikes.core.map.MapOverlayState
import app.openhikes.core.model.MapAttribution
import app.openhikes.core.model.MapStyleId
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingStatsSnapshot
import app.openhikes.shell.MapActivityChromeState
import app.openhikes.shell.MapAttributionDialog
import app.openhikes.shell.MapFloatingControls
import app.openhikes.shell.SheetDetent
import app.openhikes.shell.ShellLayout
import com.android.tools.screenshot.PreviewTest
import kotlinx.coroutines.flow.MutableStateFlow

@PreviewTest
@Preview(
    name = "Credits Terrain Hiking Routes Landscape Font Scale 200",
    showBackground = true,
    widthDp = 800,
    heightDp = 400,
    fontScale = 2.0f
)
@Composable
fun CreditsTerrainLandscapeFontScale200Preview() {
    CreditsDialogPreviewHost(
        attribution = MapAttribution.forOpenHikesTerrain(showsHikingRoutes = true),
        darkTheme = false
    )
}

@PreviewTest
@Preview(
    name = "Credits Provider Narrow Split Font Scale 200 Dark",
    showBackground = true,
    widthDp = 360,
    heightDp = 400,
    fontScale = 2.0f
)
@Composable
fun CreditsProviderNarrowSplitFontScale200DarkPreview() {
    CreditsDialogPreviewHost(
        attribution = MapAttribution.forStamenTerrain(showsHikingRoutes = true),
        darkTheme = true
    )
}

@PreviewTest
@Preview(
    name = "Compact Credit Beside Side Panel Recording Font Scale 200",
    showBackground = true,
    widthDp = 800,
    heightDp = 400,
    fontScale = 2.0f
)
@Composable
fun CompactCreditSidePanelRecordingFontScale200Preview() {
    CompactCreditPreviewHost(layoutDirection = LayoutDirection.Ltr)
}

@PreviewTest
@Preview(
    name = "Compact Credit Beside Side Panel Recording Font Scale 200 Right To Left",
    showBackground = true,
    widthDp = 800,
    heightDp = 400,
    fontScale = 2.0f
)
@Composable
fun CompactCreditSidePanelRecordingFontScale200RtlPreview() {
    CompactCreditPreviewHost(layoutDirection = LayoutDirection.Rtl)
}

@Composable
private fun CreditsDialogPreviewHost(attribution: MapAttribution, darkTheme: Boolean) {
    OpenHikesTheme(darkTheme = darkTheme, dynamicColor = false) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.surfaceVariant)
        ) {
            MapAttributionDialog(attribution = attribution, onDismiss = {}, onOpenUrl = {})
        }
    }
}

@Composable
private fun CompactCreditPreviewHost(layoutDirection: LayoutDirection) {
    CompositionLocalProvider(LocalLayoutDirection provides layoutDirection) {
        OpenHikesTheme(darkTheme = false, dynamicColor = false) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.surfaceVariant)
            ) {
                MapFloatingControls(
                    shellLayout = ShellLayout.SIDE_PANEL,
                    sheetDetent = SheetDetent.PEEK,
                    sheetTopOffsetProvider = { 0f },
                    sidePanelEdge = 360.dp,
                    overlayState = MapOverlayState(mapStyleId = MapStyleId.OPENHIKES_TERRAIN),
                    showAttributionDialog = false,
                    onOpenMapModes = {},
                    onOpenAttributionDialog = {},
                    onDismissAttributionDialog = {},
                    onOpenUrl = {},
                    isRecordingActive = true,
                    activityChrome = MapActivityChromeState(
                        recordingSessionFlow = MutableStateFlow(
                            RecordingSessionState(
                                phase = RecordingPhase.RECORDING,
                                sessionId = "rec-preview",
                                sessionStartedAtEpochMillis = 1_781_510_400_000L
                            )
                        ),
                        recordingStatsFlow = MutableStateFlow(
                            RecordingStatsSnapshot(distanceMeters = 5_100.0, pointCount = 80)
                        ),
                        recordingElapsedSecondsProvider = { 4_380.0 }
                    )
                )
            }
        }
    }
}
