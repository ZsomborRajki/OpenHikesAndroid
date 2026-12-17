package app.openhikes.core.model

import app.openhikes.core.model.LibraryDistanceHighlight.Standing
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class LibraryDistanceHighlightTest {
    private fun totals(thisYear: Double, lastYearByNow: Double, lastYearOutings: Int = 1) = LibraryTotals(
        year = 2026,
        previousYear = 2025,
        thisYear = LibraryTotals.Figures(distanceMeters = thisYear, outings = if (thisYear > 0.0) 1 else 0),
        lastYear = LibraryTotals.Figures(distanceMeters = lastYearByNow + 50_000.0, outings = lastYearOutings),
        lastYearByNow = LibraryTotals.Figures(
            distanceMeters = lastYearByNow,
            outings = if (lastYearByNow > 0.0) 1 else 0
        ),
        allTime = LibraryTotals.Figures(),
        monthsThisYear = emptyList(),
        monthsLastYear = emptyList(),
        longest = null,
        highest = null,
        steepest = null,
        refreshAtEpochMillis = 1L,
        asOfEpochMillis = 0L
    )

    @Test
    fun saysNothingWithoutALastYearOrWhenNeitherYearHasAnythingByThisDay() {
        assertThat(LibraryDistanceHighlight.of(totals(40_000.0, 0.0, lastYearOutings = 0))).isNull()
        assertThat(LibraryDistanceHighlight.of(totals(0.0, 0.0))).isNull()
    }

    @Test
    fun aheadOfALastYearWithNothingByThisDayDividesByNothing() {
        val highlight = LibraryDistanceHighlight.of(totals(40_000.0, 0.0))

        assertThat(highlight?.standing).isEqualTo(Standing.AHEAD)
        assertThat(highlight?.thisYearShare).isEqualTo(1.0)
        assertThat(highlight?.lastYearShare).isEqualTo(0.0)
    }

    @Test
    fun theTwoYearsAreLevelWithinFivePercentOfTheLongerOnEitherSide() {
        assertThat(LibraryDistanceHighlight.of(totals(30_000.0, 30_000.0))?.standing).isEqualTo(Standing.LEVEL)
        assertThat(LibraryDistanceHighlight.of(totals(95_000.0, 100_000.0))?.standing).isEqualTo(Standing.LEVEL)
        assertThat(LibraryDistanceHighlight.of(totals(94_900.0, 100_000.0))?.standing).isEqualTo(Standing.BEHIND)
        assertThat(LibraryDistanceHighlight.of(totals(105_200.0, 100_000.0))?.standing).isEqualTo(Standing.LEVEL)
        assertThat(LibraryDistanceHighlight.of(totals(106_000.0, 100_000.0))?.standing).isEqualTo(Standing.AHEAD)
    }

    @Test
    fun holdsThisYearAgainstLastYearByThisDayAndNotTheWholeYear() {
        val highlight = LibraryDistanceHighlight.of(totals(40_000.0, 30_000.0))

        assertThat(highlight?.standing).isEqualTo(Standing.AHEAD)
        assertThat(highlight?.lastYearMeters).isEqualTo(30_000.0)
        assertThat(highlight?.lastYearShare).isWithin(1e-9).of(0.75)
    }
}
