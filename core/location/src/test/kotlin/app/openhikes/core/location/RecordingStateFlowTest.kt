package app.openhikes.core.location

import app.openhikes.core.model.ActivityHaptic
import app.openhikes.core.model.ActivityHapticCue
import app.openhikes.core.model.RecordingFailure
import app.openhikes.core.model.RecordingPhase
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * The recording's haptic cue is numbered as each phase is written, so the state a conflated
 * collector finally reads carries the right cue even when it never saw the phases in between.
 */
class RecordingStateFlowTest {
    private val state = RecordingStateFlow()

    @Test
    fun aSaveWhoseSavingPhaseNobodySawIsStillASaveAndNeverADiscard() {
        write(RecordingPhase.RECORDING)
        val started = state.value.hapticCue

        write(RecordingPhase.SAVING)
        state.value = RecordingSessionState()

        assertThat(state.value.hapticCue)
            .isEqualTo(ActivityHapticCue(serial = checkNotNull(started).serial + 1, haptic = ActivityHaptic.SAVED))
    }

    @Test
    fun endingWithoutASaveIsADiscard() {
        write(RecordingPhase.WAITING_FOR_FIX)
        write(RecordingPhase.PAUSED)
        state.value = RecordingSessionState()

        assertThat(state.value.hapticCue?.haptic).isEqualTo(ActivityHaptic.DISCARDED)
        assertThat(state.value.hapticCue?.serial).isEqualTo(3L)
    }

    @Test
    fun aRecordingRestoredAtLaunchIsSilentWhereverItLands() {
        write(RecordingPhase.RECOVERING)
        write(RecordingPhase.RECORDING)
        assertThat(state.value.hapticCue).isNull()

        val paused = RecordingStateFlow()
        paused.value = RecordingSessionState(phase = RecordingPhase.RECOVERING)
        paused.value = RecordingSessionState(phase = RecordingPhase.PAUSED, sessionId = "s")
        assertThat(paused.value.hapticCue).isNull()
    }

    @Test
    fun aStopThatARecoveryFinishesSavesSilentlyButItsFailureIsFelt() {
        write(RecordingPhase.RECOVERING)
        write(RecordingPhase.SAVING)
        state.value = RecordingSessionState()
        assertThat(state.value.hapticCue).isNull()

        write(RecordingPhase.RECOVERING)
        write(RecordingPhase.SAVING)
        state.value = state.value.copy(phase = RecordingPhase.FAILED, failure = RecordingFailure.Save("full"))
        assertThat(state.value.hapticCue?.haptic).isEqualTo(ActivityHaptic.FAILED)

        // Try Again is the hiker's, and its save is felt.
        write(RecordingPhase.SAVING)
        state.value = RecordingSessionState()
        assertThat(state.value.hapticCue?.haptic).isEqualTo(ActivityHaptic.SAVED)
    }

    @Test
    fun aSecondRecordingRightAfterTheFirstIsNumberedAgainAndWritesThatChangeNothingCarryTheCue() {
        write(RecordingPhase.RECORDING)
        write(RecordingPhase.SAVING)
        state.value = RecordingSessionState()
        write(RecordingPhase.WAITING_FOR_FIX)
        assertThat(state.value.hapticCue).isEqualTo(ActivityHapticCue(serial = 3L, haptic = ActivityHaptic.BEGAN))

        // A write from a snapshot taken before the start, and one that is not a phase change,
        // keep the cue rather than take it back.
        state.value = RecordingSessionState(
            phase = RecordingPhase.WAITING_FOR_FIX,
            sessionId = "s",
            draftTitle = "Thumsee"
        )
        assertThat(state.value.hapticCue).isEqualTo(ActivityHapticCue(serial = 3L, haptic = ActivityHaptic.BEGAN))
    }

    private fun write(phase: RecordingPhase) {
        state.value = state.value.copy(phase = phase, sessionId = "s")
    }
}
