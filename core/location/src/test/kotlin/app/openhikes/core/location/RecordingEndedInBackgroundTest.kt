package app.openhikes.core.location

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.model.RecordingFailure
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.ThermalSeverity
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.time.Duration
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The two ways a recording under way ends by itself in a living process, with the app's screen off,
 * and the one a recording never begins.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RecordingEndedInBackgroundTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val journalDir: File by lazy { tempFolder.newFolder("journal") }
    private val clock = TestClock()
    private val context = ApplicationProvider.getApplicationContext<Application>()

    @Before
    fun allowNotifications() = shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)

    @Test
    fun aJournalThatCanNoLongerBeWrittenTellsTheHiker() = runTest {
        val handles = FaultyHandleFactory()
        val launch = launchRecordingEngine(
            StandardTestDispatcher(testScheduler),
            journalDir,
            LibraryStorage.Durable,
            clock,
            journalHandles = handles
        )
        try {
            startNotice(launch)
            launch.controller.start()
            launch.emitFix(47.71842)
            runCurrent()
            assertThat(launch.controller.state.value.phase).isEqualTo(RecordingPhase.RECORDING)

            handles.failAllSynchronizes = true
            launch.controller.flushJournal()
            clock.advanceBy(Duration.ofMinutes(1))
            advanceTimeBy(60_000L)
            runCurrent()

            assertThat(launch.controller.state.value.failure).isInstanceOf(RecordingFailure.Storage::class.java)
            assertTheShadeSaysTheRecordingStopped()
        } finally {
            launch.end()
        }
    }

    @Test
    fun locationUpdatesThatCannotBeRegisteredAgainTellTheHiker() = runTest {
        val launch =
            launchRecordingEngine(StandardTestDispatcher(testScheduler), journalDir, LibraryStorage.Durable, clock)
        try {
            startNotice(launch)
            launch.controller.start()
            launch.emitFix(47.71842)
            runCurrent()

            launch.locationFeed.updateRegistrationResult = {
                LocationRegistrationResult.ProviderUnavailable("Provider disappeared")
            }
            launch.powerMonitor.setPowerState(isPowerSaveMode = true, thermalSeverity = ThermalSeverity.NOMINAL)
            runCurrent()

            assertThat(launch.controller.state.value.failure).isEqualTo(RecordingFailure.LocationUnavailable)
            assertTheShadeSaysTheRecordingStopped()
        } finally {
            launch.end()
        }
    }

    @Test
    fun aStartRefusedBecauseTheScreenWentOffRightAfterTheTapTellsTheHiker() = runTest {
        val launch =
            launchRecordingEngine(StandardTestDispatcher(testScheduler), journalDir, LibraryStorage.Durable, clock)
        try {
            startNotice(launch)
            launch.serviceBridge.nextEnsureStartedError = SecurityException("Not in the foreground any more")
            launch.controller.start()
            runCurrent()

            assertThat(launch.controller.state.value.sessionId).isNull()
            assertTheShadeSays("Couldn’t start hike")

            launch.controller.start()
            runCurrent()
            assertThat(shade()).isEmpty()
        } finally {
            launch.end()
        }
    }

    @Test
    fun whatWasRecordedUntilThenIsSavedAlsoWhenTheLibraryCouldNotBeOpened() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        for (library in listOf(LibraryStorage.Durable, TEMPORARY_LIBRARY)) {
            val hikes = LocalFakeHikeRepository()
            val launch = launchRecordingEngine(dispatcher, tempFolder.newFolder(), library, clock, hikes)
            val journal = launch.journal.directory
            startNotice(launch)
            launch.walkWithAPause()
            runCurrent()
            assertThat(launch.controller.stats.value.pointCount).isEqualTo(6)
            launch.locationFeed.updateRegistrationResult = {
                LocationRegistrationResult.ProviderUnavailable("Provider disappeared")
            }
            launch.powerMonitor.setPowerState(isPowerSaveMode = true, thermalSeverity = ThermalSeverity.NOMINAL)
            runCurrent()
            assertTheShadeSaysTheRecordingStopped()

            // What the recording screen offers there: set the message aside, then Stop.
            launch.controller.dismissFailure()
            launch.controller.stop(customName = "Six Points")
            runCurrent()
            assertThat(shade()).isEmpty()
            launch.end()

            // Without the library the hike is kept, and the next launch that opens it saves it.
            val next = launchRecordingEngine(dispatcher, journal, LibraryStorage.Durable, clock, hikes)
            next.controller.recoverOpenSession()
            next.end()
            assertThat(hikes.finalizeCount).isEqualTo(1)
            assertThat(checkNotNull(hikes.lastFinalizedPrepared).route).hasSize(6)
        }
    }

    /** The notice as the app has it, over [launch]'s recording and the phone's own notification shade. */
    private fun startNotice(launch: RecordingEngineLaunch) = InterruptedHikeNotice(
        recordingController = launch.controller,
        trailWalkController = NoTrailWalk(),
        cutOffHikes = CutOffHikeCheck(launch.journal, launch.hikeRepository, launch.locationFeed, launch.hikeClock),
        notifier = AndroidInterruptedHikeNotifier(context),
        hikeReminderController = launch.reminderController,
        applicationScope = launch.scope
    ).start()

    private fun assertTheShadeSaysTheRecordingStopped() = assertTheShadeSays("Recording stopped")

    private fun assertTheShadeSays(title: String) {
        assertThat(shade()).hasSize(1)
        assertThat(shade().single().extras.getCharSequence(NotificationCompat.EXTRA_TITLE).toString())
            .isEqualTo(title)
    }

    private fun shade() = shadowOf(context.getSystemService(NotificationManager::class.java)).allNotifications
}
