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
import app.openhikes.core.model.RegionalUnits
import app.openhikes.core.model.TrailWidgetEntry
import app.openhikes.widget.TrailGlanceWidget
import app.openhikes.widget.TrailWidgetPreviewCard
import app.openhikes.widget.TrailWidgetPreviewData
import com.android.tools.screenshot.PreviewTest
import java.time.ZoneOffset

@PreviewTest
@Preview(name = "Trail Widget Compact Light", showBackground = true, widthDp = 187, heightDp = 187)
@Composable
fun TrailWidgetCompactLightPreview() {
    WidgetPreviewHost(
        entry = TrailWidgetPreviewData.followedTrailEntry(),
        size = TrailGlanceWidget.COMPACT_SIZE,
        darkTheme = false
    )
}

@PreviewTest
@Preview(name = "Trail Widget Medium Dark", showBackground = true, widthDp = 332, heightDp = 187)
@Composable
fun TrailWidgetMediumDarkPreview() {
    WidgetPreviewHost(
        entry = TrailWidgetPreviewData.followedTrailEntry(),
        size = TrailGlanceWidget.MEDIUM_SIZE,
        darkTheme = true
    )
}

@PreviewTest
@Preview(name = "Trail Widget Idle Medium Light", showBackground = true, widthDp = 332, heightDp = 187)
@Composable
fun TrailWidgetIdleMediumLightPreview() {
    WidgetPreviewHost(
        entry = TrailWidgetPreviewData.idleTrailEntry(),
        size = TrailGlanceWidget.MEDIUM_SIZE,
        darkTheme = false
    )
}

@PreviewTest
@Preview(name = "Trail Widget Large Light", showBackground = true, widthDp = 332, heightDp = 332)
@Composable
fun TrailWidgetLargeLightPreview() {
    WidgetPreviewHost(
        entry = TrailWidgetPreviewData.followedTrailEntry(),
        size = TrailGlanceWidget.LARGE_SIZE,
        darkTheme = false
    )
}

@PreviewTest
@Preview(name = "Trail Widget Paused Walk Compact Dark", showBackground = true, widthDp = 187, heightDp = 187)
@Composable
fun TrailWidgetPausedWalkCompactDarkPreview() {
    WidgetPreviewHost(
        entry = TrailWidgetPreviewData.pausedWalkEntry(),
        size = TrailGlanceWidget.COMPACT_SIZE,
        darkTheme = true
    )
}

@PreviewTest
@Preview(
    name = "Trail Widget Compact Font Scale 200",
    showBackground = true,
    widthDp = 187,
    heightDp = 187,
    fontScale = 2.0f
)
@Composable
fun TrailWidgetCompactFontScale200Preview() {
    WidgetPreviewHost(
        entry = TrailWidgetPreviewData.followedTrailEntry(),
        size = TrailGlanceWidget.COMPACT_SIZE,
        darkTheme = false
    )
}

@PreviewTest
@Preview(name = "Trail Widget Returning Compact Light", showBackground = true, widthDp = 187, heightDp = 187)
@Composable
fun TrailWidgetReturningCompactLightPreview() {
    WidgetPreviewHost(
        entry = TrailWidgetPreviewData.returningWalkEntry(),
        size = TrailGlanceWidget.COMPACT_SIZE,
        darkTheme = false
    )
}

@PreviewTest
@Preview(name = "Trail Widget Recording Compact Light", showBackground = true, widthDp = 187, heightDp = 187)
@Composable
fun TrailWidgetRecordingCompactLightPreview() {
    WidgetPreviewHost(
        entry = TrailWidgetPreviewData.activeRecordingEntry(),
        size = TrailGlanceWidget.COMPACT_SIZE,
        darkTheme = false
    )
}

@PreviewTest
@Preview(name = "Trail Widget Paused Recording Medium Dark", showBackground = true, widthDp = 332, heightDp = 187)
@Composable
fun TrailWidgetPausedRecordingMediumDarkPreview() {
    WidgetPreviewHost(
        entry = TrailWidgetPreviewData.pausedRecordingEntry(),
        size = TrailGlanceWidget.MEDIUM_SIZE,
        darkTheme = true
    )
}

/** The least size a launcher may place, with the text at its largest: the route stays off the words. */
@PreviewTest
@Preview(
    name = "Trail Widget Walking Smallest Font Scale 200",
    showBackground = true,
    widthDp = 142,
    heightDp = 142,
    fontScale = 2.0f
)
@Composable
fun TrailWidgetWalkingSmallestFontScale200Preview() {
    WidgetPreviewHost(
        entry = TrailWidgetPreviewData.followedTrailEntry(),
        size = DpSize(110.dp, 110.dp),
        darkTheme = false
    )
}

@PreviewTest
@Preview(
    name = "Trail Widget Empty Font Scale 200",
    showBackground = true,
    widthDp = 187,
    heightDp = 187,
    fontScale = 2.0f
)
@Composable
fun TrailWidgetEmptyFontScale200Preview() {
    WidgetPreviewHost(
        entry = TrailWidgetPreviewData.emptyEntry(),
        size = TrailGlanceWidget.COMPACT_SIZE,
        darkTheme = false
    )
}

@Composable
private fun WidgetPreviewHost(entry: TrailWidgetEntry, size: DpSize, darkTheme: Boolean) {
    OpenHikesTheme(darkTheme = darkTheme, dynamicColor = false) {
        Surface(color = MaterialTheme.colorScheme.background) {
            Box(modifier = Modifier.padding(16.dp)) {
                TrailWidgetPreviewCard(
                    entry = entry,
                    size = size,
                    units = RegionalUnits(),
                    isDarkTheme = darkTheme,
                    zoneId = ZoneOffset.UTC,
                    is24Hour = true
                )
            }
        }
    }
}
