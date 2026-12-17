package app.openhikes.feature.hikes

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.LibraryTotals
import com.android.tools.screenshot.PreviewTest

@PreviewTest
@Preview(name = "Month Chart May Selected Light", showBackground = true, widthDp = 411)
@Composable
fun LibraryMonthChartSelectedLightPreview() {
    MonthChartPreviewSurface(selectedMonth = 5, darkTheme = false)
}

@PreviewTest
@Preview(name = "Month Chart May Selected Dark", showBackground = true, widthDp = 411)
@Composable
fun LibraryMonthChartSelectedDarkPreview() {
    MonthChartPreviewSurface(selectedMonth = 5, darkTheme = true)
}

@PreviewTest
@Preview(
    name = "Month Chart Month Ahead Selected Large Font 200%",
    showBackground = true,
    widthDp = 411,
    fontScale = 2.0f
)
@Composable
fun LibraryMonthChartNotYetLargeFontPreview() {
    MonthChartPreviewSurface(selectedMonth = 11, darkTheme = false)
}

@PreviewTest
@Preview(name = "Month Chart Imperial Right To Left Side Panel", showBackground = true, widthDp = 360)
@Composable
fun LibraryMonthChartRtlImperialPreview() {
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        MonthChartPreviewSurface(selectedMonth = 3, darkTheme = false, unit = DistanceUnit.IMPERIAL)
    }
}

@Composable
private fun MonthChartPreviewSurface(
    selectedMonth: Int?,
    darkTheme: Boolean,
    unit: DistanceUnit = DistanceUnit.METRIC
) {
    OpenHikesTheme(darkTheme = darkTheme, dynamicColor = false) {
        Surface {
            LibraryMonthChart(
                totals = previewChartTotals(),
                distanceUnit = unit,
                initialSelectedMonth = selectedMonth,
                modifier = Modifier.padding(16.dp)
            )
        }
    }
}

/** Summed in September 2026: October to December have not begun. */
private fun previewChartTotals(): LibraryTotals {
    val thisYearKm = listOf(8.0, 12.0, 19.0, 26.0, 38.0, 44.0, 31.0, 22.0, 16.0, 0.0, 0.0, 0.0)
    val lastYearKm = listOf(6.0, 9.0, 14.0, 18.0, 24.0, 29.0, 35.0, 28.0, 21.0, 15.0, 10.0, 7.0)
    return LibraryTotals(
        year = 2026,
        previousYear = 2025,
        thisYear = LibraryTotals.Figures(distanceMeters = 216_000.0, outings = 19, trails = 11),
        lastYear = LibraryTotals.Figures(distanceMeters = 216_000.0, outings = 21, trails = 14),
        lastYearByNow = LibraryTotals.Figures(distanceMeters = 176_000.0, outings = 17, trails = 12),
        allTime = LibraryTotals.Figures(distanceMeters = 432_000.0, outings = 40, trails = 19),
        monthsThisYear = thisYearKm.mapIndexed { idx, km ->
            LibraryTotals.MonthDistance(idx + 1, idx.toLong(), (idx + 1).toLong(), km * 1_000.0)
        },
        monthsLastYear = lastYearKm.mapIndexed { idx, km ->
            LibraryTotals.MonthDistance(idx + 1, idx.toLong(), (idx + 1).toLong(), km * 1_000.0)
        },
        longest = null,
        highest = null,
        steepest = null,
        refreshAtEpochMillis = 9L,
        asOfEpochMillis = 8L
    )
}
