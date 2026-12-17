package app.openhikes.core.location

import app.cash.turbine.test
import app.openhikes.core.model.ActivityHaptic
import app.openhikes.core.model.ActivityHapticCue
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RecordingEnergyProfile
import app.openhikes.core.model.RecordingFailure
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.TrailWalkPhase
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.runTest
import org.junit.Test

class ActivityHapticsTest {
    private val recording = RecordingStateFlow()
    private val walk = MutableStateFlow(TrailWalkSessionState())

    @Test
    fun eachConfirmedRecordingChangeIsFeltOnceIncludingAutoPauseAndARejectedSave() = runTest {
        activityHaptics(recording, walk).test {
            setPhase(RecordingPhase.WAITING_FOR_FIX)
            assertThat(awaitItem()).isEqualTo(ActivityHaptic.BEGAN)
            setPhase(RecordingPhase.RECORDING)
            assertThat(awaitItem()).isEqualTo(ActivityHaptic.TRACKING_BEGAN)
            recording.value = recording.value.copy(phase = RecordingPhase.PAUSED, isAutoPaused = true)
            assertThat(awaitItem()).isEqualTo(ActivityHaptic.PAUSED)
            recording.value = recording.value.copy(phase = RecordingPhase.RECORDING, isAutoPaused = false)
            assertThat(awaitItem()).isEqualTo(ActivityHaptic.RESUMED)
            setPhase(RecordingPhase.SAVING)
            recording.value = recording.value.copy(
                phase = RecordingPhase.FAILED,
                failure = RecordingFailure.Save("full")
            )
            assertThat(awaitItem()).isEqualTo(ActivityHaptic.FAILED)
            // Try Again saves it.
            setPhase(RecordingPhase.SAVING)
            recording.value = RecordingSessionState()
            assertThat(awaitItem()).isEqualTo(ActivityHaptic.SAVED)
            expectNoEvents()
        }
    }

    @Test
    fun stateThatIsNotAPhaseChangeIsNeverFelt() = runTest {
        recording.value = RecordingSessionState(phase = RecordingPhase.RECORDING, sessionId = "s")
        activityHaptics(recording, walk).test {
            recording.value = recording.value.copy(energyProfile = RecordingEnergyProfile.PausedWatch)
            recording.value = recording.value.copy(draftTitle = "Thumsee")
            walk.update { it.copy(walkedHikeTitle = "Thumsee", isJunctionWarningsEnabled = true) }
            expectNoEvents()
        }
    }

    @Test
    fun reconnectingToAnActiveSessionReplaysNothing() = runTest {
        // What a rotation, a return to the app, or a relaunch finds: a paused recording, a walk
        // under way, and the cue of the last walk change already played.
        recording.value = RecordingSessionState(phase = RecordingPhase.PAUSED, sessionId = "s")
        walk.value = walkState(TrailWalkPhase.FOLLOWING, cue = ActivityHapticCue(4L, ActivityHaptic.RESUMED))
        activityHaptics(recording, walk).test {
            expectNoEvents()
            setPhase(RecordingPhase.RECORDING)
            assertThat(awaitItem()).isEqualTo(ActivityHaptic.RESUMED)
            expectNoEvents()
        }
    }

    @Test
    fun aWalkIsFeltByItsNumberedCueAndNotByItsPhase() = runTest {
        activityHaptics(recording, walk).test {
            // The phase alone, as a walk restored at launch or ended by a deleted hike moves it.
            walk.value = walkState(TrailWalkPhase.FOLLOWING, cue = null)
            walk.value = TrailWalkSessionState()
            expectNoEvents()

            walk.value = walkState(TrailWalkPhase.FOLLOWING, cue = ActivityHapticCue(1L, ActivityHaptic.BEGAN))
            assertThat(awaitItem()).isEqualTo(ActivityHaptic.BEGAN)
            // Published again with other news: the same cue, not felt again.
            walk.update { it.copy(isJunctionWarningsEnabled = true) }
            // A refused pause leaves the walk following and is felt as a refusal.
            walk.update { it.copy(hapticCue = ActivityHapticCue(2L, ActivityHaptic.FAILED)) }
            assertThat(awaitItem()).isEqualTo(ActivityHaptic.FAILED)
            // A walk too short to keep: the same feeling twice in a row still counts twice.
            walk.value = walkState(TrailWalkPhase.FOLLOWING, cue = ActivityHapticCue(3L, ActivityHaptic.DISCARDED))
            walk.value = walkState(TrailWalkPhase.FOLLOWING, cue = ActivityHapticCue(4L, ActivityHaptic.DISCARDED))
            assertThat(awaitItem()).isEqualTo(ActivityHaptic.DISCARDED)
            assertThat(awaitItem()).isEqualTo(ActivityHaptic.DISCARDED)
            expectNoEvents()
        }
    }

    private fun setPhase(phase: RecordingPhase) {
        recording.value = recording.value.copy(phase = phase, sessionId = "s")
    }

    private fun walkState(phase: TrailWalkPhase, cue: ActivityHapticCue?) = TrailWalkSessionState(
        walkedHikeId = HikeId("thumsee"),
        phase = phase,
        walkStartedAtEpochMillis = 1L,
        hapticCue = cue
    )
}
