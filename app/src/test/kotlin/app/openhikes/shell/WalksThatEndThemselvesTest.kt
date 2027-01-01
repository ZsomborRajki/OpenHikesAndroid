package app.openhikes.shell

import app.openhikes.core.model.ActivityEnding
import app.openhikes.core.model.CapsulePauseControl
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeWalk
import app.openhikes.core.model.MapActivity
import app.openhikes.core.model.MapActivityCapsuleControls
import app.openhikes.core.model.TrailWalkEndReason
import app.openhikes.core.testing.FakeAppReviewPrompt
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.android.FakeRecordingController
import app.openhikes.core.testing.android.FakeTrailWalkController
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

/** What the shell is told of a walk that ended with no End tapped, and how often. */
@OptIn(ExperimentalCoroutinesApi::class)
class WalksThatEndThemselvesTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val trailId = HikeId("trail")
    private val walks = FakeTrailWalkController()

    @Test
    fun aFinishedTrailIsToldOnceAndThenForgotten() = runTest {
        val coordinator = backgroundScope.shell()
        end(TrailWalkEndReason.REACHED_END)
        runCurrent()

        val event = checkNotNull(coordinator.endingEvent.value)
        assertThat(event.ending).isEqualTo(ActivityEnding.TrailFinished(trailId, WALK_ID))
        coordinator.consumeEnding(event.token)
        runCurrent()

        assertThat(coordinator.endingEvent.value).isNull()
        assertThat(walks.sessionState.value.lastEndedWalk).isNull()
        val next = backgroundScope.shell()
        runCurrent()
        assertThat(next.endingEvent.value).isNull()
    }

    @Test
    fun aFinishNoShellWasThereToShowIsToldToTheNext() = runTest {
        backgroundScope.shell()
        end(TrailWalkEndReason.REACHED_END)
        runCurrent()

        val next = backgroundScope.shell()
        runCurrent()

        assertThat(next.endingEvent.value?.ending).isEqualTo(ActivityEnding.TrailFinished(trailId, WALK_ID))
    }

    @Test
    fun aRedrawnTrailIsToldApartFromAFinishedOne() = runTest {
        val coordinator = backgroundScope.shell()
        end(TrailWalkEndReason.ROUTE_CHANGED)
        runCurrent()

        assertThat(coordinator.endingEvent.value?.ending).isEqualTo(ActivityEnding.TrailRedrawn(trailId, WALK_ID))
    }

    /** The engine publishes the walk before the one who ended it, and goes on with it, has the answer. */
    @Test
    fun anEndSomebodyAskedForIsLeftToThem() = runTest {
        val coordinator = backgroundScope.shell()
        end(TrailWalkEndReason.ENDED)
        runCurrent()

        assertThat(coordinator.endingEvent.value).isNull()
        assertThat(walks.sessionState.value.lastEndedWalk).isNotNull()
    }

    @Test
    fun theEndQuestionGoesWithTheWalkThatFinishedUnderIt() = runTest {
        val coordinator = backgroundScope.shell()
        walks.emitStartNotice(trailId, "Trail")
        val asked = checkNotNull(walks.sessionState.value.activeWalkKey)
        coordinator.onStopRequested(
            MapActivityCapsuleControls(
                activity = MapActivity.Walk(trailId),
                offersStop = true,
                walkKey = asked,
                pause = CapsulePauseControl.PAUSE
            )
        )
        assertThat(coordinator.walkPrompt.value.isAskingEnd).isTrue()

        end(TrailWalkEndReason.REACHED_END, startedAtEpochMillis = asked.startedAtEpochMillis)
        runCurrent()

        assertThat(coordinator.walkPrompt.value.isShowingAnyDialog).isFalse()
    }

    private fun CoroutineScope.shell(): MapActivityCapsuleCoordinator {
        val coordinator =
            MapActivityCapsuleCoordinator(FakeRecordingController(), walks, this, FakeAppReviewPrompt())
        launch { coordinator.followWalksThatEndThemselves() }
        return coordinator
    }

    private fun end(reason: TrailWalkEndReason, startedAtEpochMillis: Long = 0L) {
        val walk = HikeWalk(
            id = WALK_ID,
            hikeId = trailId,
            startedAtEpochMillis = startedAtEpochMillis,
            endedAtEpochMillis = startedAtEpochMillis + 600_000L,
            distanceMeters = 1_500.0,
            durationSeconds = 600.0,
            endReason = reason
        )
        walks.setSession(
            walks.sessionState.value.copy(walkedHikeId = null, phase = null, walkId = null, lastEndedWalk = walk)
        )
    }

    private companion object {
        const val WALK_ID = "walk-1"
    }
}
