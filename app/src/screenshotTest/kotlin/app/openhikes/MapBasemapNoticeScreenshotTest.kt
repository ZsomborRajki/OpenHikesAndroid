package app.openhikes

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.location.RecordingSessionState
import app.openhikes.core.map.MapOverlayState
import app.openhikes.core.model.MapAttribution
import app.openhikes.core.model.MapBasemapNotice
import app.openhikes.core.model.MapStyleId
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingStatsSnapshot
import app.openhikes.shell.MapActivityChromeState
import app.openhikes.shell.MapBasemapChromeState
import app.openhikes.shell.MapFloatingControls
import app.openhikes.shell.SheetDetent
import app.openhikes.shell.ShellLayout
import com.android.tools.screenshot.PreviewTest
import kotlinx.coroutines.flow.MutableStateFlow

@PreviewTest
@Preview(name = "Offer Downloaded Map Compact Recording", showBackground = true, widthDp = 411, heightDp = 891)
@Composable
fun OfferDownloadedMapCompactRecordingPreview() {
    BasemapNoticePreviewHost(
        shellLayout = ShellLayout.BOTTOM_SHEET,
        notice = MapBasemapNotice.OfferDownloadedMap(MapStyleId.OPENFREEMAP),
        styleId = MapStyleId.OPENFREEMAP,
        darkTheme = false
    )
}

@PreviewTest
@Preview(
    name = "Downloads Unreadable Side Panel Font Scale 200 Dark",
    showBackground = true,
    widthDp = 800,
    heightDp = 400,
    fontScale = 2.0f
)
@Composable
fun DownloadsUnreadableSidePanelFontScale200DarkPreview() {
    BasemapNoticePreviewHost(
        shellLayout = ShellLayout.SIDE_PANEL,
        notice = MapBasemapNotice.DownloadsUnreadable,
        styleId = MapStyleId.OPENHIKES,
        darkTheme = true
    )
}

@PreviewTest
@Preview(
    name = "Tiles Refused Compact Font Scale 200",
    showBackground = true,
    widthDp = 411,
    heightDp = 891,
    fontScale = 2.0f
)
@Composable
fun TilesRefusedCompactFontScale200Preview() {
    BasemapNoticePreviewHost(
        shellLayout = ShellLayout.BOTTOM_SHEET,
        notice = MapBasemapNotice.TilesRefused(MapStyleId.OSM_RASTER),
        styleId = MapStyleId.OSM_RASTER,
        darkTheme = false
    )
}

@Composable
private fun BasemapNoticePreviewHost(
    shellLayout: ShellLayout,
    notice: MapBasemapNotice,
    styleId: String,
    darkTheme: Boolean
) {
    OpenHikesTheme(darkTheme = darkTheme, dynamicColor = false) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.surfaceVariant)
        ) {
            MapFloatingControls(
                shellLayout = shellLayout,
                sheetDetent = SheetDetent.PEEK,
                sheetTopOffsetProvider = { 1_500f },
                sidePanelEdge = 360.dp,
                overlayState = MapOverlayState(
                    mapStyleId = styleId,
                    attribution = MapAttribution.forStyle(styleId, showsHikingRoutes = true)
                ),
                showAttributionDialog = false,
                onOpenMapModes = {},
                onOpenAttributionDialog = {},
                onDismissAttributionDialog = {},
                onOpenUrl = {},
                isRecordingActive = true,
                basemapChrome = MapBasemapChromeState(noticeFlow = MutableStateFlow(notice)),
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
