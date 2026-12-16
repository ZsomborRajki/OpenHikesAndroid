package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class WalkSwitchPromptStateTest {
    private val trailA = HikeId("trail-a")
    private val trailB = HikeId("trail-b")
    private val walkA = AskedWalkKey(trailA, 1_000L)
    private val walkBSameTrail = AskedWalkKey(trailA, 2_000L)
    private val walkBOtherTrail = AskedWalkKey(trailB, 2_000L)

    @Test
    fun endWalkPromptRejectsStaleDoubleConfirmAndPreservesNewerWalk() {
        val asking = EndWalkForRecordingPromptState().openAsk(walkA, "Ridge Loop")
        assertThat(asking.isShowingDialog).isTrue()
        assertThat(asking.isStillAskedFor(walkA)).isTrue()
        assertThat(asking.isStillAskedFor(walkBSameTrail)).isFalse()

        val (inFlight, confirmed) = asking.beginConfirm(walkA)
        assertThat(confirmed).isEqualTo(walkA)
        assertThat(inFlight.isShowingDialog).isFalse()

        // Double confirmation and re-opening for the same in-flight walk are ignored.
        val (_, duplicate) = inFlight.beginConfirm(walkA)
        assertThat(duplicate).isNull()
        assertThat(inFlight.openAsk(walkA, "Ridge Loop").isShowingDialog).isFalse()

        // Opening for a replacement walk on the same trail succeeds without losing A's lock.
        val askingB = inFlight.openAsk(walkBSameTrail, "Ridge Loop")
        assertThat(askingB.isShowingDialog).isTrue()
        assertThat(askingB.isStillAskedFor(walkBSameTrail)).isTrue()

        // A stale completion for A clears A's lock while keeping B's prompt intact.
        val afterStaleA = askingB.finishInFlight(walkA)
        assertThat(afterStaleA.isStillAskedFor(walkBSameTrail)).isTrue()
        assertThat(afterStaleA.inFlightWalks).isEmpty()
    }

    @Test
    fun endWalkPromptRefusalAllowsRetryAndRejectsReplacedWalk() {
        val refused = EndWalkForRecordingPromptState()
            .openAsk(walkA, "Ridge Loop")
            .beginConfirm(walkA)
            .first
            .showRefused(walkA, "Ridge Loop")
        assertThat(refused.isRefused).isTrue()
        assertThat(refused.isShowingDialog).isTrue()

        val (retrying, target) = refused.beginConfirm(walkA, expectedWalk = walkA)
        assertThat(target).isEqualTo(walkA)
        assertThat(retrying.isShowingDialog).isFalse()

        val (_, staleSameTrail) = refused.beginConfirm(walkBSameTrail, expectedWalk = walkA)
        assertThat(staleSameTrail).isNull()

        val (_, staleOtherTrail) = refused.beginConfirm(walkBOtherTrail)
        assertThat(staleOtherTrail).isNull()
        assertThat(refused.syncActiveWalk(null).isShowingDialog).isFalse()
    }

    @Test
    fun offTrailSwitchPromptTracksInFlightAndRefusalPerWalkKey() {
        val inFlight = OffTrailSwitchPromptState().beginInFlight(walkA)
        assertThat(walkA in inFlight.inFlightWalks).isTrue()

        val refused = inFlight.showRefused(walkA, "Ridge Loop")
        assertThat(refused.refusedWalk).isEqualTo(walkA)
        assertThat(walkA in refused.inFlightWalks).isFalse()

        assertThat(refused.syncActiveWalk(walkBSameTrail).refusedWalk).isNull()
        assertThat(refused.clearFor(walkBSameTrail).refusedWalk).isEqualTo(walkA)
        assertThat(refused.clearFor(walkA).refusedWalk).isNull()
    }
}
