package app.openhikes

import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.tooling.preview.Preview
import androidx.window.core.layout.WindowSizeClass
import androidx.window.core.layout.computeWindowSizeClass
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.location.RecordingSessionState
import app.openhikes.core.location.TrailWalkSessionState
import app.openhikes.core.map.MapCameraState
import app.openhikes.core.map.MapOverlayState
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.MapStyleId
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingStatsSnapshot
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.shell.MapActivityChromeState
import app.openhikes.shell.MapChromeUiState
import app.openhikes.shell.OpenHikesShellContent
import app.openhikes.shell.ShellMapState
import com.android.tools.screenshot.PreviewTest
import kotlinx.coroutines.flow.MutableStateFlow

@PreviewTest
@Preview(name = "Capsule Recording Portrait Light", showBackground = true, widthDp = 411, heightDp = 891)
@Composable
fun CapsuleRecordingPortraitLightPreview() {
    CapsuleShellPreviewHost(
        widthDp = 411f,
        heightDp = 891f,
        darkTheme = false,
        isRecordingActive = true,
        activityChrome = MapActivityChromeState(
            recordingSessionFlow = MutableStateFlow(
                RecordingSessionState(
                    phase = RecordingPhase.RECORDING,
                    sessionId = "rec-preview",
                    sessionStartedAtEpochMillis = 1_781_510_400_000L
                )
            ),
            recordingStatsFlow = MutableStateFlow(RecordingStatsSnapshot(distanceMeters = 3_420.0, pointCount = 42)),
            recordingElapsedSecondsProvider = { 2_520.0 }
        )
    )
}

@PreviewTest
@Preview(name = "Capsule Paused Recording Dark", showBackground = true, widthDp = 411, heightDp = 891)
@Composable
fun CapsulePausedRecordingDarkPreview() {
    CapsuleShellPreviewHost(
        widthDp = 411f,
        heightDp = 891f,
        darkTheme = true,
        mapStyleId = MapStyleId.OPENHIKES_DARK,
        isRecordingActive = true,
        activityChrome = MapActivityChromeState(
            recordingSessionFlow = MutableStateFlow(
                RecordingSessionState(
                    phase = RecordingPhase.PAUSED,
                    sessionId = "rec-preview",
                    sessionStartedAtEpochMillis = 1_781_510_400_000L
                )
            ),
            recordingStatsFlow = MutableStateFlow(RecordingStatsSnapshot(distanceMeters = 5_100.0, pointCount = 80)),
            recordingElapsedSecondsProvider = { 4_380.0 }
        )
    )
}

@PreviewTest
@Preview(name = "Capsule Walk Landscape Side Panel", showBackground = true, widthDp = 800, heightDp = 400)
@Composable
fun CapsuleWalkLandscapeSidePanelPreview() {
    val walkSession = TrailWalkSessionState(
        walkedHikeId = HikeId("thumsee"),
        walkedHikeTitle = "Thumsee Loop",
        phase = TrailWalkPhase.FOLLOWING,
        walkStartedAtEpochMillis = 1_781_510_400_000L,
        isLocationConfirmed = true,
        isJunctionWarningsOffered = true
    )
    CapsuleShellPreviewHost(
        widthDp = 800f,
        heightDp = 400f,
        darkTheme = false,
        walkSession = walkSession,
        activityChrome = MapActivityChromeState(
            walkSession = walkSession,
            walkActiveSecondsProvider = { 1_860.0 }
        )
    )
}

@PreviewTest
@Preview(name = "Paused Walk Junction Warnings On Dark", showBackground = true, widthDp = 411, heightDp = 891)
@Composable
fun PausedWalkJunctionWarningsOnDarkPreview() {
    val walkSession = TrailWalkSessionState(
        walkedHikeId = HikeId("thumsee"),
        walkedHikeTitle = "Thumsee Loop",
        phase = TrailWalkPhase.PAUSED,
        walkStartedAtEpochMillis = 1_781_510_400_000L,
        isJunctionWarningsOffered = true,
        isJunctionWarningsEnabled = true
    )
    CapsuleShellPreviewHost(
        widthDp = 411f,
        heightDp = 891f,
        darkTheme = true,
        mapStyleId = MapStyleId.OPENHIKES_DARK,
        walkSession = walkSession,
        activityChrome = MapActivityChromeState(
            walkSession = walkSession,
            walkActiveSecondsProvider = { 1_860.0 }
        )
    )
}

@PreviewTest
@Preview(
    name = "Capsule Recording Font Scale 200",
    showBackground = true,
    widthDp = 411,
    heightDp = 891,
    fontScale = 2.0f
)
@Composable
fun CapsuleRecordingFontScale200Preview() {
    CapsuleShellPreviewHost(
        widthDp = 411f,
        heightDp = 891f,
        darkTheme = false,
        isRecordingActive = true,
        activityChrome = MapActivityChromeState(
            recordingSessionFlow = MutableStateFlow(
                RecordingSessionState(
                    phase = RecordingPhase.PAUSED,
                    sessionId = "rec-preview",
                    sessionStartedAtEpochMillis = 1_781_510_400_000L,
                    isAutoPaused = true
                )
            ),
            recordingStatsFlow = MutableStateFlow(RecordingStatsSnapshot(distanceMeters = 12_450.0, pointCount = 190)),
            recordingElapsedSecondsProvider = { 11_700.0 }
        )
    )
}

@PreviewTest
@Preview(name = "Capsule Saving Status Only Terrain Dark", showBackground = true, widthDp = 411, heightDp = 891)
@Composable
fun CapsuleSavingStatusOnlyTerrainDarkPreview() {
    CapsuleShellPreviewHost(
        widthDp = 411f,
        heightDp = 891f,
        darkTheme = false,
        mapStyleId = MapStyleId.OPENHIKES_TERRAIN_DARK,
        isRecordingActive = true,
        activityChrome = MapActivityChromeState(
            recordingSessionFlow = MutableStateFlow(
                RecordingSessionState(
                    phase = RecordingPhase.SAVING,
                    sessionId = "rec-preview",
                    sessionStartedAtEpochMillis = 1_781_510_400_000L
                )
            ),
            recordingStatsFlow = MutableStateFlow(RecordingStatsSnapshot(distanceMeters = 6_800.0, pointCount = 95)),
            recordingElapsedSecondsProvider = { 5_400.0 }
        )
    )
}

@Composable
private fun CapsuleShellPreviewHost(
    widthDp: Float,
    heightDp: Float,
    darkTheme: Boolean,
    mapStyleId: String = MapStyleId.OPENHIKES,
    isRecordingActive: Boolean = false,
    walkSession: TrailWalkSessionState = TrailWalkSessionState(),
    activityChrome: MapActivityChromeState = MapActivityChromeState()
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
                chromeUiState = ShellMapState(
                    rememberUpdatedState(MapChromeUiState(overlayState = MapOverlayState(mapStyleId = mapStyleId)))
                ),
                searchQueryState = searchQueryState,
                initialCameraState = MapCameraState(),
                pendingCameraCommandState = MutableStateFlow(null),
                routeHighlightState = MutableStateFlow(null),
                isRecordingActive = isRecordingActive,
                walkSession = walkSession,
                activityChrome = activityChrome,
                onSyncBackStack = {},
                onSearchQueryChange = {},
                onClearSearch = {},
                homeContent = { scope -> PreviewHomeContent(scope) }
            )
        }
    }
}
