package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import java.time.ZoneOffset
import java.time.ZonedDateTime
import org.junit.Test

/** When a hike counts as walked: by its line's clock, or by the one its recording's walk keeps. */
class LibraryHikeFactsTest {
    private val start = ZonedDateTime.of(2026, 12, 12, 9, 0, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli()

    private fun line(stamped: Boolean): List<RouteCoordinate> = (0..10).map { step ->
        RouteCoordinate(
            latitude = 47.30 + step * 0.002,
            longitude = 8.40 + step * 0.03,
            elevationMeters = 500.0 + step * 10.0,
            timestampEpochMillis = if (stamped) start + step * 600_000L else null
        )
    }

    private fun recordedWalk() = HikeWalk(
        id = "own-walk",
        hikeId = HikeId("recording"),
        startedAtEpochMillis = start,
        endedAtEpochMillis = start + 2 * 3_600_000L,
        distanceMeters = 25_000.0,
        durationSeconds = 6_000.0,
        endReason = TrailWalkEndReason.RECORDED
    )

    private fun facts(route: List<RouteCoordinate>, recordedWalk: HikeWalk?) = LibraryHikeFacts.of(
        hikeId = HikeId("recording"),
        title = "Recording",
        dateEpochMillis = start,
        distanceMeters = 25_000.0,
        isFromCommunity = false,
        route = route,
        recordedWalk = recordedWalk
    )

    @Test
    fun aStampedLineKeepsItsOwnClockOverTheWalkItWroteOfItself() {
        val facts = facts(line(stamped = true), recordedWalk())

        assertThat(facts.clockStartEpochMillis).isEqualTo(start)
        assertThat(facts.clockEndEpochMillis).isEqualTo(start + 100 * 60_000L)
        assertThat(facts.footprint).isEqualTo(LibraryFootprint.clockedPartOf(line(stamped = true)))
    }

    @Test
    fun aRecordingWhoseLineLostItsStampsCountsByItsOwnWalksClockOverTheWholeLine() {
        val route = line(stamped = false)

        val facts = facts(route, recordedWalk())

        assertThat(facts.hasClock).isTrue()
        assertThat(facts.clockStartEpochMillis).isEqualTo(start)
        assertThat(facts.clockEndEpochMillis).isEqualTo(start + 2 * 3_600_000L)
        assertThat(facts.movingSeconds).isEqualTo(6_000.0)
        assertThat(facts.footprint).isEqualTo(LibraryFootprint.fromCoordinates(route.map { it.coordinate }))
    }

    @Test
    fun suchARecordingCountsOnceInTotalsAndIsOneHistoryRow() {
        val facts = facts(line(stamped = false), recordedWalk())
        val ownWalk = LibraryWalkFacts(
            hikeId = HikeId("recording"),
            startedAtEpochMillis = start,
            endedAtEpochMillis = start + 2 * 3_600_000L,
            coveredMeters = 25_000.0,
            walkedMeters = 25_000.0,
            activeSeconds = 6_000.0,
            climbMeters = 0.0,
            isRecordingsOwn = true,
            trailHasChanged = false,
            walkId = "own-walk",
            coveredFraction = 1.0
        )
        val asOf = start + 24 * 3_600_000L

        val totals = LibraryTotals.compute(listOf(facts), listOf(ownWalk), asOf, ZoneOffset.UTC)
        val history = LibraryHistory.of(listOf(facts), listOf(ownWalk), asOf, ZoneOffset.UTC)

        assertThat(totals.allTime.outings).isEqualTo(1)
        assertThat(totals.allTime.movingSeconds).isEqualTo(6_000.0)
        assertThat(history.months.single().entries.map { it.key }).containsExactly("hike:recording")
    }

    @Test
    fun aLineWithNoStampsAndNoRecordingsWalkIsNobodysWalk() {
        val facts = facts(line(stamped = false), recordedWalk = null)

        assertThat(facts.hasClock).isFalse()
        assertThat(facts.footprint).isNull()
    }
}
