package app.openhikes.core.location

import android.app.AlarmManager
import android.app.Application
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.storage.LibraryStorage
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
import kotlinx.coroutines.ExperimentalCoroutinesApi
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

/** The alarm from the Auto-Pause that sets it to the reminder, in the process that recorded and in later ones. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AutoPauseReminderReceiverTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val journalDir: File by lazy { tempFolder.newFolder("journal") }
    private val library = LocalFakeHikeRepository()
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

    @Test
    fun aProcessBegunForTheAlarmRemindsAndBringsNothingBack() = runTest {
        val closed = launchApp()
        closed.walkUntilAutoPaused()
        closed.end()
        val alarm = alarmIntent()

        clock.advanceBy(Duration.ofMinutes(45))
        val app = launchApp()
        app.ring(alarm)

        // Late by a quarter of an hour, and says so. Nothing uses location for a recording that is closed.
        assertThat(app.remindersShown()).containsExactly(
            HikeReminderPayload.LongAutoPause(
                pausedForMillis = minutes(45) + SINCE_STOPPED_MILLIS,
                isUsingLocation = false
            )
        )
        assertThat(app.controller.state.value.phase).isEqualTo(RecordingPhase.IDLE)
        assertThat(app.controller.state.value.recoverySettled).isFalse()
        assertThat(app.locationFeed.activeProfile.value).isNull()
        assertThat(app.serviceBridge.ensureStartedCount).isEqualTo(0)
        assertThat(app.notificationPoster.posted).isEmpty()
        app.end()
    }

    @Test
    fun theProcessThatRecordsRemindsWhileThePauseGoesOn() = runTest {
        val app = launchApp()
        app.walkUntilAutoPaused()

        clock.advanceBy(Duration.ofMinutes(30))
        app.ring(alarmIntent())

        assertThat(app.remindersShown())
            .containsExactly(HikeReminderPayload.LongAutoPause(minutes(30) + SINCE_STOPPED_MILLIS))
        assertThat(app.controller.state.value.isAutoPaused).isTrue()
        app.end()
    }

    @Test
    fun whateverEndsThePauseTakesTheAlarmBack() = runTest {
        for ((name, end) in ENDS + ENDS_ONLY_THE_PROCESS_KNOWS) {
            val app = launchApp(journalDir = tempFolder.newFolder())
            app.walkUntilAutoPaused()
            val alarm = alarmIntent()

            end(app, this)
            app.reminderController.settle()

            assertWithMessage("alarms after: $name").that(alarmManager.scheduledAlarms).isEmpty()
            // One that rang at that very moment is on its way all the same.
            app.ring(alarm)
            assertWithMessage("reminders after: $name").that(app.remindersShown()).isEmpty()
            app.end()
        }
    }

    @Test
    fun aPauseThatIsOverOnDiskIsNotRemindedOfByALaterProcess() = runTest {
        for ((name, end) in ENDS) {
            val folder = tempFolder.newFolder()
            val closed = launchApp(journalDir = folder)
            closed.walkUntilAutoPaused()
            val alarm = alarmIntent()
            end(closed, this)
            closed.end()

            clock.advanceBy(Duration.ofMinutes(30))
            val app = launchApp(journalDir = folder)
            app.ring(alarm)

            assertWithMessage("reminders after: $name").that(app.remindersShown()).isEmpty()
            app.end()
        }
    }

    @Test
    fun aLaterPauseIsRemindedOfOnceAndTheEarlierNever() = runTest {
        val app = launchApp()
        app.walkUntilAutoPaused()
        val earlier = alarmIntent()
        app.controller.resume()
        app.emitFix(47.72300)
        clock.advanceBy(Duration.ofSeconds(10))
        app.emitFix(47.72360)
        clock.advanceBy(Duration.ofSeconds(6))
        app.emitFix(47.72361)
        app.reminderController.settle()
        assertThat(app.controller.state.value.isAutoPaused).isTrue()
        val later = alarmIntent()
        app.end()

        clock.advanceBy(Duration.ofMinutes(30))
        val next = launchApp()
        next.ring(earlier)
        assertThat(next.remindersShown()).isEmpty()
        next.ring(later)
        assertThat(next.remindersShown()).hasSize(1)
        next.end()
    }

    @Test
    fun openingTheAppAgainTakesBackTheAlarmOfTheProcessThatEnded() = runTest {
        val closed = launchApp()
        closed.walkUntilAutoPaused()
        closed.end()
        val alarm = alarmIntent()

        val app = launchApp()
        app.controller.recoverOpenSession()
        app.reminderController.settle()

        // It waits for the hiker's answer on screen now.
        assertThat(app.controller.state.value.phase).isEqualTo(RecordingPhase.PAUSED)
        assertThat(app.controller.state.value.isAutoPaused).isFalse()
        assertThat(alarmManager.scheduledAlarms).isEmpty()
        app.ring(alarm)
        assertThat(app.remindersShown()).isEmpty()
        app.end()
    }

    @Test
    fun aChangedClockMovesNeitherTheAlarmNorWhatItSays() = runTest {
        val closed = launchApp()
        closed.walkUntilAutoPaused()
        val setForMillis = alarmManager.scheduledAlarms.single().triggerAtMs

        clock.set(clock.now().plus(Duration.ofHours(3)))
        closed.end()
        assertThat(alarmManager.scheduledAlarms.single().triggerAtMs).isEqualTo(setForMillis)

        clock.advanceBy(Duration.ofMinutes(30))
        val app = launchApp()
        app.ring(alarmIntent())
        assertThat(app.remindersShown()).containsExactly(
            HikeReminderPayload.LongAutoPause(minutes(30) + SINCE_STOPPED_MILLIS, isUsingLocation = false)
        )
        app.end()
    }

    @Test
    fun aBroadcastThatNamesNoPauseDoesNothing() = runTest {
        val closed = launchApp()
        closed.walkUntilAutoPaused()
        closed.end()

        val app = launchApp()
        app.ring(AutoPauseReminderReceiver.intentFor(ApplicationProvider.getApplicationContext(), pause = null))
        app.ring(alarmIntent().setAction("app.openhikes.location.action.ANOTHER"))
        assertThat(app.remindersShown()).isEmpty()
        app.end()
    }

    private fun TestScope.launchApp(journalDir: File = this@AutoPauseReminderReceiverTest.journalDir) =
        launchRecordingEngine(
            dispatcher = UnconfinedTestDispatcher(testScheduler),
            journalDir = journalDir,
            libraryStorage = LibraryStorage.Durable,
            clock = clock,
            hikeRepository = library,
            launchConfig = LaunchConfig(isUiTesting = true, autoPauseSecondsOverride = 5.0),
            autoPauseAlarm = AndroidAutoPauseReminderAlarm(ApplicationProvider.getApplicationContext())
        )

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

    @Suppress("DEPRECATION") // Robolectric has no other way to what an alarm sends.
    private fun alarmIntent(): Intent = Intent(shadowOf(alarmManager.scheduledAlarms.single().operation).savedIntent)

    private suspend fun RecordingEngineLaunch.ring(alarm: Intent) {
        val launch = this
        AutoPauseReminderReceiver().apply {
            hikeReminderController = launch.reminderController
            journal = launch.journal
            clock = launch.hikeClock
            applicationScope = launch.scope
        }.deliver(alarm, pendingResult = null)
        reminderController.settle()
    }

    private fun RecordingEngineLaunch.remindersShown(): List<HikeReminderPayload> = reminderNotifier.postedReminders
        .filter { it.kind == HikeReminderKind.LONG_AUTO_PAUSE }
        .map { it.payload }

    private fun minutes(count: Long): Long = Duration.ofMinutes(count).toMillis()

    private companion object {
        const val SINCE_STOPPED_MILLIS = 6_000L

        /** What ends an Auto-Pause, and leaves it ended on disk. */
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
            "it was discarded" to { app, _ -> app.controller.discard() }
        )

        /** What ends it on disk too only once the recording goes on, or not at all. */
        val ENDS_ONLY_THE_PROCESS_KNOWS: Map<String, suspend (RecordingEngineLaunch, TestScope) -> Unit> = mapOf(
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
