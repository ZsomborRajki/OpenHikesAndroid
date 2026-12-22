package app.openhikes.core.location

import android.app.Application
import android.hardware.Sensor
import android.hardware.SensorManager
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.motion.MotionSensorAccess
import app.openhikes.core.common.motion.StepCountSensor
import app.openhikes.core.location.StepEvidenceRecording.Companion.AGREED
import app.openhikes.core.location.StepEvidenceRecording.Companion.LONG_EAST_MID
import app.openhikes.core.location.StepEvidenceRecording.Companion.assertDrewOnGpsAlone
import app.openhikes.core.location.StepEvidenceRecording.Companion.assertDrewTheLongEastBranch
import app.openhikes.core.model.PreparedRecording
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingRecoveryState
import app.openhikes.core.model.UserSettings
import app.openhikes.core.testing.FakeMotionSensorAccess
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.SensorBuilder

/**
 * When a recording reads step counts across its GPS gaps, through the recording controller: only
 * with Android's permission, Auto-Pause on, and the hiker's Continue on the explanation that names
 * this use, and only for the recording under way. Whatever stops it, the recording saves, on GPS
 * alone where it has no counts.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RecordingStepEvidenceConsentTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    /**
     * Without the physical activity permission the real counter never registers, on a phone with
     * a step counter or without one, and the save is exactly the one with no evidence source.
     */
    @Test
    fun withoutThePermissionNothingListensAndTheSaveIsGpsAlone() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val sensorManager = Shadows.shadowOf(app.getSystemService(SensorManager::class.java))
        val noEvidence = recordTheLongFork(source = { _, _ -> LocalFakeDistanceEvidenceSource() })

        for (hasCounter in listOf(false, true)) {
            if (hasCounter) {
                sensorManager.addSensor(SensorBuilder.newBuilder().setType(Sensor.TYPE_STEP_COUNTER).build())
            }
            val access = AndroidMotionSensorAccess(app)
            val shipped = recordTheLongFork(
                access = access,
                counter = { clock -> AndroidStepCountSensor(app, HikeClock(clock)) },
                onRecording = { assertThat(sensorManager.listeners).isEmpty() }
            )

            assertThat(access.isGranted.value).isFalse()
            assertThat(sensorManager.listeners).isEmpty()
            assertThat(shipped).isEqualTo(noEvidence)
            assertDrewOnGpsAlone(shipped)
        }
    }

    /**
     * A hiker who allowed the sensors when the explanation named Auto-Pause alone: Auto-Pause still
     * reads them, but nothing reads counts for the route until they agree to the explanation as it
     * is now.
     */
    @Test
    fun aHikerWhoAgreedToAutoPauseAloneGetsNoPathEvidence() = runTest {
        val shipped = recordTheLongFork(settings = AGREED.copy(motionDisclosureAcceptedVersion = 0))

        assertDrewOnGpsAlone(shipped)
    }

    @Test
    fun withAutoPauseOffNothingReadsCounts() = runTest {
        var listened = false
        val shipped = recordTheLongFork(
            settings = AGREED.copy(autoPauseEnabled = false),
            onRecording = { recording -> listened = listened || recording.sensor.isListening }
        )

        assertThat(listened).isFalse()
        assertDrewOnGpsAlone(shipped)
    }

    @Test
    fun withEveryAgreementTheCountsSettleTheFork() = runTest {
        assertDrewTheLongEastBranch(recordTheLongFork())
    }

    /**
     * Access withdrawn before Stop forgets the counts read so far: the save draws what GPS alone
     * draws, and granting access again brings none of them back.
     */
    @Test
    fun accessWithdrawnMidRecordingForgetsItsCounts() = runTest {
        val access = FakeMotionSensorAccess()
        val shipped = recordTheLongFork(
            access = access,
            beforeStop = { recording ->
                access.revoke()
                assertThat(recording.sensor.isListening).isFalse()
                access.grant()
                assertThat(recording.sensor.isListening).isTrue()
            }
        )

        assertDrewOnGpsAlone(shipped)
    }

    /** The process died while saving: the journal's recording saves on GPS alone, not failing. */
    @Test
    fun aRecordingStoppedAsTheProcessDiedSavesWithoutEvidence() = runTest {
        val clock = TestClock()
        val journalDirectory = tempFolder.newFolder()
        StepEvidenceRecording(this, journalDirectory, eastMid = LONG_EAST_MID, clock = clock).run {
            walkApproach()
            crossTheLongFork()
            journal.finish(atEpochMillis = clock.now().toEpochMilli())
            journal.close()
            close()
        }

        val relaunched = StepEvidenceRecording(this, journalDirectory, eastMid = LONG_EAST_MID, clock = clock)
        try {
            relaunched.controller.recoverOpenSession(automaticallyResume = true)

            assertThat(relaunched.controller.state.value.phase).isEqualTo(RecordingPhase.IDLE)
            assertDrewOnGpsAlone(relaunched.hikeRepository.lastFinalizedPrepared!!)
            assertThat(relaunched.sensor.startCount).isEqualTo(0)
        } finally {
            relaunched.close()
        }
    }

    /**
     * The process died mid-recording: the recording comes back and counts afresh, and the fork
     * crossed before the crash, whose counts died with the process, is drawn on GPS alone.
     */
    @Test
    fun aRecordingRecoveredAfterProcessDeathCountsOnlyFromItsReturn() = runTest {
        val clock = TestClock()
        val journalDirectory = tempFolder.newFolder()
        StepEvidenceRecording(this, journalDirectory, eastMid = LONG_EAST_MID, clock = clock).run {
            walkApproach()
            crossTheLongFork()
            journal.close()
            close()
        }

        val relaunched = StepEvidenceRecording(this, journalDirectory, eastMid = LONG_EAST_MID, clock = clock)
        try {
            relaunched.controller.recoverOpenSession(automaticallyResume = true)
            assertThat(relaunched.controller.state.value.recoveryState).isEqualTo(RecordingRecoveryState.Resumed)
            assertThat(relaunched.sensor.listenerCount).isEqualTo(1)
            relaunched.emitSteps()
            relaunched.walkOnNorth(fixes = 30)

            assertThat(relaunched.evidenceNow()).isEmpty()
            assertDrewOnGpsAlone(relaunched.stopAndPrepared())
        } finally {
            relaunched.close()
        }
    }

    /** Walks the approach, crosses the long fork with a count of its east branch, and stops. */
    private suspend fun TestScope.recordTheLongFork(
        settings: UserSettings = AGREED,
        access: MotionSensorAccess = FakeMotionSensorAccess(),
        counter: ((TestClock) -> StepCountSensor)? = null,
        source: ((TestClock, CoroutineDispatcher) -> RecordingDistanceEvidenceSource)? = null,
        onRecording: (StepEvidenceRecording) -> Unit = {},
        beforeStop: (StepEvidenceRecording) -> Unit = {}
    ): PreparedRecording {
        val clock = TestClock()
        val recording = StepEvidenceRecording(
            testScope = this,
            journalDirectory = File(tempFolder.newFolder(), "journal").apply { mkdirs() },
            eastMid = LONG_EAST_MID,
            settings = settings,
            access = access,
            clock = clock,
            counter = counter?.invoke(clock),
            source = source
        )
        try {
            recording.walkApproach()
            onRecording(recording)
            recording.crossTheLongFork { onRecording(recording) }
            beforeStop(recording)
            return recording.stopAndPrepared()
        } finally {
            recording.close()
        }
    }
}
