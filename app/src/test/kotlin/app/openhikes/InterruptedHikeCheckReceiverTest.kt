package app.openhikes

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.location.InterruptedHikeCheckReceiver
import app.openhikes.core.location.RecordingController
import app.openhikes.core.location.TrackJournal
import app.openhikes.core.location.di.RecordingJournalDir
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.android.FakeRecordingServiceBridge
import app.openhikes.testing.JourneyApplication_Application
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import java.io.File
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

@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = JourneyApplication_Application::class)
class InterruptedHikeCheckReceiverTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    @Inject
    lateinit var recordingController: RecordingController

    @Inject
    lateinit var serviceBridge: FakeRecordingServiceBridge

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
    fun aRestartOfThePhoneAndAnUpdateOfTheAppStartItAndNoOtherAppCan() {
        for (action in CHECKED_AFTER) {
            val receivers = application.packageManager
                .queryBroadcastReceivers(Intent(action).setPackage(application.packageName), 0)
                .map { it.activityInfo }
                .filter { it.name == InterruptedHikeCheckReceiver::class.java.name }
            assertWithMessage(action).that(receivers).hasSize(1)
            assertWithMessage(action).that(receivers.single().exported).isFalse()
        }
    }

    @Test
    fun aHikeCutOffIsToldAfterEitherAndNothingIsRecordedForIt() = runBlocking {
        leaveARecordingUnderWay()
        for (action in CHECKED_AFTER) {
            manager().cancelAll()

            InterruptedHikeCheckReceiver().onReceive(application, Intent(action))
            waitUntil { shownTitles().isNotEmpty() }

            assertWithMessage(action).that(shownTitles()).containsExactly("Recording stopped")
        }
        assertThat(recordingController.state.value.phase).isEqualTo(RecordingPhase.IDLE)
        assertThat(serviceBridge.ensureStartedCount).isEqualTo(0)
        assertThat(shadowOf(application).nextStartedService).isNull()
    }

    private suspend fun leaveARecordingUnderWay() {
        val journal = TrackJournal(journalDir, clock, ioDispatcher)
        journal.start("session-1", clock.now().toEpochMilli(), title = "Morning Hike")
        journal.close()
    }

    private fun manager() = application.getSystemService(NotificationManager::class.java)

    private fun shownTitles(): List<String> = shadowOf(manager()).allNotifications
        .map { it.extras.getCharSequence(NotificationCompat.EXTRA_TITLE).toString() }

    private suspend fun waitUntil(condition: () -> Boolean) {
        val deadlineNanos = System.nanoTime() + WAIT_NANOS
        while (!condition() && System.nanoTime() < deadlineNanos) {
            ShadowLooper.idleMainLooper()
            delay(POLL_INTERVAL_MILLIS)
        }
    }

    private companion object {
        val CHECKED_AFTER = listOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED)
        const val WAIT_NANOS = 10_000_000_000L
        const val POLL_INTERVAL_MILLIS = 15L
    }
}
