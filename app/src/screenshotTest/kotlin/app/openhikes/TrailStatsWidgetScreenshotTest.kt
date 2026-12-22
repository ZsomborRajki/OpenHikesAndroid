package app.openhikes

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.RegionalUnits
import app.openhikes.core.model.SharedWeatherReading
import app.openhikes.core.model.TemperatureUnit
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
@Preview(name = "Trail Stats Returning Medium Dark", showBackground = true, widthDp = 332, heightDp = 187)
@Composable
fun TrailStatsReturningMediumDarkPreview() {
    StatsWidgetPreviewHost(
        entry = TrailWidgetPreviewData.returningWalkEntry(),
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

/**
 * The narrowest and shortest the widget resizes to, at twice the text size, on a morning below
 * zero: the temperature stands in the panel's top corner, and the trail's line is drawn under it.
 */
@PreviewTest
@Preview(
    name = "Trail Stats Narrowest Cold Font Scale 200",
    showBackground = true,
    widthDp = 282,
    heightDp = 142,
    fontScale = 2.0f
)
@Composable
fun TrailStatsNarrowestColdFontScale200Preview() {
    StatsWidgetPreviewHost(
        entry = TrailWidgetPreviewData.followedTrailEntry().copy(weather = trailReading(celsius = -12.0)),
        size = NARROWEST_SIZE,
        darkTheme = false
    )
}

/**
 * The same right to left, in Fahrenheit on a hot afternoon, the widest reading: the temperature
 * stands in the panel's top start corner, now the right, still over no part of the line.
 */
@PreviewTest
@Preview(
    name = "Trail Stats Narrowest Hot Fahrenheit Right To Left Font Scale 200",
    showBackground = true,
    widthDp = 282,
    heightDp = 142,
    fontScale = 2.0f
)
@Composable
fun TrailStatsNarrowestHotFahrenheitRightToLeftFontScale200Preview() {
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        StatsWidgetPreviewHost(
            entry = TrailWidgetPreviewData.followedTrailEntry().copy(weather = trailReading(celsius = 40.0)),
            size = NARROWEST_SIZE,
            darkTheme = false,
            units = RegionalUnits(DistanceUnit.IMPERIAL, TemperatureUnit.FAHRENHEIT)
        )
    }
}

/**
 * The cold morning right to left: the reading keeps its sign in front (`-12°`, never `12°-`), and
 * stands over no part of the line.
 */
@PreviewTest
@Preview(
    name = "Trail Stats Narrowest Cold Right To Left Font Scale 200",
    showBackground = true,
    widthDp = 282,
    heightDp = 142,
    fontScale = 2.0f
)
@Composable
fun TrailStatsNarrowestColdRightToLeftFontScale200Preview() {
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        StatsWidgetPreviewHost(
            entry = TrailWidgetPreviewData.followedTrailEntry().copy(weather = trailReading(celsius = -12.0)),
            size = NARROWEST_SIZE,
            darkTheme = false
        )
    }
}

/** The narrowest and shortest the widget resizes to (`trail_stats_widget_info.xml`). */
private val NARROWEST_SIZE = DpSize(250.dp, 110.dp)

private fun trailReading(celsius: Double): SharedWeatherReading = checkNotNull(
    SharedWeatherReading.create(
        temperatureCelsius = celsius,
        capturedAtEpochMillis = TrailWidgetPreviewData.PREVIEW_EPOCH_MILLIS,
        subject = SharedWeatherReading.Subject.Trail(TrailWidgetPreviewData.followedTrailSnapshot.hikeId)
    )
)

/** Clock times are written in UTC, so an arrival or a recording's start reads the same on every machine. */
@Composable
private fun StatsWidgetPreviewHost(
    entry: TrailWidgetEntry,
    size: DpSize,
    darkTheme: Boolean,
    units: RegionalUnits = RegionalUnits()
) {
    OpenHikesTheme(darkTheme = darkTheme, dynamicColor = false) {
        Surface(color = MaterialTheme.colorScheme.background) {
            Box(modifier = Modifier.padding(16.dp)) {
                TrailStatsPreviewCard(
                    entry = entry,
                    size = size,
                    units = units,
                    zoneId = ZoneOffset.UTC
                )
            }
        }
    }
}
