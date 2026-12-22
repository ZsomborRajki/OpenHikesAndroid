package app.openhikes.core.location

import app.openhikes.core.model.RecordingPhase
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class RecordingSessionStateTest {
    @Test
    fun capturingFixesAndStoppableAlwaysRequireActiveSession() {
        for (phase in RecordingPhase.entries) {
            val withoutSession = RecordingSessionState(phase = phase, sessionId = null)
            assertThat(withoutSession.isCapturingFixes).isFalse()
            assertThat(withoutSession.isStoppable).isFalse()
            if (phase != RecordingPhase.RECOVERING) {
                assertThat(withoutSession.isActive).isFalse()
            }

            val withSession = RecordingSessionState(phase = phase, sessionId = "session-1")
            assertThat(withSession.isActive).isEqualTo(phase != RecordingPhase.IDLE)
            assertThat(withSession.isCapturingFixes).isEqualTo(
                phase == RecordingPhase.WAITING_FOR_FIX || phase == RecordingPhase.RECORDING
            )
            assertThat(withSession.isStoppable).isEqualTo(
                phase == RecordingPhase.WAITING_FOR_FIX ||
                    phase == RecordingPhase.RECORDING ||
                    phase == RecordingPhase.PAUSED
            )
            if (withSession.isCapturingFixes) {
                assertThat(withSession.isActive).isTrue()
            }
        }
    }

    @Test
    fun aRecordingIsHeldOnlyWithASessionSoNotWhileALaunchLooksForOne() {
        for (phase in RecordingPhase.entries) {
            assertThat(RecordingSessionState(phase = phase, sessionId = null).holdsRecording).isFalse()
            assertThat(RecordingSessionState(phase = phase, sessionId = "session-1").holdsRecording)
                .isEqualTo(phase != RecordingPhase.IDLE)
        }
    }
}
