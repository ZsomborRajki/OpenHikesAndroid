package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Test

/** What a History row says under its trail's name: the day, how far, how long, and how much. */
class LibraryHistoryRowFiguresTest {
    private val tokyo = ZoneId.of("Asia/Tokyo")
    private val lisbon = ZoneId.of("Europe/Lisbon")

    private fun entry(
        startEpochMillis: Long,
        meters: Double = 8_200.0,
        seconds: Double = 7_800.0,
        walk: LibraryHistory.Walk? = null
    ) = LibraryHistory.Entry(
        hikeId = HikeId("trail"),
        startedAtEpochMillis = startEpochMillis,
        distanceMeters = meters,
        seconds = seconds,
        walk = walk
    )

    @Test
    fun aClockedHikeSaysItsDayDistanceAndTimeAndNoShare() {
        val start = ZonedDateTime.of(2026, 12, 12, 9, 30, 0, 0, lisbon).toInstant().toEpochMilli()

        val figures = LibraryHistoryRowFigures.of(entry(start), lisbon)

        assertThat(figures).isEqualTo(
            LibraryHistoryRowFigures(
                day = LocalDate.of(2026, 12, 12),
                distanceMeters = 8_200.0,
                seconds = 7_800.0,
                coveredPercent = null
            )
        )
    }

    @Test
    fun theDayIsTheOneTheMonthsWereCutIn() {
        // 23:00 on December 31 in Lisbon is already January 1 in Tokyo.
        val start = ZonedDateTime.of(2026, 12, 31, 23, 0, 0, 0, lisbon).toInstant().toEpochMilli()

        assertThat(LibraryHistoryRowFigures.of(entry(start), lisbon).day).isEqualTo(LocalDate.of(2026, 12, 31))
        assertThat(LibraryHistoryRowFigures.of(entry(start), tokyo).day).isEqualTo(LocalDate.of(2027, 1, 1))
    }

    @Test
    fun anActivityWithNoTimeSaysNone() {
        val figures = LibraryHistoryRowFigures.of(entry(0L, seconds = 0.0), lisbon)

        assertThat(figures.seconds).isNull()
        assertThat(LibraryHistoryRowFigures.of(entry(0L, seconds = Double.NaN), lisbon).seconds).isNull()
    }

    @Test
    fun aWalkSaysHowMuchOfItsTrailItCoveredInWholePercent() {
        fun percent(fraction: Double) =
            LibraryHistoryRowFigures.of(entry(0L, walk = LibraryHistory.Walk("w", fraction)), lisbon).coveredPercent

        assertThat(percent(0.456)).isEqualTo(46)
        assertThat(percent(0.454)).isEqualTo(45)
        assertThat(percent(1.0)).isEqualTo(100)
        assertThat(percent(1.2)).isEqualTo(100)
        assertThat(percent(-0.1)).isEqualTo(0)
        assertThat(percent(Double.NaN)).isEqualTo(0)
    }

    @Test
    fun aDistanceBelowNothingIsNothing() {
        assertThat(LibraryHistoryRowFigures.of(entry(0L, meters = -3.0), lisbon).distanceMeters).isEqualTo(0.0)
    }
}
