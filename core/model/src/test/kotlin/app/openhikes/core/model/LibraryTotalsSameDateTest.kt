package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import org.junit.Test

/**
 * Last year by this day: the outings of last year that had begun by this moment one year back,
 * in the hiker's current zone, read from the same eligible outings as the whole of last year.
 */
class LibraryTotalsSameDateTest {
    private val utc = ZoneOffset.UTC
    private val berlin = ZoneId.of("Europe/Berlin")
    private val newYork = ZoneId.of("America/New_York")

    private fun at(year: Int, month: Int, day: Int, hour: Int = 0, minute: Int = 0, zone: ZoneId = utc): Long =
        ZonedDateTime.of(year, month, day, hour, minute, 0, 0, zone).toInstant().toEpochMilli()

    private fun hike(
        startedAt: Long,
        meters: Double,
        hasClock: Boolean = true,
        isFromCommunity: Boolean = false,
        lastingMillis: Long = HOUR
    ) = LibraryHikeFacts(
        hikeId = HikeId("h-$startedAt-$meters"),
        title = "Walk",
        dateEpochMillis = startedAt,
        distanceMeters = meters,
        climbMeters = 100.0,
        highestMeters = 1_000.0,
        movingSeconds = if (hasClock) lastingMillis / 1_000.0 else null,
        clockStartEpochMillis = if (hasClock) startedAt else null,
        clockEndEpochMillis = if (hasClock) startedAt + lastingMillis else null,
        isFromCommunity = isFromCommunity
    )

    private fun totals(hikes: List<LibraryHikeFacts>, asOf: Long, zone: ZoneId = utc): LibraryTotals =
        LibraryTotals.compute(hikes = hikes, walks = emptyList(), asOfEpochMillis = asOf, zoneId = zone)

    @Test
    fun lastYearIsCutAtThisMomentOneYearBackWhileTheWholeYearStaysInTheChart() {
        val now = at(2026, 3, 10, 12)
        val result = totals(
            listOf(
                hike(at(2025, 3, 1), 6_000.0),
                hike(at(2025, 3, 10, 12), 4_000.0),
                hike(at(2025, 3, 10, 13), 9_000.0),
                hike(at(2025, 7, 4), 20_000.0),
                hike(at(2026, 2, 2), 3_000.0)
            ),
            asOf = now
        )

        assertThat(result.lastYearByNow.distanceMeters).isWithin(1e-6).of(10_000.0)
        assertThat(result.lastYearByNow.outings).isEqualTo(2)
        assertThat(result.lastYear.distanceMeters).isWithin(1e-6).of(39_000.0)
        assertThat(result.monthsLastYear.sumOf { it.distanceMeters }).isWithin(1e-6).of(39_000.0)
        assertThat(result.monthsLastYear.single { it.monthNumber == 7 }.distanceMeters).isWithin(1e-6).of(20_000.0)
        // The 13:00 outing of a year ago is reached an hour from now, before April begins.
        assertThat(result.refreshAtEpochMillis).isEqualTo(at(2026, 3, 10, 13))
        val anHourOn = totals(listOf(hike(at(2025, 3, 10, 13), 9_000.0)), asOf = result.refreshAtEpochMillis)
        assertThat(anHourOn.lastYearByNow.distanceMeters).isWithin(1e-6).of(9_000.0)
    }

    @Test
    fun aLeapDayCountsOnlyOnceItsDayHasPassedInAYearWithoutOne() {
        val leapDay = hike(at(2028, 2, 29, 10), 5_000.0)
        val february28 = totals(listOf(leapDay), asOf = at(2029, 2, 28, 12))

        assertThat(february28.lastYearByNow.outings).isEqualTo(0)
        assertThat(february28.lastYear.outings).isEqualTo(1)
        assertThat(february28.refreshAtEpochMillis).isEqualTo(at(2029, 3, 1))

        val march1 = totals(listOf(leapDay), asOf = at(2029, 3, 1))
        assertThat(march1.lastYearByNow.distanceMeters).isWithin(1e-6).of(5_000.0)
    }

    @Test
    fun aLeapDayHoldsTheWholeOfFebruary28LastYear() {
        val library = listOf(
            hike(at(2027, 2, 28, 11), 2_000.0),
            hike(at(2027, 3, 1, 8), 7_000.0)
        )

        val leapDay = totals(library, asOf = at(2028, 2, 29, 12))

        assertThat(leapDay.lastYearByNow.distanceMeters).isWithin(1e-6).of(2_000.0)
        assertThat(leapDay.refreshAtEpochMillis).isEqualTo(at(2028, 3, 1))
    }

    @Test
    fun earlyJanuaryHoldsNothingYetAgainstTheFirstMinutesOfLastYear() {
        val library = listOf(
            hike(at(2025, 12, 31, 23, 30), 8_000.0),
            hike(at(2026, 1, 1, 0, 5), 3_000.0),
            hike(at(2026, 12, 31, 23, 30), 12_000.0)
        )

        val result = totals(library, asOf = at(2027, 1, 1, 0, 10))

        assertThat(result.thisYear.outings).isEqualTo(0)
        assertThat(result.lastYear.distanceMeters).isWithin(1e-6).of(15_000.0)
        assertThat(result.lastYearByNow.distanceMeters).isWithin(1e-6).of(3_000.0)
        val highlight = LibraryDistanceHighlight.of(result)
        assertThat(highlight?.standing).isEqualTo(LibraryDistanceHighlight.Standing.BEHIND)
        assertThat(highlight?.thisYearShare).isEqualTo(0.0)
        assertThat(highlight?.lastYearShare).isEqualTo(1.0)
    }

    @Test
    fun theSameDateIsTheHikersCurrentZoneForAHikeRecordedInAnother() {
        // Recorded on New Year's Eve in New York: already January 1 in Berlin.
        val newYearsEve = hike(at(2025, 12, 31, 20, zone = newYork), 4_000.0)

        val inBerlin = totals(listOf(newYearsEve), asOf = at(2027, 1, 1, 3, zone = berlin), zone = berlin)
        assertThat(inBerlin.previousYear).isEqualTo(2026)
        assertThat(inBerlin.lastYearByNow.distanceMeters).isWithin(1e-6).of(4_000.0)

        val inNewYork = totals(listOf(newYearsEve), asOf = at(2027, 1, 1, 3, zone = newYork), zone = newYork)
        assertThat(inNewYork.lastYear.outings).isEqualTo(0)
        assertThat(inNewYork.lastYearByNow.outings).isEqualTo(0)
    }

    @Test
    fun bothSidesCountTheSameActivitiesAndAHikeWithoutADateCountsOnNeither() {
        val result = totals(
            listOf(
                hike(at(2025, 2, 1), 5_000.0),
                hike(at(2025, 2, 2), 7_000.0, isFromCommunity = true),
                hike(at(2025, 2, 3), 9_000.0, hasClock = false),
                hike(at(2026, 2, 3), 9_000.0, hasClock = false)
            ),
            asOf = at(2026, 3, 10, 12)
        )

        assertThat(result.lastYearByNow).isEqualTo(result.lastYear)
        assertThat(result.lastYearByNow.outings).isEqualTo(1)
        assertThat(result.thisYear.outings).isEqualTo(0)
    }

    @Test
    fun anOutingAtATimeTheClocksSkipAYearOnIsReachedWhenTheyGoForward() {
        // 02:30 on March 8, 2025 in New York; on March 8, 2026 the clocks go from 02:00 to 03:00.
        val outing = hike(at(2025, 3, 8, 2, 30, zone = newYork), 5_000.0)

        val before = totals(listOf(outing), asOf = at(2026, 3, 8, 1, 30, zone = newYork), zone = newYork)

        val clocksForward = at(2026, 3, 8, 3, zone = newYork)
        assertThat(before.refreshAtEpochMillis).isEqualTo(clocksForward)
        val atTheSkip = totals(listOf(outing), asOf = clocksForward, zone = newYork)
        assertThat(atTheSkip.lastYearByNow.distanceMeters).isWithin(1e-6).of(5_000.0)
        val justBefore = totals(listOf(outing), asOf = clocksForward - 1, zone = newYork)
        assertThat(justBefore.lastYearByNow.outings).isEqualTo(0)
    }

    private companion object {
        const val HOUR = 3_600_000L
    }
}
