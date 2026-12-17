package app.openhikes.core.model

import app.openhikes.core.model.ActivityHaptic.Companion.forRecording
import app.openhikes.core.model.RecordingPhase.FAILED
import app.openhikes.core.model.RecordingPhase.IDLE
import app.openhikes.core.model.RecordingPhase.PAUSED
import app.openhikes.core.model.RecordingPhase.RECORDING
import app.openhikes.core.model.RecordingPhase.RECOVERING
import app.openhikes.core.model.RecordingPhase.SAVING
import app.openhikes.core.model.RecordingPhase.WAITING_FOR_FIX
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ActivityHapticTest {
    @Test
    fun startFirstFixPauseAndResumeAreEachFelt() {
        assertThat(forRecording(IDLE, WAITING_FOR_FIX)).isEqualTo(ActivityHaptic.BEGAN)
        assertThat(forRecording(WAITING_FOR_FIX, RECORDING)).isEqualTo(ActivityHaptic.TRACKING_BEGAN)
        // Auto-pause moves the same phase a Pause tap does.
        assertThat(forRecording(RECORDING, PAUSED)).isEqualTo(ActivityHaptic.PAUSED)
        assertThat(forRecording(PAUSED, RECORDING)).isEqualTo(ActivityHaptic.RESUMED)
        // Paused before the first fix, and resumed into waiting for one.
        assertThat(forRecording(WAITING_FOR_FIX, PAUSED)).isEqualTo(ActivityHaptic.PAUSED)
        assertThat(forRecording(PAUSED, WAITING_FOR_FIX)).isEqualTo(ActivityHaptic.RESUMED)
        // A start that carries a walk's points draws at once.
        assertThat(forRecording(IDLE, RECORDING)).isEqualTo(ActivityHaptic.BEGAN)
    }

    @Test
    fun aSaveIsToldFromADiscardByPassingThroughSaving() {
        assertThat(forRecording(RECORDING, SAVING)).isNull()
        assertThat(forRecording(PAUSED, SAVING)).isNull()
        assertThat(forRecording(SAVING, IDLE)).isEqualTo(ActivityHaptic.SAVED)
        assertThat(forRecording(RECORDING, IDLE)).isEqualTo(ActivityHaptic.DISCARDED)
        assertThat(forRecording(PAUSED, IDLE)).isEqualTo(ActivityHaptic.DISCARDED)
        assertThat(forRecording(WAITING_FOR_FIX, IDLE)).isEqualTo(ActivityHaptic.DISCARDED)
    }

    @Test
    fun aRejectedSaveOrRefusedChangeIsFeltAsAFailureFromAnywhere() {
        assertThat(forRecording(SAVING, FAILED)).isEqualTo(ActivityHaptic.FAILED)
        assertThat(forRecording(RECORDING, FAILED)).isEqualTo(ActivityHaptic.FAILED)
        assertThat(forRecording(IDLE, FAILED)).isEqualTo(ActivityHaptic.FAILED)
        assertThat(forRecording(RECOVERING, FAILED)).isEqualTo(ActivityHaptic.FAILED)
        // Trying again after a failure starts again.
        assertThat(forRecording(FAILED, WAITING_FOR_FIX)).isEqualTo(ActivityHaptic.BEGAN)
    }

    @Test
    fun recoveryRetryingASaveAndAcknowledgingAFailureAreSilent() {
        RecordingPhase.entries.forEach { phase ->
            assertThat(forRecording(phase, phase)).isNull()
            assertThat(forRecording(phase, RECOVERING)).isNull()
            if (phase != FAILED) assertThat(forRecording(RECOVERING, phase)).isNull()
        }
        assertThat(forRecording(IDLE, PAUSED)).isNull()
        assertThat(forRecording(FAILED, SAVING)).isNull()
        assertThat(forRecording(FAILED, PAUSED)).isNull()
        assertThat(forRecording(FAILED, IDLE)).isNull()
    }
}
