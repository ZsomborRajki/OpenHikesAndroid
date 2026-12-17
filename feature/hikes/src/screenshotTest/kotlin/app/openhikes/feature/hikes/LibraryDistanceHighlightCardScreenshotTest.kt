package app.openhikes.feature.hikes

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.LibraryDistanceHighlight
import app.openhikes.core.model.LibraryTotals
import com.android.tools.screenshot.PreviewTest

// Fixed figures as of March 10, 2026, held against March 10, 2025: no clock is read.

@PreviewTest
@Preview(name = "Highlight Ahead Light", showBackground = true, widthDp = 411)
@Composable
fun LibraryDistanceHighlightAheadLightPreview() {
    HighlightPreview(thisYearMeters = 40_000.0, lastYearByNowMeters = 30_000.0, darkTheme = false)
}

@PreviewTest
@Preview(name = "Highlight Behind Dark", showBackground = true, widthDp = 411)
@Composable
fun LibraryDistanceHighlightBehindDarkPreview() {
    HighlightPreview(thisYearMeters = 0.0, lastYearByNowMeters = 12_400.0, darkTheme = true)
}

@PreviewTest
@Preview(name = "Highlight Level Large Font 200%", showBackground = true, widthDp = 411, fontScale = 2.0f)
@Composable
fun LibraryDistanceHighlightLevelLargeFontPreview() {
    HighlightPreview(thisYearMeters = 31_000.0, lastYearByNowMeters = 30_000.0, darkTheme = false)
}

@Composable
private fun HighlightPreview(thisYearMeters: Double, lastYearByNowMeters: Double, darkTheme: Boolean) {
    val highlight = checkNotNull(LibraryDistanceHighlight.of(previewTotals(thisYearMeters, lastYearByNowMeters)))
    OpenHikesTheme(darkTheme = darkTheme, dynamicColor = false) {
        Surface {
            LibraryDistanceHighlightCard(
                highlight = highlight,
                thisYear = HighlightYear(name = "2026", meters = thisYearMeters, share = highlight.thisYearShare),
                lastYear = HighlightYear(
                    name = "2025",
                    meters = lastYearByNowMeters,
                    share = highlight.lastYearShare
                ),
                distanceUnit = DistanceUnit.METRIC,
                modifier = Modifier.padding(16.dp)
            )
        }
    }
}

private fun previewTotals(thisYearMeters: Double, lastYearByNowMeters: Double) = LibraryTotals(
    year = 2026,
    previousYear = 2025,
    thisYear = LibraryTotals.Figures(distanceMeters = thisYearMeters, outings = 4),
    lastYear = LibraryTotals.Figures(distanceMeters = 150_000.0, outings = 18),
    lastYearByNow = LibraryTotals.Figures(distanceMeters = lastYearByNowMeters, outings = 3),
    allTime = LibraryTotals.Figures(),
    monthsThisYear = emptyList(),
    monthsLastYear = emptyList(),
    longest = null,
    highest = null,
    steepest = null,
    refreshAtEpochMillis = 1L,
    asOfEpochMillis = 0L
)
