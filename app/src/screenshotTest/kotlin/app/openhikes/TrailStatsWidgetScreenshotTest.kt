package app.openhikes

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.TrailWidgetEntry
import app.openhikes.widget.TrailStatsGlanceWidget
import app.openhikes.widget.TrailStatsPreviewCard
import app.openhikes.widget.TrailWidgetPreviewData
import com.android.tools.screenshot.PreviewTest
import java.time.ZoneOffset

@PreviewTest
@Preview(name = "Trail Stats Medium Light", showBackground = true, widthDp = 332, heightDp = 187)
@Composable
fun TrailStatsMediumLightPreview() {
    StatsWidgetPreviewHost(
        entry = TrailWidgetPreviewData.followedTrailEntry(),
        size = TrailStatsGlanceWidget.MEDIUM_SIZE,
        darkTheme = false
    )
}

@PreviewTest
@Preview(name = "Trail Stats Large Dark", showBackground = true, widthDp = 332, heightDp = 352)
@Composable
fun TrailStatsLargeDarkPreview() {
    StatsWidgetPreviewHost(
        entry = TrailWidgetPreviewData.followedTrailEntry(),
        size = TrailStatsGlanceWidget.LARGE_SIZE,
        darkTheme = true
    )
}

@PreviewTest
@Preview(name = "Trail Stats Idle Medium Dark", showBackground = true, widthDp = 332, heightDp = 187)
@Composable
fun TrailStatsIdleMediumDarkPreview() {
    StatsWidgetPreviewHost(
        entry = TrailWidgetPreviewData.idleTrailEntry(),
        size = TrailStatsGlanceWidget.MEDIUM_SIZE,
        darkTheme = true
    )
}

@PreviewTest
@Preview(name = "Trail Stats Recording Large Light", showBackground = true, widthDp = 332, heightDp = 352)
@Composable
fun TrailStatsRecordingLargeLightPreview() {
    StatsWidgetPreviewHost(
        entry = TrailWidgetPreviewData.activeRecordingEntry(),
        size = TrailStatsGlanceWidget.LARGE_SIZE,
        darkTheme = false
    )
}

@PreviewTest
@Preview(name = "Trail Stats Paused Recording Medium Dark", showBackground = true, widthDp = 332, heightDp = 187)
@Composable
fun TrailStatsPausedRecordingMediumDarkPreview() {
    StatsWidgetPreviewHost(
        entry = TrailWidgetPreviewData.pausedRecordingEntry(),
        size = TrailStatsGlanceWidget.MEDIUM_SIZE,
        darkTheme = true
    )
}

@PreviewTest
@Preview(
    name = "Trail Stats Medium Font Scale 200",
    showBackground = true,
    widthDp = 332,
    heightDp = 187,
    fontScale = 2.0f
)
@Composable
fun TrailStatsMediumFontScale200Preview() {
    StatsWidgetPreviewHost(
        entry = TrailWidgetPreviewData.followedTrailEntry(),
        size = TrailStatsGlanceWidget.MEDIUM_SIZE,
        darkTheme = false
    )
}

@PreviewTest
@Preview(
    name = "Trail Stats Large Font Scale 200",
    showBackground = true,
    widthDp = 332,
    heightDp = 352,
    fontScale = 2.0f
)
@Composable
fun TrailStatsLargeFontScale200Preview() {
    StatsWidgetPreviewHost(
        entry = TrailWidgetPreviewData.followedTrailEntry(),
        size = TrailStatsGlanceWidget.LARGE_SIZE,
        darkTheme = false
    )
}

/** Clock times are written in UTC, so an arrival or a recording's start reads the same on every machine. */
@Composable
private fun StatsWidgetPreviewHost(entry: TrailWidgetEntry, size: DpSize, darkTheme: Boolean) {
    OpenHikesTheme(darkTheme = darkTheme, dynamicColor = false) {
        Surface(color = MaterialTheme.colorScheme.background) {
            Box(modifier = Modifier.padding(16.dp)) {
                TrailStatsPreviewCard(
                    entry = entry,
                    size = size,
                    distanceUnit = DistanceUnit.METRIC,
                    isDarkTheme = darkTheme,
                    zoneId = ZoneOffset.UTC
                )
            }
        }
    }
}
