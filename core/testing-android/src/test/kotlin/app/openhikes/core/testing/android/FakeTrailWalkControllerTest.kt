package app.openhikes.core.testing.android

import app.openhikes.core.location.TrailWalkEnd
import app.openhikes.core.location.TrailWalkSessionState
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.TrailWalkEndReason
import app.openhikes.core.model.TrailWalkPhase
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** The rules of `DefaultTrailWalkController` that a screen's test leans on without saying so. */
class FakeTrailWalkControllerTest {
    private val walks = FakeTrailWalkController()

    @Test
    fun aWalkIsKeptUnderTheIdAndStartItWasFollowedUnder() = runTest {
        walks.startByHand(TRAIL)
        val underWay = walks.sessionState.value

        val kept = (walks.endWalk() as TrailWalkEnd.Kept).walk

        assertThat(kept.id).isEqualTo(underWay.walkId)
        assertThat(kept.startedAtEpochMillis).isEqualTo(underWay.walkStartedAtEpochMillis)
        assertThat(walks.sessionState.value).isEqualTo(TrailWalkSessionState(lastEndedWalk = kept))
    }

    @Test
    fun eachWalkIsItsOwnAndTakesDownWhatTheLastOneLeft() = runTest {
        walks.startByHand(TRAIL)
        val first = (walks.endWalk() as TrailWalkEnd.Kept).walk

        walks.startByHand(TRAIL)

        assertThat(walks.sessionState.value.lastEndedWalk).isNull()
        assertThat(walks.sessionState.value.walkId).isNotEqualTo(first.id)
    }

    @Test
    fun aWalkThatWasNotKeptLeavesTheLastOneShown() = runTest {
        walks.startByHand(TRAIL)
        val kept = (walks.endWalk() as TrailWalkEnd.Kept).walk
        walks.setSession(
            TrailWalkSessionState(
                walkedHikeId = TRAIL,
                phase = TrailWalkPhase.FOLLOWING,
                lastEndedWalk = kept
            )
        )

        walks.onHikeDeleted(TRAIL)

        assertThat(walks.sessionState.value).isEqualTo(TrailWalkSessionState(lastEndedWalk = kept))
    }

    @Test
    fun aRedrawnTrailEndsItsWalkAndKeepsIt() = runTest {
        walks.startByHand(TRAIL)
        val walkId = walks.sessionState.value.walkId

        walks.onHikeRouteChanged(HikeId("another"), emptyList())
        assertThat(walks.sessionState.value.walkId).isEqualTo(walkId)

        walks.onHikeRouteChanged(TRAIL, emptyList())
        val ended = requireNotNull(walks.sessionState.value.lastEndedWalk)
        assertThat(ended.id).isEqualTo(walkId)
        assertThat(ended.endReason).isEqualTo(TrailWalkEndReason.ROUTE_CHANGED)
        assertThat(walks.sessionState.value.isWalkActive).isFalse()
    }

    private companion object {
        val TRAIL = HikeId("ridge-loop")
    }
}
