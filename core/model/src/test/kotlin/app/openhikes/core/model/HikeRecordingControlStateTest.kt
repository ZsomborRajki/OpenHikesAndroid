package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class HikeRecordingControlStateTest {
    private fun snapshot(isCapturingFixes: Boolean) = SharedRecordingSnapshot(
        sessionId = "rec-1",
        startedAtEpochMillis = 1_750_000_000_000L,
        distanceMeters = 1_200.0,
        pointCount = 12,
        polyline = emptyList(),
        isCapturingFixes = isCapturingFixes,
        updatedAtEpochMillis = 1_750_000_100_000L
    )

    @Test
    fun snapshotProjectionMapsIdleActiveAndPaused() {
        assertThat(HikeRecordingControlState.fromSnapshot(null)).isEqualTo(HikeRecordingControlState.IDLE)
        assertThat(HikeRecordingControlState.fromSnapshot(null).offersStart).isTrue()
        assertThat(HikeRecordingControlState.fromSnapshot(null).offersStop).isFalse()

        val active = HikeRecordingControlState.fromSnapshot(snapshot(isCapturingFixes = true))
        assertThat(active).isEqualTo(HikeRecordingControlState.RECORDING)
        assertThat(active.offersStop).isTrue()

        val paused = HikeRecordingControlState.fromSnapshot(snapshot(isCapturingFixes = false))
        assertThat(paused).isEqualTo(HikeRecordingControlState.PAUSED)
        assertThat(paused.offersStop).isTrue()
    }

    @Test
    fun phaseProjectionMapsBusyAndFailedSessionsAccurately() {
        assertThat(HikeRecordingControlState.fromPhase(RecordingPhase.IDLE, hasSession = false))
            .isEqualTo(HikeRecordingControlState.IDLE)
        assertThat(HikeRecordingControlState.fromPhase(RecordingPhase.WAITING_FOR_FIX, hasSession = true))
            .isEqualTo(HikeRecordingControlState.RECORDING)
        assertThat(HikeRecordingControlState.fromPhase(RecordingPhase.PAUSED, hasSession = true))
            .isEqualTo(HikeRecordingControlState.PAUSED)
        assertThat(HikeRecordingControlState.fromPhase(RecordingPhase.SAVING, hasSession = true))
            .isEqualTo(HikeRecordingControlState.BUSY)
        assertThat(HikeRecordingControlState.fromPhase(RecordingPhase.RECOVERING, hasSession = true))
            .isEqualTo(HikeRecordingControlState.BUSY)
        assertThat(HikeRecordingControlState.fromPhase(RecordingPhase.FAILED, hasSession = false))
            .isEqualTo(HikeRecordingControlState.IDLE)
        assertThat(HikeRecordingControlState.fromPhase(RecordingPhase.FAILED, hasSession = true))
            .isEqualTo(HikeRecordingControlState.PAUSED)
    }

    @Test
    fun failedFinalSaveWithKeptDraftOffersRetryRatherThanStop() {
        val saveFailed = HikeRecordingControlState.fromPhase(
            RecordingPhase.FAILED,
            hasSession = true,
            canRetrySave = true
        )

        assertThat(saveFailed).isEqualTo(HikeRecordingControlState.SAVE_FAILED)
        assertThat(saveFailed.offersStop).isFalse()
        assertThat(saveFailed.offersStart).isFalse()
    }
}
