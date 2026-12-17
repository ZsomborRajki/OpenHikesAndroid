package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import org.junit.Test

/**
 * Totals are summed as of a moment, and an outing that begins after it has not been walked yet:
 * a timed GPX stamped ahead, or a walk dated by a fast clock. The cut is the moment itself, an
 * outing that begins at it counts, and a clocked hike is cut and placed by its first stamp rather
 * than the date saved with it.
 */
class LibraryTotalsAsOfTest {
    private val utc = ZoneOffset.UTC

    private fun at(year: Int, month: Int, day: Int, hour: Int = 0, minute: Int = 0, zone: ZoneId = utc): Long =
        ZonedDateTime.of(year, month, day, hour, minute, 0, 0, zone).toInstant().toEpochMilli()

    /** Noon on March 10, 2026, the moment every library here is summed at unless a test says otherwise. */
    private val now = at(2026, 3, 10, 12)

    @Suppress("LongParameterList")
    private fun hike(
        savedOn: Long,
        meters: Double,
        id: HikeId = HikeId("h-$savedOn-$meters"),
        title: String = "Walk",
        climb: Double = 100.0,
        highest: Double = 1_000.0,
        hasClock: Boolean = true,
        stampedFrom: Long? = null,
        clockMillis: Long = HOUR
    ): LibraryHikeFacts {
        val start = stampedFrom ?: savedOn
        return LibraryHikeFacts(
            hikeId = id,
            title = title,
            dateEpochMillis = savedOn,
            distanceMeters = meters,
            climbMeters = climb,
            highestMeters = highest,
            movingSeconds = if (hasClock) clockMillis / 1_000.0 else null,
            clockStartEpochMillis = if (hasClock) start else null,
            clockEndEpochMillis = if (hasClock) start + clockMillis else null
        )
    }

    private fun walk(trail: HikeId, startedAt: Long, covered: Double, lastingMillis: Long = HOUR / 2) =
        LibraryWalkFacts(
            hikeId = trail,
            startedAtEpochMillis = startedAt,
            endedAtEpochMillis = startedAt + lastingMillis,
            coveredMeters = covered,
            walkedMeters = covered,
            activeSeconds = lastingMillis / 1_000.0,
            climbMeters = 0.0,
            isRecordingsOwn = false,
            trailHasChanged = false
        )

    private fun totals(
        hikes: List<LibraryHikeFacts>,
        walks: List<LibraryWalkFacts> = emptyList(),
        asOf: Long = now,
        zone: ZoneId = utc
    ): LibraryTotals = LibraryTotals.compute(hikes = hikes, walks = walks, asOfEpochMillis = asOf, zoneId = zone)

    @Test
    fun thisYearAndAllTimeAreCutAtNowWithTheFutureGpxStillInTheLibrary() {
        val ahead = hike(at(2026, 3, 12), 20_000.0, title = "Ahead")
        val library = listOf(
            hike(at(2026, 3, 8), 4_000.0, title = "Walked"),
            ahead,
            hike(at(2025, 3, 1), 6_000.0, title = "Last March")
        )

        val result = totals(library)

        assertThat(result.thisYear.distanceMeters).isWithin(1e-6).of(4_000.0)
        assertThat(result.thisYear.outings).isEqualTo(1)
        assertThat(result.lastYear.distanceMeters).isWithin(1e-6).of(6_000.0)
        assertThat(result.allTime.distanceMeters).isWithin(1e-6).of(10_000.0)
        assertThat(result.longest?.title).isEqualTo("Last March")
        // The hike itself is untouched: compute reads facts and never drops them from the library.
        assertThat(library).contains(ahead)
    }

    @Test
    fun anOutingAtTheMomentCountsAndOneLaterTodayOrOnALaterDayDoesNot() {
        val result = totals(
            listOf(
                hike(now, 700.0),
                hike(now + 1, 5_000.0),
                hike(at(2026, 3, 10, 18), 3_000.0),
                hike(at(2026, 3, 11), 9_000.0)
            )
        )

        assertThat(result.thisYear.distanceMeters).isWithin(1e-6).of(700.0)
        assertThat(result.thisYear.outings).isEqualTo(1)
        assertThat(result.allTime.distanceMeters).isWithin(1e-6).of(700.0)
        assertThat(result.monthsThisYear[2].distanceMeters).isWithin(1e-6).of(700.0)
        assertThat(result.refreshAtEpochMillis).isEqualTo(now + 1)
    }

    @Test
    fun aWalkAlongASavedTrailThatBeginsAfterNowIsNotCountedYet() {
        val trail = HikeId("trail")
        val result = totals(
            hikes = listOf(hike(at(2025, 1, 5), 8_000.0, id = trail, hasClock = false)),
            walks = listOf(
                walk(trail, now - HOUR, covered = 2_000.0),
                walk(trail, now + HOUR, covered = 5_000.0)
            )
        )

        assertThat(result.thisYear.distanceMeters).isWithin(1e-6).of(2_000.0)
        assertThat(result.allTime.outings).isEqualTo(1)
        assertThat(result.refreshAtEpochMillis).isEqualTo(now + HOUR)
    }

    @Test
    fun aHikeAheadIsInNoFigureMonthOrRecordIncludingNextYear() {
        val result = totals(
            listOf(
                hike(at(2026, 2, 1), 3_000.0, title = "Walked", climb = 200.0, highest = 900.0),
                hike(at(2026, 3, 12), 20_000.0, title = "Ahead", climb = 3_000.0, highest = 3_500.0),
                hike(at(2027, 6, 1), 40_000.0, title = "Next year", climb = 5_000.0, highest = 4_000.0)
            )
        )

        assertThat(result.allTime.distanceMeters).isWithin(1e-6).of(3_000.0)
        assertThat(result.allTime.outings).isEqualTo(1)
        assertThat(result.monthsThisYear.sumOf { it.distanceMeters }).isWithin(1e-6).of(3_000.0)
        assertThat(result.longest?.title).isEqualTo("Walked")
        assertThat(result.highest?.title).isEqualTo("Walked")
        assertThat(result.steepest?.title).isEqualTo("Walked")
    }

    @Test
    fun aHikeIsPlacedAndCutByItsFirstStampNotItsMisleadingSavedDate() {
        val result = totals(
            listOf(
                // Saved this morning, but its stamps begin tonight.
                hike(at(2026, 3, 10, 11), 20_000.0, stampedFrom = at(2026, 3, 10, 18)),
                // Saved under tonight's date, but walked this morning.
                hike(at(2026, 3, 10, 18), 4_000.0, stampedFrom = at(2026, 3, 10, 8)),
                // A New Year's Eve walk in a file written on January 2.
                hike(at(2026, 1, 2), 6_000.0, stampedFrom = at(2025, 12, 31, 10))
            )
        )

        assertThat(result.thisYear.distanceMeters).isWithin(1e-6).of(4_000.0)
        assertThat(result.thisYear.outings).isEqualTo(1)
        assertThat(result.monthsThisYear[2].distanceMeters).isWithin(1e-6).of(4_000.0)
        assertThat(result.lastYear.distanceMeters).isWithin(1e-6).of(6_000.0)
        assertThat(result.monthsLastYear[11].distanceMeters).isWithin(1e-6).of(6_000.0)
        assertThat(result.allTime.distanceMeters).isWithin(1e-6).of(10_000.0)
    }

    @Test
    fun aTrackWithNoTimestampsNeverCountsWhateverItsSavedDate() {
        val result = totals(
            listOf(
                hike(at(2026, 3, 1), 12_000.0, hasClock = false),
                hike(at(2026, 4, 1), 12_000.0, hasClock = false)
            )
        )

        assertThat(result.allTime.outings).isEqualTo(0)
        assertThat(result.longest).isNull()
        // Nothing ahead to wait for, so only the next month to begin changes these figures.
        assertThat(result.refreshAtEpochMillis).isEqualTo(at(2026, 4, 1))
    }

    @Test
    fun aWalkGivesUpTimeOnlyToAHikeWalkedByNow() {
        val morning = at(2026, 3, 10, 8)
        val trail = HikeId("trail")
        val result = totals(
            hikes = listOf(
                hike(at(2025, 1, 5), 8_000.0, id = trail, hasClock = false),
                hike(at(2026, 3, 10, 18), 4_000.0, stampedFrom = morning)
            ),
            walks = listOf(walk(trail, morning + HOUR / 2, covered = 2_000.0, lastingMillis = 2 * HOUR))
        )

        assertThat(result.allTime.outings).isEqualTo(2)
        assertThat(result.allTime.distanceMeters).isWithin(1e-6).of(4_000.0 + 1_500.0)
    }

    @Test
    fun aClockThatBeginsAfterNowKeepsNothingFromAnOverlappingWalk() {
        val trail = HikeId("trail")
        val result = totals(
            hikes = listOf(
                hike(at(2025, 1, 5), 8_000.0, id = trail, hasClock = false),
                hike(now + HOUR / 2, 9_000.0)
            ),
            walks = listOf(walk(trail, now - HOUR, covered = 2_000.0, lastingMillis = 2 * HOUR))
        )

        assertThat(result.allTime.outings).isEqualTo(1)
        assertThat(result.allTime.distanceMeters).isWithin(1e-6).of(2_000.0)
    }

    @Test
    fun advancingTheClockAdmitsTheOutingOnceAndTheRecordMovesWithIt() {
        val trail = HikeId("trail")
        val hikes = listOf(
            hike(at(2025, 1, 5), 8_000.0, id = trail, hasClock = false),
            hike(at(2026, 3, 1), 3_000.0, title = "Earlier"),
            hike(now + HOUR / 2, 9_000.0, title = "Afternoon")
        )
        val walks = listOf(walk(trail, now - HOUR, covered = 2_000.0, lastingMillis = 2 * HOUR))

        val before = totals(hikes, walks)
        assertThat(before.allTime.outings).isEqualTo(2)
        assertThat(before.longest?.title).isEqualTo("Earlier")
        assertThat(before.refreshAtEpochMillis).isEqualTo(now + HOUR / 2)

        val after = totals(hikes, walks, asOf = before.refreshAtEpochMillis)
        // The afternoon hike counts once, and from then on takes its overlapping half hour from the walk.
        assertThat(after.allTime.outings).isEqualTo(3)
        assertThat(after.allTime.distanceMeters).isWithin(1e-6).of(3_000.0 + 9_000.0 + 2_000.0 * 0.75)
        assertThat(after.longest?.title).isEqualTo("Afternoon")
        assertThat(after.refreshAtEpochMillis).isEqualTo(at(2026, 4, 1))

        val later = totals(hikes, walks, asOf = at(2026, 6, 1))
        assertThat(later.allTime).isEqualTo(after.allTime)
    }

    @Test
    fun localNewYearPlacesAHikeCrossingMidnightInTheYearItBegan() {
        val berlin = ZoneId.of("Europe/Berlin")
        val eveStart = at(2025, 12, 31, 23, 15, berlin)
        val result = totals(
            hikes = listOf(
                // Begins before local midnight and ends after it: last year's, though UTC says 22:15.
                hike(at(2026, 1, 1, 2, zone = berlin), 5_000.0, stampedFrom = eveStart, clockMillis = HOUR),
                // Begins at 00:20 local on New Year's Day, which is still December 31 in UTC.
                hike(at(2026, 1, 1, 0, 20, berlin), 3_000.0)
            ),
            asOf = at(2026, 1, 1, 0, 30, berlin),
            zone = berlin
        )

        assertThat(result.year).isEqualTo(2026)
        assertThat(result.thisYear.distanceMeters).isWithin(1e-6).of(3_000.0)
        assertThat(result.monthsThisYear[0].distanceMeters).isWithin(1e-6).of(3_000.0)
        assertThat(result.lastYear.distanceMeters).isWithin(1e-6).of(5_000.0)
        assertThat(result.monthsLastYear[11].distanceMeters).isWithin(1e-6).of(5_000.0)
        assertThat(result.refreshAtEpochMillis).isEqualTo(at(2026, 2, 1, zone = berlin))
    }

    @Test
    fun theNewYearBeginsAtLocalMidnightInTheInjectedZone() {
        val auckland = ZoneId.of("Pacific/Auckland")
        val hikes = listOf(hike(at(2026, 12, 31, 9, zone = auckland), 7_000.0))
        // 11:30 UTC on December 31 is already 00:30 on January 1 in Auckland.
        val asOf = at(2026, 12, 31, 11, 30)

        val inUtc = totals(hikes, asOf = asOf, zone = utc)
        val inAuckland = totals(hikes, asOf = asOf, zone = auckland)

        assertThat(inUtc.year).isEqualTo(2026)
        assertThat(inUtc.thisYear.distanceMeters).isWithin(1e-6).of(7_000.0)
        assertThat(inAuckland.year).isEqualTo(2027)
        assertThat(inAuckland.thisYear.outings).isEqualTo(0)
        assertThat(inAuckland.lastYear.distanceMeters).isWithin(1e-6).of(7_000.0)
    }

    @Test
    fun aMonthAheadHasNotBegunAndItsStartIsTheNextRefresh() {
        val result = totals(listOf(hike(at(2026, 4, 20), 6_000.0), hike(at(2026, 2, 3), 2_000.0)))

        assertThat(result.asOfEpochMillis).isEqualTo(now)
        assertThat(result.hasBegun(result.monthsThisYear[0])).isTrue()
        // The month now is in has begun, whatever day of it this is.
        assertThat(result.hasBegun(result.monthsThisYear[2])).isTrue()
        assertThat(result.hasBegun(result.monthsThisYear[3])).isFalse()
        assertThat(result.hasBegun(result.monthsThisYear[11])).isFalse()
        assertThat(result.monthsLastYear.all(result::hasBegun)).isTrue()
        // April begins before the hike stamped for April 20, so it is the first moment to wait for.
        assertThat(result.refreshAtEpochMillis).isEqualTo(at(2026, 4, 1))

        val april = totals(listOf(hike(at(2026, 4, 20), 6_000.0)), asOf = result.refreshAtEpochMillis)
        assertThat(april.hasBegun(april.monthsThisYear[3])).isTrue()
        assertThat(april.refreshAtEpochMillis).isEqualTo(at(2026, 4, 20))
    }

    @Test
    fun theLastMonthWaitsForTheNewYearInTheInjectedZone() {
        val berlin = ZoneId.of("Europe/Berlin")
        val result = totals(emptyList(), asOf = at(2026, 12, 31, 23, 30, berlin), zone = berlin)

        assertThat(result.monthsThisYear.all(result::hasBegun)).isTrue()
        assertThat(result.refreshAtEpochMillis).isEqualTo(at(2027, 1, 1, zone = berlin))
    }

    private companion object {
        const val HOUR = 3_600_000L
    }
}
