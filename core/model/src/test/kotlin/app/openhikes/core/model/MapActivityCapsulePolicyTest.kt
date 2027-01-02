package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class MapActivityCapsulePolicyTest {
    private val trail = HikeId("trail-1")
    private val other = HikeId("trail-2")

    @Test
    fun nothingUnderWayProducesNoCapsule() {
        assertThat(resolve()).isNull()
        assertThat(resolve(hikeOnTop = trail)).isNull()
    }

    @Test
    fun recordingStandsInCapsuleOnEveryScreenExceptItsOwn() {
        assertThat(resolve(recordingActive = true)).isEqualTo(MapActivity.Recording)
        assertThat(resolve(recordingActive = true, hikeOnTop = other)).isEqualTo(MapActivity.Recording)
        assertThat(resolve(recordingActive = true, recordingOnTop = true)).isNull()
    }

    @Test
    fun walkStandsInCapsuleOnEveryScreenExceptItsOwnTrail() {
        assertThat(resolve(walkedHikeId = trail)).isEqualTo(MapActivity.Walk(trail))
        assertThat(resolve(walkedHikeId = trail, hikeOnTop = other)).isEqualTo(MapActivity.Walk(trail))
        assertThat(resolve(walkedHikeId = trail, hikeOnTop = trail)).isNull()
    }

    @Test
    fun recordingAlwaysOutranksWalk() {
        assertThat(
            resolve(recordingActive = true, walkedHikeId = trail, hikeOnTop = trail)
        ).isEqualTo(MapActivity.Recording)
        assertThat(
            resolve(recordingActive = true, recordingOnTop = true, walkedHikeId = trail)
        ).isNull()
    }

    @Test
    fun recordingPauseControlFollowsPhaseAndSessionExistence() {
        assertThat(MapActivityCapsulePolicy.pauseControl(RecordingPhase.WAITING_FOR_FIX, hasSession = false)).isNull()
        assertThat(MapActivityCapsulePolicy.pauseControl(RecordingPhase.WAITING_FOR_FIX, hasSession = true))
            .isEqualTo(CapsulePauseControl.PAUSE)
        assertThat(MapActivityCapsulePolicy.pauseControl(RecordingPhase.RECORDING, hasSession = true))
            .isEqualTo(CapsulePauseControl.PAUSE)
        assertThat(MapActivityCapsulePolicy.pauseControl(RecordingPhase.PAUSED, hasSession = true))
            .isEqualTo(CapsulePauseControl.RESUME)
        assertThat(MapActivityCapsulePolicy.pauseControl(RecordingPhase.IDLE, hasSession = false)).isNull()
        assertThat(MapActivityCapsulePolicy.pauseControl(RecordingPhase.RECOVERING, hasSession = false)).isNull()
        assertThat(MapActivityCapsulePolicy.pauseControl(RecordingPhase.SAVING, hasSession = true)).isNull()
        assertThat(MapActivityCapsulePolicy.pauseControl(RecordingPhase.FAILED, hasSession = true)).isNull()
    }

    @Test
    fun walkPauseControlFollowsWalkPhase() {
        assertThat(MapActivityCapsulePolicy.pauseControl(TrailWalkPhase.FOLLOWING))
            .isEqualTo(CapsulePauseControl.PAUSE)
        assertThat(MapActivityCapsulePolicy.pauseControl(TrailWalkPhase.PAUSED))
            .isEqualTo(CapsulePauseControl.RESUME)
        assertThat(MapActivityCapsulePolicy.pauseControl(null)).isNull()
    }

    @Test
    fun resolveControlsHidesStopAndPauseWhenRecordingIsNotStoppable() {
        val controls = MapActivityCapsulePolicy.resolveControls(
            recordingActive = true,
            recordingOnTop = false,
            recordingPhase = RecordingPhase.SAVING,
            recordingStoppable = false,
            recordingHasSession = true,
            walkedHikeId = null,
            walkPhase = null,
            hikeOnTop = null,
            recordingSessionId = "session-1"
        )
        assertThat(controls).isEqualTo(
            MapActivityCapsuleControls(
                activity = MapActivity.Recording,
                offersStop = false,
                pause = null,
                recordingSessionId = "session-1"
            )
        )
    }

    @Test
    fun resolveControlsBuildsWalkStopAndResumeControlsWithWalkKey() {
        val controls = MapActivityCapsulePolicy.resolveControls(
            recordingActive = false,
            recordingOnTop = false,
            recordingPhase = RecordingPhase.IDLE,
            recordingStoppable = false,
            recordingHasSession = false,
            walkedHikeId = trail,
            walkPhase = TrailWalkPhase.PAUSED,
            hikeOnTop = other,
            walkStartedAtEpochMillis = 4_200L
        )
        assertThat(controls).isEqualTo(
            MapActivityCapsuleControls(
                activity = MapActivity.Walk(trail),
                offersStop = true,
                pause = CapsulePauseControl.RESUME,
                walkKey = AskedWalkKey(trail, 4_200L)
            )
        )
    }

    @Test
    fun recordingStopPromptGuardsAgainstStaleSessionsAndPreservesSessionAcrossDiscardInstead() {
        val initial = RecordingStopPromptState().openForName(sessionId = "session-1", offeredTitle = "Morning Hike")
        assertThat(initial.step).isEqualTo(RecordingStopStep.ASK_NAME)
        assertThat(initial.nameDraft).isEqualTo("Morning Hike")
        assertThat(initial.isStillAskedFor("session-1")).isTrue()
        assertThat(initial.isStillAskedFor("session-2")).isFalse()
        assertThat(initial.isStillAskedFor(null)).isFalse()

        val renamed = initial.updateNameDraft("Summit Loop")
        assertThat(renamed.nameDraft).isEqualTo("Summit Loop")
        assertThat(renamed.offeredTitle).isEqualTo("Morning Hike")

        val confirmingDiscard = renamed.discardInstead()
        assertThat(confirmingDiscard.step).isNull()
        assertThat(confirmingDiscard.isConfirmingDiscard).isTrue()
        assertThat(confirmingDiscard.isStillAskedFor("session-1")).isTrue()
        assertThat(confirmingDiscard.isStillAskedFor("session-2")).isFalse()

        val dismissed = confirmingDiscard.dismiss()
        assertThat(dismissed.isShowingAnyDialog).isFalse()
        assertThat(dismissed.isStillAskedFor("session-1")).isFalse()
    }

    @Test
    fun aRecordingQuestionGoesOnceItsAnswerCanDoNothing() {
        val naming = RecordingStopPromptState().openForName(sessionId = "session-1", offeredTitle = "Morning Hike")
        assertThat(naming.whileAnswerable("session-1", isStoppable = true)).isEqualTo(naming)
        assertThat(naming.whileAnswerable("session-1", isStoppable = false).isShowingAnyDialog).isFalse()
        assertThat(naming.whileAnswerable("session-2", isStoppable = true).isShowingAnyDialog).isFalse()

        // Discard still works after a Stop that failed.
        val discarding = naming.discardInstead()
        assertThat(discarding.whileAnswerable("session-1", isStoppable = false)).isEqualTo(discarding)
        assertThat(discarding.whileAnswerable(null, isStoppable = false).isShowingAnyDialog).isFalse()
    }

    @Test
    fun walkEndPromptGuardsAgainstReplacedWalkEvenOnSameTrail() {
        val firstWalk = AskedWalkKey(hikeId = trail, startedAtEpochMillis = 1_000L)
        val secondWalkSameTrail = AskedWalkKey(hikeId = trail, startedAtEpochMillis = 9_000L)
        val otherTrailWalk = AskedWalkKey(hikeId = other, startedAtEpochMillis = 1_000L)

        val asking = WalkEndPromptState().openAskEnd(firstWalk)
        assertThat(asking.isAskingEnd).isTrue()
        assertThat(asking.isStillAskedFor(firstWalk)).isTrue()
        assertThat(asking.isStillAskedFor(secondWalkSameTrail)).isFalse()
        assertThat(asking.isStillAskedFor(otherTrailWalk)).isFalse()
        assertThat(asking.isStillAskedFor(null)).isFalse()

        val refused = asking.showEndRefused()
        assertThat(refused.isAskingEnd).isFalse()
        assertThat(refused.isEndRefused).isTrue()
        assertThat(refused.isStillAskedFor(firstWalk)).isFalse()

        val phaseRefused = refused.dismissEndRefused().showRefusedPhase(TrailWalkPhase.PAUSED)
        assertThat(phaseRefused.refusedPhase).isEqualTo(TrailWalkPhase.PAUSED)
        assertThat(phaseRefused.dismissRefusedPhase().isShowingAnyDialog).isFalse()
    }

    private fun resolve(
        recordingActive: Boolean = false,
        recordingOnTop: Boolean = false,
        walkedHikeId: HikeId? = null,
        hikeOnTop: HikeId? = null
    ): MapActivity? = MapActivityCapsulePolicy.resolveActivity(
        recordingActive = recordingActive,
        recordingOnTop = recordingOnTop,
        walkedHikeId = walkedHikeId,
        hikeOnTop = hikeOnTop
    )
}
