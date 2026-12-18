package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import org.junit.Test

/** How the library's History cuts its activities into months: in the hiker's zone. */
class LibraryHistoryMonthsTest {
    private val berlin = ZoneId.of("Europe/Berlin")
    private val newYork = ZoneId.of("America/New_York")

    private fun entry(id: String, startEpochMillis: Long) = LibraryHistory.Entry(
        hikeId = HikeId(id),
        startedAtEpochMillis = startEpochMillis,
        distanceMeters = 5_000.0,
        seconds = 3_600.0,
        walk = null
    )

    private fun at(zone: ZoneId, year: Int, month: Int, day: Int, hour: Int, minute: Int = 0): Long =
        ZonedDateTime.of(year, month, day, hour, minute, 0, 0, zone).toInstant().toEpochMilli()

    @Test
    fun anOutingLateOnTheLastDayOfAMonthIsInTheMonthItWasWalkedInTheHikersZone() {
        // 23:30 on November 30 in Berlin is 22:30 UTC: November there, and still November in UTC,
        // but 00:30 on December 1 in Berlin is November 30 in UTC.
        val lateNovember = entry("late-november", at(berlin, 2026, 11, 30, 23, 30))
        val earlyDecember = entry("early-december", at(berlin, 2026, 12, 1, 0, 30))
        val newestFirst = listOf(earlyDecember, lateNovember)

        val inBerlin = LibraryHistory.monthsOf(newestFirst, berlin)
        val inUtc = LibraryHistory.monthsOf(newestFirst, ZoneOffset.UTC)

        assertThat(inBerlin.map { it.yearMonth }).containsExactly(YearMonth.of(2026, 12), YearMonth.of(2026, 11))
            .inOrder()
        assertThat(inBerlin.first().entries).containsExactly(earlyDecember)
        assertThat(inUtc.map { it.yearMonth }).containsExactly(YearMonth.of(2026, 11))
        assertThat(inUtc.single().entries).containsExactly(earlyDecember, lateNovember).inOrder()
    }

    @Test
    fun aMonthRunsFromItsFirstMomentToTheNextMonthsInTheZoneAcrossAClockChange() {
        val october = LibraryHistory.monthsOf(listOf(entry("autumn", at(berlin, 2026, 10, 25, 12))), berlin).single()

        assertThat(october.startEpochMillis).isEqualTo(at(berlin, 2026, 10, 1, 0))
        assertThat(october.endEpochMillis).isEqualTo(at(berlin, 2026, 11, 1, 0))
        // The clocks go back an hour in October, so the month is 31 days and one hour long.
        assertThat(october.endEpochMillis - october.startEpochMillis).isEqualTo((31L * 24 + 1) * 3_600_000L)
    }

    @Test
    fun consecutiveActivitiesShareTheirMonthAndAMonthWithNothingWalkedIsNotListed() {
        val entries = listOf(
            entry("december-b", at(newYork, 2026, 12, 20, 9)),
            entry("december-a", at(newYork, 2026, 12, 2, 9)),
            entry("september", at(newYork, 2026, 9, 14, 9)),
            entry("last-year", at(newYork, 2025, 12, 31, 18))
        )

        val months = LibraryHistory.monthsOf(entries, newYork)

        assertThat(months.map { it.key }).containsExactly("month:2026-12", "month:2026-09", "month:2025-12").inOrder()
        assertThat(months.first().entries.map { it.hikeId.value }).containsExactly("december-b", "december-a")
            .inOrder()
        assertThat(months.all { it.entries.isNotEmpty() }).isTrue()
    }

    @Test
    fun theWholeReadIsCutInTheZoneItWasAskedFor() {
        val hike = LibraryHikeFacts(
            hikeId = HikeId("recording"),
            title = "Recording",
            dateEpochMillis = 0L,
            distanceMeters = 6_000.0,
            climbMeters = null,
            highestMeters = null,
            movingSeconds = 3_600.0,
            clockStartEpochMillis = at(newYork, 2026, 12, 31, 21),
            clockEndEpochMillis = at(newYork, 2026, 12, 31, 23)
        )
        val asOf = at(newYork, 2027, 1, 5, 12)

        val inNewYork = LibraryHistory.of(listOf(hike), emptyList(), asOf, newYork)
        val inBerlin = LibraryHistory.of(listOf(hike), emptyList(), asOf, berlin)

        assertThat(inNewYork.zoneId).isEqualTo(newYork)
        assertThat(inNewYork.months.single().yearMonth).isEqualTo(YearMonth.of(2026, 12))
        assertThat(inBerlin.months.single().yearMonth).isEqualTo(YearMonth.of(2027, 1))
    }
}
