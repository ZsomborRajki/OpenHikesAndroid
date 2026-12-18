package app.openhikes.core.common

import app.openhikes.core.model.AppReviewMoment
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeWalk
import app.openhikes.core.model.TrailWalkEndReason
import app.openhikes.core.testing.FakeAppReviewPrompt
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class AppReviewPromptTest {
    private val prompt = FakeAppReviewPrompt()

    @Test
    fun aKeptWalkAsksOnlyWhenItFinishedItsTrailAndHowItWasClosedDecides() {
        prompt.walkWasKept(walk(covering = 2_000.0, of = 2_000.0, reason = TrailWalkEndReason.ENDED))
        assertThat(prompt.asked).isEmpty() // a whole trail handed to a recording is not a finish
        prompt.walkWasEndedAndSaved(walk(covering = 500.0, of = 2_000.0, reason = TrailWalkEndReason.ENDED))
        assertThat(prompt.asked).isEmpty() // a quarter of a trail is not a finish

        prompt.walkWasKept(walk(covering = 2_000.0, of = 2_000.0, reason = TrailWalkEndReason.REACHED_END))
        assertThat(prompt.asked).containsExactly(AppReviewMoment.TRAIL_FINISHED)
        prompt.walkWasEndedAndSaved(walk(covering = 2_000.0, of = 2_000.0, reason = TrailWalkEndReason.ENDED))
        assertThat(prompt.asked).containsExactly(AppReviewMoment.TRAIL_FINISHED, AppReviewMoment.TRAIL_FINISHED)
    }

    @Test
    fun aWalkLeftAbandonedOrEndedByARedrawnRouteNeverAsks() {
        prompt.walkWasKept(walk(covering = 2_000.0, of = 2_000.0, reason = TrailWalkEndReason.ABANDONED))
        prompt.walkWasKept(walk(covering = 2_000.0, of = 2_000.0, reason = TrailWalkEndReason.ROUTE_CHANGED))

        assertThat(prompt.asked).isEmpty()
    }

    private fun walk(covering: Double, of: Double, reason: TrailWalkEndReason) = HikeWalk(
        id = "walk-$reason-$covering",
        hikeId = HikeId("hike"),
        startedAtEpochMillis = 0L,
        endedAtEpochMillis = 3_600_000L,
        distanceMeters = covering,
        durationSeconds = 3_000.0,
        coveredIntervals = listOf(0.0, covering),
        furthestDistanceMeters = covering,
        routeDistanceMeters = of,
        endReason = reason
    )
}
