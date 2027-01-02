package app.openhikes.shell

import app.openhikes.core.location.RecordingSessionState
import app.openhikes.core.location.TrailWalkSessionState
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RecordingFailure
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.model.UserSettings
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Test

class ScreenWakeTest {
    private val switchOn = flowOf(UserSettings(keepScreenAwake = true))

    @Test
    fun aRecordingOrAWalkHoldsTheDisplayPausedOrNot() = runTest {
        for (phase in listOf(RecordingPhase.WAITING_FOR_FIX, RecordingPhase.RECORDING, RecordingPhase.PAUSED)) {
            assertThat(holds(recording = recording(phase))).isTrue()
        }
        for (phase in TrailWalkPhase.entries) assertThat(holds(walk = walk(phase))).isTrue()
    }

    @Test
    fun nothingUnderWayOrTheSwitchOffLeavesTheDisplayAlone() = runTest {
        assertThat(holds()).isFalse()
        val off = flowOf(UserSettings())
        assertThat(holds(off, recording(RecordingPhase.RECORDING), walk(TrailWalkPhase.FOLLOWING))).isFalse()
    }

    @Test
    fun aRecordingThatNeverRanIsNotUnderWay() = runTest {
        val lookingForOne = RecordingSessionState(phase = RecordingPhase.RECOVERING)
        val refused = recording(RecordingPhase.FAILED).copy(hasRun = false, failure = RecordingFailure.LocationDenied)
        for (state in listOf(lookingForOne, refused, refused.copy(phase = RecordingPhase.PAUSED, failure = null))) {
            assertThat(holds(recording = state)).isFalse()
        }
    }

    @Test
    fun settingsThatCannotBeReadAreTheDefaultsWithTheSwitchOff() = runTest {
        val unreadable = flow<UserSettings> { throw IOException("unreadable") }
        assertThat(holds(unreadable, recording(RecordingPhase.RECORDING))).isFalse()
    }

    private suspend fun holds(
        settings: Flow<UserSettings> = switchOn,
        recording: RecordingSessionState = RecordingSessionState(),
        walk: TrailWalkSessionState = TrailWalkSessionState()
    ): Boolean = screenOnWhileUnderWay(settings, flowOf(recording), flowOf(walk)).first()

    private fun recording(phase: RecordingPhase) =
        RecordingSessionState(phase = phase, sessionId = "recording", hasRun = true)

    private fun walk(phase: TrailWalkPhase) = TrailWalkSessionState(
        walkedHikeId = HikeId("trail"),
        phase = phase,
        walkStartedAtEpochMillis = 1L
    )
}
