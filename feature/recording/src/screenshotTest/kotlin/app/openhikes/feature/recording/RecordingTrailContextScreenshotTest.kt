package app.openhikes.feature.recording

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.tooling.preview.Preview
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.location.RecordingSessionState
import app.openhikes.core.model.RecordingEnergyProfile
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingStatsSnapshot
import app.openhikes.core.model.RecordingTrailContext
import app.openhikes.core.model.TrailDifficulty
import app.openhikes.core.model.TrailSurface
import com.android.tools.screenshot.PreviewTest
import kotlinx.coroutines.flow.MutableStateFlow

@PreviewTest
@Preview(name = "Recording Trail Context Light", showBackground = true, widthDp = 411, heightDp = 700)
@Composable
fun RecordingTrailContextLightPreview() {
    TrailContextPreviewHost(
        darkTheme = false,
        stats = RecordingStatsSnapshot(
            distanceMeters = 2_650.0,
            recordedDurationSeconds = 2_140.0,
            movingSeconds = 2_010.0,
            elevationGainMeters = 192.0,
            averageSpeedMps = 1.31,
            recentSpeedMps = 1.42,
            horizontalAccuracyMeters = 4.0,
            pointCount = 86,
            currentTrail = RecordingTrailContext(
                name = "Thumsee Ridge Path",
                surface = TrailSurface.GRAVEL,
                difficulty = TrailDifficulty.MOUNTAIN_HIKING
            )
        )
    )
}

@PreviewTest
@Preview(name = "Recording Trail Context Stale Dark", showBackground = true, widthDp = 411, heightDp = 700)
@Composable
fun RecordingTrailContextStaleDarkPreview() {
    TrailContextPreviewHost(
        darkTheme = true,
        stats = RecordingStatsSnapshot(
            distanceMeters = 2_650.0,
            recordedDurationSeconds = 2_140.0,
            movingSeconds = 2_010.0,
            elevationGainMeters = 192.0,
            horizontalAccuracyMeters = 9.0,
            pointCount = 86,
            currentTrail = RecordingTrailContext(
                name = "Thumsee Ridge Path",
                surface = TrailSurface.GROUND,
                difficulty = TrailDifficulty.HIKING
            ),
            isCurrentTrailStale = true
        )
    )
}

@Composable
private fun TrailContextPreviewHost(darkTheme: Boolean, stats: RecordingStatsSnapshot) {
    val statsFlow = remember(stats) { MutableStateFlow(stats) }
    OpenHikesTheme(darkTheme = darkTheme, dynamicColor = false) {
        Surface(color = MaterialTheme.colorScheme.surface) {
            RecordingScreen(
                uiState = RecordingUiState(
                    session = RecordingSessionState(
                        phase = RecordingPhase.RECORDING,
                        sessionId = "shot-trail-context",
                        energyProfile = RecordingEnergyProfile.Precise
                    )
                ),
                statsFlow = statsFlow,
                elapsedSecondsProvider = { stats.recordedDurationSeconds },
                onBack = {},
                onAction = {}
            )
        }
    }
}
