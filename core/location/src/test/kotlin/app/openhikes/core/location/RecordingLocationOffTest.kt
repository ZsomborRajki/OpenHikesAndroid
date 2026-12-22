package app.openhikes.core.location

import android.app.Notification
import android.provider.Settings
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingPointFlags
import app.openhikes.core.model.ThermalSeverity
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.time.Duration
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Location switched off on the phone under a recording, and switched on again. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RecordingLocationOffTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val journalDir: File by lazy { tempFolder.newFolder("journal") }
    private val clock = TestClock()

    @Test
    fun aRecordingWaitsForLocationSaysSoAndGoesOnByItselfOnceItIsBack() = recording {
        walkThreePoints()
        val walked = controller.stats.value.distanceMeters
        val servicesStarted = serviceBridge.ensureStartedCount

        locationFeed.isLocationOn = false
        passes(Duration.ofSeconds(4))

        assertThat(controller.state.value.phase).isEqualTo(RecordingPhase.PAUSED)
        assertThat(controller.state.value.isLocationOff).isTrue()
        assertThat(controller.state.value.failure).isNull()
        assertThat(statusShown()).isEqualTo("Location is off")
        assertThat(actionsShown()).containsExactly("Turn On Location")
        val opens = notificationPoster.posted.last().actions.single().actionIntent
        assertThat(opens.isActivity).isTrue()
        assertThat(shadowOf(opens).savedIntent.action).isEqualTo(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
        assertThat(controller.stats.value.pointCount).isEqualTo(3)

        passes(Duration.ofMinutes(20))
        locationFeed.isLocationOn = true
        passes(Duration.ofSeconds(1))
        assertThat(controller.state.value.phase).isEqualTo(RecordingPhase.RECORDING)
        assertThat(controller.state.value.isLocationOff).isFalse()
        assertThat(statusShown()).isEqualTo("Recording")
        // Android refuses a service start from the background, so none is asked for.
        assertThat(serviceBridge.ensureStartedCount).isEqualTo(servicesStarted)

        // A kilometer and a half up the trail: neither trail nor distance.
        walkTo(47.73000)
        assertThat(controller.stats.value.distanceMeters).isEqualTo(walked)
        val session = journal.loadSession()!!
        val afterBreak = session.points.map { it.hasFlag(RecordingPointFlags.RESUMED) }
        assertThat(afterBreak).containsExactly(false, false, false, true).inOrder()
        val gap = session.metadata.pausedIntervals.single()
        assertThat(gap.endedAtEpochMillis!! - gap.startedAtEpochMillis)
            .isEqualTo(Duration.ofMinutes(20).plusSeconds(4).toMillis())
    }

    @Test
    fun anEnergyProfileChangeWithLocationOffDoesNotEndTheRecording() = recording {
        walkThreePoints()

        locationFeed.isLocationOn = false
        powerMonitor.setPowerState(isPowerSaveMode = true, thermalSeverity = ThermalSeverity.NOMINAL)
        passes(Duration.ofSeconds(1))
        assertThat(controller.state.value.phase).isEqualTo(RecordingPhase.RECORDING)

        passes(Duration.ofSeconds(3))
        powerMonitor.setPowerState(isPowerSaveMode = false, thermalSeverity = ThermalSeverity.SEVERE)
        passes(Duration.ofSeconds(1))
        assertThat(controller.state.value.isLocationOff).isTrue()
        assertThat(controller.state.value.failure).isNull()
        assertThat(serviceBridge.stopServiceCount).isEqualTo(0)

        locationFeed.isLocationOn = true
        passes(Duration.ofSeconds(1))
        assertThat(controller.state.value.phase).isEqualTo(RecordingPhase.RECORDING)
    }

    @Test
    fun offAndOnWithinASecondIsNothing() = recording {
        walkThreePoints()
        val posted = notificationPoster.posted.size

        locationFeed.isLocationOn = false
        passes(Duration.ofMillis(800))
        locationFeed.isLocationOn = true
        passes(Duration.ofSeconds(10))

        assertThat(controller.state.value.phase).isEqualTo(RecordingPhase.RECORDING)
        assertThat(notificationPoster.posted).hasSize(posted)
        assertThat(journal.loadSession()!!.metadata.pausedIntervals).isEmpty()
    }

    @Test
    fun aSwitchThatKeepsFlappingIsToldOnce() = recording {
        walkThreePoints()
        val posted = notificationPoster.posted.size

        repeat(10) {
            locationFeed.isLocationOn = false
            passes(Duration.ofSeconds(5))
            locationFeed.isLocationOn = true
            passes(Duration.ofSeconds(5))
        }

        // Off, and on again.
        assertThat(notificationPoster.posted).hasSize(posted + 2)
        assertThat(controller.state.value.phase).isEqualTo(RecordingPhase.RECORDING)

        locationFeed.isLocationOn = false
        passes(Duration.ofSeconds(31))
        assertThat(controller.state.value.isLocationOff).isTrue()
    }

    @Test
    fun anOutageThePhoneSleptThroughIsAGapAllTheSame() = recording {
        walkThreePoints()

        locationFeed.isLocationOn = false
        testScope.runCurrent()
        // Asleep, no coroutine's delay runs on; the phone's elapsed realtime does.
        clock.advanceBy(Duration.ofMinutes(9))
        locationFeed.isLocationOn = true
        testScope.runCurrent()

        assertThat(controller.state.value.phase).isEqualTo(RecordingPhase.RECORDING)
        val gap = journal.loadSession()!!.metadata.pausedIntervals.single()
        assertThat(gap.endedAtEpochMillis!! - gap.startedAtEpochMillis).isEqualTo(Duration.ofMinutes(9).toMillis())
    }

    @Test
    fun aStartWithLocationOffWaitsAndBeginsOnceItIsOn() = recording {
        locationFeed.isLocationOn = false
        controller.start()
        testScope.runCurrent()

        assertThat(controller.state.value.isLocationOff).isTrue()
        assertThat(controller.state.value.failure).isNull()
        assertThat(statusShown()).isEqualTo("Location is off")

        locationFeed.isLocationOn = true
        testScope.runCurrent()
        assertThat(controller.state.value.phase).isEqualTo(RecordingPhase.WAITING_FOR_FIX)
        walkTo(47.71842)
        assertThat(controller.state.value.phase).isEqualTo(RecordingPhase.RECORDING)
    }

    @Test
    fun aManualPauseStaysOneAndItsResumeWaitsForLocation() = recording {
        walkThreePoints()
        controller.pause()
        locationFeed.isLocationOn = false
        passes(Duration.ofSeconds(10))
        assertThat(controller.state.value.isLocationOff).isFalse()
        assertThat(statusShown()).isEqualTo("Paused")

        controller.resume()
        testScope.runCurrent()
        assertThat(controller.state.value.isLocationOff).isTrue()
        assertThat(statusShown()).isEqualTo("Location is off")

        locationFeed.isLocationOn = true
        testScope.runCurrent()
        assertThat(controller.state.value.phase).isEqualTo(RecordingPhase.RECORDING)
    }

    @Test
    fun aRecordingPausedWhileItWaitsDoesNotGoOnByItself() = recording {
        walkThreePoints()
        locationFeed.isLocationOn = false
        passes(Duration.ofSeconds(4))

        controller.pause()
        locationFeed.isLocationOn = true
        passes(Duration.ofSeconds(10))

        assertThat(controller.state.value.phase).isEqualTo(RecordingPhase.PAUSED)
        assertThat(controller.state.value.isLocationOff).isFalse()
        assertThat(statusShown()).isEqualTo("Paused")
        assertThat(actionsShown()).containsExactly("Resume")
        assertThat(journal.loadSession()!!.metadata.pausedIntervals).hasSize(1)
    }

    @Test
    fun aRecordingStoppedWhileItWaitsIsSavedWithWhatItHas() = recording {
        walkThreePoints()
        locationFeed.isLocationOn = false
        passes(Duration.ofMinutes(5))

        val saved = controller.stop()

        assertThat(saved.isSuccess).isTrue()
        assertThat(controller.state.value.isLocationOff).isFalse()
        assertThat(controller.state.value.phase).isEqualTo(RecordingPhase.IDLE)
    }

    @Test
    fun aRecordingRecoveredWithLocationOffWaitsAndGoesOn() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val before = launchRecordingEngine(dispatcher, journalDir, LibraryStorage.Durable, clock)
        Scenario(before, this).walkThreePoints()
        before.controller.flushJournal()
        before.end()

        val after = launchRecordingEngine(dispatcher, journalDir, LibraryStorage.Durable, clock)
        try {
            after.locationFeed.isLocationOn = false
            after.controller.recoverOpenSession()
            runCurrent()
            assertThat(after.controller.state.value.isLocationOff).isTrue()
            assertThat(after.controller.state.value.failure).isNull()
            assertThat(after.controller.stats.value.pointCount).isEqualTo(3)

            after.locationFeed.isLocationOn = true
            runCurrent()
            assertThat(after.controller.state.value.phase).isEqualTo(RecordingPhase.RECORDING)
        } finally {
            after.end()
        }
    }

    private fun recording(block: suspend Scenario.() -> Unit) = runTest {
        val launch = launchRecordingEngine(
            StandardTestDispatcher(testScheduler),
            journalDir,
            LibraryStorage.Durable,
            clock
        )
        try {
            runCurrent()
            Scenario(launch, this).block()
        } finally {
            launch.end()
        }
    }

    private class Scenario(private val launch: RecordingEngineLaunch, val testScope: TestScope) {
        val controller = launch.controller
        val locationFeed = launch.locationFeed
        val serviceBridge = launch.serviceBridge
        val powerMonitor = launch.powerMonitor
        val notificationPoster = launch.notificationPoster
        val journal = launch.journal

        suspend fun walkThreePoints() {
            controller.start()
            testScope.runCurrent()
            walkTo(47.71842)
            walkTo(47.71900)
            walkTo(47.71960)
            assertThat(controller.stats.value.pointCount).isEqualTo(3)
        }

        suspend fun walkTo(latitude: Double) {
            passes(Duration.ofSeconds(10))
            launch.emitFix(latitude)
            testScope.runCurrent()
        }

        /** Time passes with the phone awake: by its clocks and for every delay. */
        fun passes(duration: Duration) {
            testScope.runCurrent()
            launch.clock.advanceBy(duration)
            testScope.testScheduler.advanceTimeBy(duration.toMillis())
            testScope.runCurrent()
        }

        fun statusShown(): String =
            notificationPoster.posted.last().extras.getCharSequence(Notification.EXTRA_SUB_TEXT).toString()

        fun actionsShown(): List<String> =
            notificationPoster.posted.last().actions.orEmpty().map { it.title.toString() }
    }
}
