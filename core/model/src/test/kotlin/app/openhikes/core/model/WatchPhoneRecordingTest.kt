package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class WatchPhoneRecordingTest {
    private fun reading(
        state: WatchPhoneRecordingState = WatchPhoneRecordingState.RECORDING,
        elapsedSeconds: Double = 600.0,
        distanceMeters: Double = 1_250.4,
        updatedAt: Long = 1_000_000L
    ) = WatchPhoneRecording(
        state = state,
        elapsedSeconds = elapsedSeconds,
        distanceMeters = distanceMeters,
        trailName = "Thumsee Loop",
        updatedAtEpochMillis = updatedAt
    )

    @Test
    fun phasesWithoutARunningHikeReadAsIdleFromTheWrist() {
        assertThat(WatchPhoneRecordingState.fromPhase(RecordingPhase.WAITING_FOR_FIX, hasSession = true))
            .isEqualTo(WatchPhoneRecordingState.RECORDING)
        assertThat(WatchPhoneRecordingState.fromPhase(RecordingPhase.RECORDING, hasSession = true))
            .isEqualTo(WatchPhoneRecordingState.RECORDING)
        assertThat(WatchPhoneRecordingState.fromPhase(RecordingPhase.PAUSED, hasSession = true))
            .isEqualTo(WatchPhoneRecordingState.PAUSED)
        listOf(RecordingPhase.SAVING, RecordingPhase.RECOVERING, RecordingPhase.FAILED, RecordingPhase.IDLE)
            .forEach { phase ->
                assertThat(WatchPhoneRecordingState.fromPhase(phase, hasSession = true))
                    .isEqualTo(WatchPhoneRecordingState.IDLE)
            }
        assertThat(WatchPhoneRecordingState.fromPhase(RecordingPhase.RECORDING, hasSession = false))
            .isEqualTo(WatchPhoneRecordingState.IDLE)
    }

    @Test
    fun figuresIgnoreTheClockAndSubMeterDriftButNotWhatAHikerSees() {
        val base = reading()
        assertThat(base.matchesFigures(base.copy(elapsedSeconds = 900.0, updatedAtEpochMillis = 2_000_000L))).isTrue()
        assertThat(base.matchesFigures(base.copy(distanceMeters = 1_250.9))).isTrue()
        assertThat(base.matchesFigures(base.copy(distanceMeters = 1_251.2))).isFalse()
        assertThat(base.matchesFigures(base.copy(state = WatchPhoneRecordingState.PAUSED))).isFalse()
        assertThat(base.matchesFigures(base.copy(isTrailNameStale = true))).isFalse()
        assertThat(base.matchesFigures(base.copy(distanceUnit = DistanceUnit.IMPERIAL))).isFalse()
    }

    @Test
    fun anOlderReadingNeverReplacesANewerOne() {
        val newer = reading(updatedAt = 2_000L)
        val older = reading(state = WatchPhoneRecordingState.PAUSED, updatedAt = 1_000L)

        assertThat(older.reading(holding = newer)).isSameInstanceAs(newer)
        assertThat(newer.reading(holding = older)).isSameInstanceAs(newer)
        assertThat(older.reading(holding = null)).isSameInstanceAs(older)
    }

    @Test
    fun theWatchRunsTheClockFromArrivalOnlyWhileRecording() {
        val held = HeldPhoneRecording(reading(elapsedSeconds = 600.0), receivedAtMonotonicMillis = 50_000L)

        assertThat(held.elapsedSecondsAt(80_000L)).isEqualTo(630.0)
        assertThat(held.elapsedSecondsAt(40_000L)).isEqualTo(600.0)
        assertThat(held.clockAnchorMonotonicMillis).isEqualTo(-550_000L)

        val paused = held.copy(recording = held.recording.copy(state = WatchPhoneRecordingState.PAUSED))
        assertThat(paused.elapsedSecondsAt(80_000L)).isEqualTo(600.0)
        assertThat(paused.clockAnchorMonotonicMillis).isNull()
    }

    @Test
    fun aReadingTheKeepaliveStoppedRenewingExpires() {
        val held = HeldPhoneRecording(reading(), receivedAtMonotonicMillis = 0L)

        assertThat(held.isExpiredAt(HeldPhoneRecording.EXPIRY_MILLIS - 1)).isFalse()
        assertThat(held.isExpiredAt(HeldPhoneRecording.EXPIRY_MILLIS)).isTrue()
        assertThat(HeldPhoneRecording.EXPIRY_MILLIS).isGreaterThan(2 * WatchMirrorPublication.KEEPALIVE_MILLIS)
    }
}
