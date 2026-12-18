package app.openhikes.core.model

import app.openhikes.core.model.AppReviewPolicy.StopSource
import app.openhikes.core.model.AppReviewPolicy.WalkEnding
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class AppReviewPolicyTest {
    @Test
    fun aWalkThatReachedItsTrailsEndOnItsOwnFinishedIt() {
        assertThat(
            AppReviewPolicy.finishedTrail(
                TrailWalkEndReason.REACHED_END,
                coveredFraction = TrailWalkPolicy.REACHED_END_FRACTION,
                ending = WalkEnding.OTHER
            )
        ).isTrue()
    }

    @Test
    fun endAndSaveHikeFinishedTheTrailOnceTheWalkCoveredIt() {
        for (covered in listOf(TrailWalkPolicy.REACHED_END_FRACTION, 1.0)) {
            assertThat(AppReviewPolicy.finishedTrail(TrailWalkEndReason.ENDED, covered, WalkEnding.END_AND_SAVE))
                .isTrue()
        }
    }

    @Test
    fun endAndSaveHikePartwayAlongDidNotFinishTheTrail() {
        assertThat(AppReviewPolicy.finishedTrail(TrailWalkEndReason.ENDED, 0.5, WalkEnding.END_AND_SAVE)).isFalse()
        assertThat(AppReviewPolicy.finishedTrail(TrailWalkEndReason.ENDED, 0.949, WalkEnding.END_AND_SAVE)).isFalse()
    }

    /** *End Hike and Record* and *Record Instead* close a walk as ended too, for a recording starting. */
    @Test
    fun aWalkClosedAnyOtherWayDidNotFinishItsTrailARecordingTakingOverIncluded() {
        val reasons = listOf(
            TrailWalkEndReason.ENDED,
            TrailWalkEndReason.ABANDONED,
            TrailWalkEndReason.ROUTE_CHANGED,
            TrailWalkEndReason.RECORDED,
            null
        )
        for (reason in reasons) {
            assertThat(AppReviewPolicy.finishedTrail(reason, coveredFraction = 1.0, ending = WalkEnding.OTHER))
                .isFalse()
        }
    }

    @Test
    fun aWalkLeftAbandonedOrRedrawnIsNoFinishEvenWhenEndAndSaveReportsIt() {
        for (reason in listOf(TrailWalkEndReason.ABANDONED, TrailWalkEndReason.ROUTE_CHANGED)) {
            assertThat(AppReviewPolicy.finishedTrail(reason, coveredFraction = 1.0, ending = WalkEnding.END_AND_SAVE))
                .isFalse()
        }
    }

    @Test
    fun aKeptWalkIsReadByItsReasonAndWhatItCovered() {
        val whole = walk(covered = 2_000.0, of = 2_000.0, reason = TrailWalkEndReason.ENDED)
        val quarter = walk(covered = 500.0, of = 2_000.0, reason = TrailWalkEndReason.ENDED)
        val reached = walk(covered = 1_950.0, of = 2_000.0, reason = TrailWalkEndReason.REACHED_END)

        assertThat(AppReviewPolicy.finishedTrail(whole, WalkEnding.OTHER)).isFalse()
        assertThat(AppReviewPolicy.finishedTrail(whole, WalkEnding.END_AND_SAVE)).isTrue()
        assertThat(AppReviewPolicy.finishedTrail(quarter, WalkEnding.END_AND_SAVE)).isFalse()
        assertThat(AppReviewPolicy.finishedTrail(reached, WalkEnding.OTHER)).isTrue()
    }

    @Test
    fun onlyANameQuestionTheAppsOwnStopPutUpAsks() {
        assertThat(AppReviewPolicy.namedRecordingAsks(StopSource.APP)).isTrue()
        assertThat(AppReviewPolicy.namedRecordingAsks(StopSource.OUTSIDE)).isFalse()
    }

    private fun walk(covered: Double, of: Double, reason: TrailWalkEndReason) = HikeWalk(
        id = "walk",
        hikeId = HikeId("hike"),
        startedAtEpochMillis = 0L,
        endedAtEpochMillis = 3_600_000L,
        distanceMeters = covered,
        durationSeconds = 3_000.0,
        coveredIntervals = listOf(0.0, covered),
        furthestDistanceMeters = covered,
        routeDistanceMeters = of,
        endReason = reason
    )
}
