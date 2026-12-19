package app.openhikes.core.location

import app.openhikes.core.model.RecordingPhase
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The step-count distance evidence reads the counter only once the recording's sensors have
 * started, after its foreground service is confirmed: a recording says it is capturing a moment
 * before that, and a service Android refuses to start (a start from the background) must leave
 * the counter unread, as it does Auto-Pause's. On a phone the controller's collectors run on
 * other threads while the service starts; here the engine runs on a standard test dispatcher and
 * the service start runs whatever is queued, so they get the same chance.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RecordingStepEvidenceServiceStartTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun aStartWhoseServiceIsRefusedNeverRegistersTheCounter() = runTest {
        val recording =
            StepEvidenceRecording(
                this,
                tempFolder.newFolder("journal"),
                dispatcher = StandardTestDispatcher(testScheduler)
            )
        recording.serviceBridge.nextEnsureStartedError = IllegalStateException("Not allowed in background")
        recording.serviceBridge.onEnsureStarted = { testScheduler.runCurrent() }

        recording.controller.start()
        runCurrent()

        assertThat(recording.controller.state.value.phase).isEqualTo(RecordingPhase.FAILED)
        assertThat(recording.sensor.startCount).isEqualTo(0)
        assertThat(recording.sensor.isListening).isFalse()
        recording.close()
    }

    @Test
    fun aResumeWhoseServiceIsRefusedNeverRegistersTheCounterAgain() = runTest {
        val recording =
            StepEvidenceRecording(
                this,
                tempFolder.newFolder("journal"),
                dispatcher = StandardTestDispatcher(testScheduler)
            )
        recording.controller.start()
        runCurrent()
        assertThat(recording.sensor.isListening).isTrue()
        recording.controller.pause()
        runCurrent()
        assertThat(recording.sensor.isListening).isFalse()
        val startsBefore = recording.sensor.startCount
        recording.serviceBridge.nextEnsureStartedError = IllegalStateException("Not allowed in background")
        recording.serviceBridge.onEnsureStarted = { testScheduler.runCurrent() }

        recording.controller.resume()
        runCurrent()

        assertThat(recording.sensor.startCount).isEqualTo(startsBefore)
        assertThat(recording.sensor.isListening).isFalse()
        recording.close()
    }

    @Test
    fun aStartWhoseServiceStartsReadsTheCounter() = runTest {
        val recording = StepEvidenceRecording(this, tempFolder.newFolder("journal"))

        recording.controller.start()

        assertThat(recording.sensor.isListening).isTrue()
        recording.close()
    }
}
