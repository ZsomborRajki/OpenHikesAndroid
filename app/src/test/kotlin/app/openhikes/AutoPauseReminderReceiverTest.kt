package app.openhikes

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.app.NotificationManager
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.location.ArrivalGiveUpAlarm
import app.openhikes.core.location.AutoPauseReminderAlarm
import app.openhikes.core.location.AutoPauseReminderReceiver
import app.openhikes.core.location.RecordingController
import app.openhikes.core.location.TrackJournal
import app.openhikes.core.location.di.RecordingJournalDir
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.android.FakeHikeReminderNotifier
import app.openhikes.core.testing.android.FakeRecordingServiceBridge
import app.openhikes.testing.JourneyApplication_Application
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import java.io.File
import java.time.Duration
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** The alarm of a long Auto-Pause, in a process Android began for it. */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = JourneyApplication_Application::class)
class AutoPauseReminderReceiverTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    @Inject
    lateinit var recordingController: RecordingController

    @Inject
    lateinit var serviceBridge: FakeRecordingServiceBridge

    @Inject
    lateinit var reminderNotifier: FakeHikeReminderNotifier

    @Inject
    lateinit var autoPauseAlarm: AutoPauseReminderAlarm

    @Inject
    lateinit var arrivalAlarm: ArrivalGiveUpAlarm

    @Inject
    lateinit var clock: TestClock

    @Inject
    @RecordingJournalDir
    lateinit var journalDir: File

    @Inject
    @IoDispatcher
    lateinit var ioDispatcher: CoroutineDispatcher

    private val application = ApplicationProvider.getApplicationContext<Application>()

    @Before
    fun setUp() {
        hiltRule.inject()
        shadowOf(application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    }

    @After
    fun tearDown() {
        journalDir.deleteRecursively()
    }

    @Test
    fun theHikerIsToldThatTheRecordingStoppedAndRemindedOfNothing() = runBlocking {
        leaveARecordingThatPausedItself()
        clock.advanceBy(Duration.ofMinutes(30))

        AutoPauseReminderReceiver()
            .onReceive(application, Intent(AutoPauseReminderReceiver.ACTION_AUTO_PAUSE_REMINDER))
        waitUntil { shownTitles().isNotEmpty() }

        assertThat(shownTitles()).containsExactly("Recording stopped")
        assertThat(reminderNotifier.posted).isEmpty()
        assertThat(recordingController.state.value.phase).isEqualTo(RecordingPhase.IDLE)
        assertThat(serviceBridge.ensureStartedCount).isEqualTo(0)
        assertThat(shadowOf(application).nextStartedService).isNull()
    }

    @Test
    fun noJourneySetsAnAlarmOfThePhones() {
        autoPauseAlarm.schedule(atElapsedMillis = 1_800_000L)
        arrivalAlarm.schedule(atElapsedMillis = 900_000L)

        assertThat(shadowOf(application.getSystemService(AlarmManager::class.java)).scheduledAlarms).isEmpty()
    }

    private suspend fun leaveARecordingThatPausedItself() {
        val journal = TrackJournal(journalDir, clock, ioDispatcher)
        journal.start("session-1", clock.now().toEpochMilli(), title = "Morning Hike")
        journal.pause(clock.now().toEpochMilli(), byHiker = false)
        journal.close()
    }

    private fun shownTitles(): List<String> =
        shadowOf(application.getSystemService(NotificationManager::class.java)).allNotifications
            .map { it.extras.getCharSequence(NotificationCompat.EXTRA_TITLE).toString() }

    private suspend fun waitUntil(condition: () -> Boolean) {
        val deadlineNanos = System.nanoTime() + WAIT_NANOS
        while (!condition() && System.nanoTime() < deadlineNanos) {
            ShadowLooper.idleMainLooper()
            delay(POLL_INTERVAL_MILLIS)
        }
    }

    private companion object {
        const val WAIT_NANOS = 10_000_000_000L
        const val POLL_INTERVAL_MILLIS = 15L
    }
}
