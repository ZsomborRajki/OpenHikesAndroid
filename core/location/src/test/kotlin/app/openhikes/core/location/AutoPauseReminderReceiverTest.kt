package app.openhikes.core.location

import android.app.AlarmManager
import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeReminderKind
import app.openhikes.core.model.HikeReminderPayload
import app.openhikes.core.model.HikeReminderPolicy
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.File
import java.io.IOException
import java.time.Duration
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The alarm from the Auto-Pause that sets it to what the hiker hears: the reminder in the process that
 * records, and in a later one that the recording stopped.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AutoPauseReminderReceiverTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val journalDir: File by lazy { tempFolder.newFolder("journal") }
    private val library = LocalFakeHikeRepository()
    private val shade = FakeInterruptedHikeNotifier()
    private val endedProcesses = LocalFakeEndedProcesses()
    private val clock = TestClock()
    private val alarmManager = shadowOf(
        ApplicationProvider.getApplicationContext<Application>().getSystemService(AlarmManager::class.java)
    )

    @Test
    fun theAlarmIsSetForHalfAnHourAfterTheHikerStopped() = runTest {
        val app = launchApp()
        val stoppedAtMillis = app.walkUntilAutoPaused()

        assertThat(alarmManager.scheduledAlarms.single().triggerAtMs)
            .isEqualTo(app.hikeClock.elapsedRealtimeAt(stoppedAtMillis + HikeReminderPolicy.AUTO_PAUSED_FOR_MILLIS))
        assertThat(app.reminderNotifier.posted).isEmpty()
        app.end()
    }

    /** Android did not start the service again, so nobody has told the hiker yet. */
    @Test
    fun aProcessBegunForTheAlarmTellsThatTheRecordingStoppedAndBringsNothingBack() = runTest {
        launchApp().apply { walkUntilAutoPaused() }.end()
        val files = journalFilesMap(journalDir)

        clock.advanceBy(Duration.ofMinutes(45))
        val app = launchApp()
        app.ring()

        assertThat(shade.told).containsExactly(InterruptedHike(HikeInterruption.APP_CLOSED))
        // It is not paused any more: walking on does not resume it.
        assertThat(app.remindersShown()).isEmpty()
        assertThat(journalFilesMap(journalDir)).isEqualTo(files)
        assertThat(app.controller.state.value.phase).isEqualTo(RecordingPhase.IDLE)
        assertThat(app.controller.state.value.recoverySettled).isFalse()
        assertThat(app.locationFeed.activeProfile.value).isNull()
        assertThat(app.serviceBridge.ensureStartedCount).isEqualTo(0)
        assertThat(app.notificationPoster.posted).isEmpty()
        app.end()
    }

    @Test
    fun aHikerWhoWasToldAlreadyIsNotToldAgain() = runTest {
        launchApp().apply { walkUntilAutoPaused() }.end()

        // Android starts the service again, which tells and stops.
        val restarted = launchApp()
        restarted.notice().tellIfCutOff()
        restarted.reminderController.settle()

        assertThat(shade.told).hasSize(1)
        assertThat(alarmManager.scheduledAlarms).isEmpty()
        assertThat(restarted.reminderNotifier.withdrawn).contains(HikeReminderKind.LONG_AUTO_PAUSE)
        restarted.end()
    }

    @Test
    fun aHikerWhoStoppedTheAppThemselvesHearsNothingOfIt() = runTest {
        launchApp().apply { walkUntilAutoPaused() }.end()
        endedProcesses.hikerStoppedTheApp = true

        clock.advanceBy(Duration.ofMinutes(30))
        val app = launchApp()
        app.ring()

        assertThat(shade.told).isEmpty()
        assertThat(app.remindersShown()).isEmpty()
        app.end()
    }

    /** The storage does not answer, for longer than the receiver may take. */
    @Test
    fun aLookAtTheJournalThatStallsHoldsBackNoOtherNotification() = runTest {
        launchApp().apply { walkUntilAutoPaused() }.end()
        val storage = HoldingDispatcher(StandardTestDispatcher(testScheduler)).apply { isHolding = true }
        val app = launchApp(journalDispatcher = storage)

        app.receiver().deliver(pendingResult = null)
        val dusk = clock.now().plus(Duration.ofHours(2)).toEpochMilli()
        app.reminderController.walkFinishEstimated(
            finishAtEpochMillis = dusk + minutes(35),
            civilDuskEpochMillis = dusk,
            hikeId = HikeId("trail-1"),
            trailTitle = "Ridge Loop",
            atEpochMillis = clock.now().toEpochMilli(),
            timeZoneId = "Europe/Berlin"
        )
        runCurrent()

        assertThat(app.reminderNotifier.postedKinds).containsExactly(HikeReminderKind.AFTER_DARK)

        // By the time it answers, the phone may be asleep again.
        advanceTimeBy(6_000L)
        storage.release()
        runCurrent()
        assertThat(shade.told).isEmpty()
        app.end()
    }

    @Test
    fun theProcessThatRecordsRemindsWhileThePauseGoesOn() = runTest {
        val app = launchApp()
        app.walkUntilAutoPaused()

        // Late by a quarter of an hour, and says so.
        clock.advanceBy(Duration.ofMinutes(45))
        app.ring()

        assertThat(app.remindersShown())
            .containsExactly(HikeReminderPayload.LongAutoPause(minutes(45) + SINCE_STOPPED_MILLIS))
        assertThat(app.controller.state.value.isAutoPaused).isTrue()
        assertThat(shade.told).isEmpty()
        app.end()
    }

    @Test
    fun whateverEndsThePauseTakesTheAlarmBack() = runTest {
        for ((name, end) in ENDS) {
            val app = launchApp(journalDir = tempFolder.newFolder())
            app.walkUntilAutoPaused()

            end(app, this)
            app.reminderController.settle()

            assertWithMessage("alarms after: $name").that(alarmManager.scheduledAlarms).isEmpty()
            // One that rang at that very moment is on its way all the same.
            clock.advanceBy(Duration.ofMinutes(30))
            app.ring()
            assertWithMessage("reminders after: $name").that(app.remindersShown()).isEmpty()
            assertWithMessage("told after: $name").that(shade.told).isEmpty()
            app.end()
        }
    }

    @Test
    fun aRecordingThatWasOverBeforeItsProcessEndedIsNotToldOf() = runTest {
        for (name in listOf("the hiker paused", "it was saved", "it could not be saved", "it was discarded")) {
            val folder = tempFolder.newFolder()
            val closed = launchApp(journalDir = folder)
            closed.walkUntilAutoPaused()
            ENDS.getValue(name)(closed, this)
            closed.end()

            val app = launchApp(journalDir = folder)
            app.ring()

            assertWithMessage("told after: $name").that(shade.told).isEmpty()
            assertWithMessage("reminders after: $name").that(app.remindersShown()).isEmpty()
            app.end()
        }
    }

    @Test
    fun openingTheAppAgainTakesBackTheAlarmOfTheProcessThatEnded() = runTest {
        launchApp().apply { walkUntilAutoPaused() }.end()

        val app = launchApp()
        app.controller.recoverOpenSession()
        app.reminderController.settle()

        // It waits for the hiker's answer on screen now.
        assertThat(app.controller.state.value.phase).isEqualTo(RecordingPhase.PAUSED)
        assertThat(app.controller.state.value.isAutoPaused).isFalse()
        assertThat(alarmManager.scheduledAlarms).isEmpty()
        app.end()
    }

    @Test
    fun aChangedClockMovesNeitherTheAlarmNorWhatItSays() = runTest {
        val app = launchApp()
        app.walkUntilAutoPaused()
        val setForMillis = alarmManager.scheduledAlarms.single().triggerAtMs

        clock.set(clock.now().plus(Duration.ofHours(3)))
        assertThat(alarmManager.scheduledAlarms.single().triggerAtMs).isEqualTo(setForMillis)
        clock.advanceBy(Duration.ofMinutes(30))
        app.ring()

        assertThat(app.remindersShown())
            .containsExactly(HikeReminderPayload.LongAutoPause(minutes(30) + SINCE_STOPPED_MILLIS))
        app.end()
    }

    private fun TestScope.launchApp(
        journalDir: File = this@AutoPauseReminderReceiverTest.journalDir,
        journalDispatcher: CoroutineDispatcher = UnconfinedTestDispatcher(testScheduler)
    ) = launchRecordingEngine(
        dispatcher = UnconfinedTestDispatcher(testScheduler),
        journalDir = journalDir,
        libraryStorage = LibraryStorage.Durable,
        clock = clock,
        hikeRepository = library,
        launchConfig = LaunchConfig(isUiTesting = true, autoPauseSecondsOverride = 5.0),
        journalDispatcher = journalDispatcher,
        autoPauseAlarm = AndroidAutoPauseReminderAlarm(ApplicationProvider.getApplicationContext())
    )

    /** The app is off screen, as it is wherever the alarm matters. */
    private fun RecordingEngineLaunch.notice() = InterruptedHikeNotice(
        recordingController = controller,
        trailWalkController = SyncWalkStub(),
        cutOffHikes = CutOffHikeCheck(journal, hikeRepository, locationFeed, hikeClock),
        notifier = shade,
        hikeReminderController = reminderController,
        applicationScope = scope
    )

    private fun RecordingEngineLaunch.receiver() = AutoPauseReminderReceiver().also {
        it.hikeReminderController = reminderController
        it.interruptedHikeNotice = notice()
        it.endedProcesses = endedProcesses
        it.applicationScope = scope
    }

    private suspend fun RecordingEngineLaunch.ring() {
        receiver().deliver(pendingResult = null)
        reminderController.settle()
    }

    /** Answers with when the hiker stopped, which the app notices [SINCE_STOPPED_MILLIS] later. */
    private suspend fun RecordingEngineLaunch.walkUntilAutoPaused(): Long {
        controller.start()
        emitFix(47.71842)
        clock.advanceBy(Duration.ofSeconds(10))
        emitFix(47.71900)
        clock.advanceBy(Duration.ofSeconds(10))
        emitFix(47.71960)
        val stoppedAtMillis = hikeClock.nowEpochMillis()
        clock.advanceBy(Duration.ofMillis(SINCE_STOPPED_MILLIS))
        emitFix(47.71961)
        reminderController.settle()
        assertThat(controller.state.value.isAutoPaused).isTrue()
        return stoppedAtMillis
    }

    private fun RecordingEngineLaunch.remindersShown(): List<HikeReminderPayload> = reminderNotifier.postedReminders
        .filter { it.kind == HikeReminderKind.LONG_AUTO_PAUSE }
        .map { it.payload }

    private fun minutes(count: Long): Long = Duration.ofMinutes(count).toMillis()

    private companion object {
        const val SINCE_STOPPED_MILLIS = 6_000L

        /** What ends an Auto-Pause in the process that records. */
        val ENDS: Map<String, suspend (RecordingEngineLaunch, TestScope) -> Unit> = mapOf(
            "the hiker resumed" to { app, _ -> app.controller.resume() },
            "the hiker paused" to { app, _ -> app.controller.pause() },
            "the hiker walked on" to { app, _ ->
                app.clock.advanceBy(Duration.ofSeconds(10))
                app.emitFix(47.72040)
                app.clock.advanceBy(Duration.ofSeconds(10))
                app.emitFix(47.72100)
                assertThat(app.controller.state.value.phase).isEqualTo(RecordingPhase.RECORDING)
            },
            "it was saved" to { app, _ -> assertThat(app.controller.stop().isSuccess).isTrue() },
            "it could not be saved" to { app, _ ->
                app.hikeRepository.nextFinalizeFailure = IOException("disk full")
                assertThat(app.controller.stop().isSuccess).isFalse()
            },
            "it was discarded" to { app, _ -> app.controller.discard() },
            "Location was switched off" to { app, test ->
                app.locationFeed.isLocationOn = false
                app.clock.advanceBy(Duration.ofSeconds(4))
                test.advanceTimeBy(4_000L)
                test.runCurrent()
                assertThat(app.controller.state.value.isLocationOff).isTrue()
            },
            "location was taken away" to { app, _ ->
                app.locationFeed.setPermission(LocationPermissionStatus.DENIED)
                app.controller.resume()
                assertThat(app.controller.state.value.phase).isEqualTo(RecordingPhase.FAILED)
            }
        )
    }
}
