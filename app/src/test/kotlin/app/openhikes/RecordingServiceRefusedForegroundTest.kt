package app.openhikes

import android.app.ForegroundServiceStartNotAllowedException
import android.app.InvalidForegroundServiceTypeException
import android.content.Intent
import androidx.core.app.NotificationCompat
import app.openhikes.core.location.LocationPermissionStatus
import app.openhikes.core.location.RecordingController
import app.openhikes.core.location.RecordingForegroundService
import app.openhikes.core.location.RecordingNotificationBuilder
import app.openhikes.core.location.RecordingServicePromotionGate
import app.openhikes.core.location.di.RecordingJournalDir
import app.openhikes.core.model.RecordingFailure
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.testing.android.FakeLocationFeed
import app.openhikes.core.testing.android.FakeNotificationPoster
import app.openhikes.core.testing.android.FakeRecordingServiceBridge
import app.openhikes.testing.JourneyApplication_Application
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = JourneyApplication_Application::class)
class RecordingServiceRefusedForegroundTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    @Inject
    lateinit var recordingController: RecordingController

    @Inject
    lateinit var locationFeed: FakeLocationFeed

    @Inject
    lateinit var promotionGate: RecordingServicePromotionGate

    @Inject
    lateinit var serviceBridge: FakeRecordingServiceBridge

    @Inject
    lateinit var notificationPoster: FakeNotificationPoster

    @Inject
    @RecordingJournalDir
    lateinit var journalDir: File

    @Before
    fun setUp() {
        hiltRule.inject()
        locationFeed.setPermission(LocationPermissionStatus.GRANTED_FINE)
        notificationPoster.reset()
    }

    @After
    fun tearDown() = runBlocking {
        serviceBridge.onEnsureStarted = null
        recordingController.discard()
        journalDir.deleteRecursively()
        Unit
    }

    @Test
    fun everyRefusalAndroidDocumentsStopsTheServiceInsteadOfTheApp() = runBlocking {
        recordingController.start()
        recordingController.pause()

        val refusals = listOf(
            REFUSAL,
            ForegroundServiceStartNotAllowedException("Service.startForeground() not allowed"),
            InvalidForegroundServiceTypeException("Starting FGS with type location has been prohibited")
        )
        for (refusal in refusals) {
            val answer = promotionGate.startRequested()
            val serviceController = Robolectric.buildService(RecordingForegroundService::class.java).create()
            val service = serviceController.get()
            shadowOf(service).setThrowInStartForeground(refusal)

            service.onStartCommand(Intent(RecordingForegroundService.ACTION_START), 0, START_ID)

            assertWithMessage("$refusal").that(shadowOf(service).isStoppedBySelf).isTrue()
            assertWithMessage("$refusal").that(shadowOf(service).stopSelfId).isEqualTo(START_ID)
            assertWithMessage("$refusal").that(shadowOf(service).lastForegroundNotification).isNull()
            assertWithMessage("$refusal").that(answer.await()).isEqualTo(refusal)
            assertWithMessage("$refusal").that(promotionGate.stopNowOrWhenPromoted()).isTrue()
            serviceController.destroy()
        }
        assertThat(recordingController.state.value.phase).isEqualTo(RecordingPhase.PAUSED)
    }

    @Test
    fun aServiceAlreadyInTheForegroundStaysThereWhenALaterStartIsRefused() = runBlocking {
        recordingController.start()
        val serviceController = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val service = serviceController.get()
        service.onStartCommand(Intent(RecordingForegroundService.ACTION_START), 0, START_ID)

        val answer = promotionGate.startRequested()
        shadowOf(service).setThrowInStartForeground(REFUSAL)
        service.onStartCommand(Intent(RecordingForegroundService.ACTION_START), 0, START_ID + 1)

        assertThat(answer.await()).isEqualTo(REFUSAL)
        assertThat(shadowOf(service).isStoppedBySelf).isFalse()
        assertThat(shadowOf(service).lastForegroundNotification).isNotNull()
        serviceController.destroy()
        Unit
    }

    /**
     * The whole way of a Resume tapped on the notification of a recording with no service: the
     * action starts one, the engine asks for it to go to the foreground, and Android refuses.
     */
    @Test
    fun aResumeRefusedInTheServiceLeavesTheRecordingPausedAndTheNextTapGoesOn() = runBlocking {
        recordingController.start()
        recordingController.pause()
        val sessionId = recordingController.state.value.sessionId

        val refusing = Robolectric.buildService(RecordingForegroundService::class.java).create()
        shadowOf(refusing.get()).setThrowInStartForeground(REFUSAL)
        tapResume(refusing.get())

        val refused = recordingController.state.value
        assertThat(refused.phase).isEqualTo(RecordingPhase.PAUSED)
        assertThat(refused.failure).isEqualTo(RecordingFailure.ResumeRefused)
        assertThat(refused.sessionId).isEqualTo(sessionId)
        assertThat(shadowOf(refusing.get()).isStoppedBySelf).isTrue()
        assertThat(notificationPoster.isShowing(RecordingNotificationBuilder.NOTIFICATION_ID)).isTrue()
        refusing.destroy()

        val allowed = Robolectric.buildService(RecordingForegroundService::class.java).create()
        tapResume(allowed.get())

        assertThat(recordingController.state.value.phase).isEqualTo(RecordingPhase.WAITING_FOR_FIX)
        assertThat(recordingController.state.value.failure).isNull()
        assertThat(recordingController.state.value.sessionId).isEqualTo(sessionId)
        assertThat(shadowOf(allowed.get()).isStoppedBySelf).isFalse()
        assertThat(shadowOf(allowed.get()).lastForegroundNotification).isNotNull()
        allowed.destroy()
        Unit
    }

    /** Delivers the shown notification's Resume to [service], which also gets the start the engine then asks for. */
    private suspend fun tapResume(service: RecordingForegroundService) {
        serviceBridge.onEnsureStarted = {
            val answer = promotionGate.startRequested()
            service.onStartCommand(Intent(RecordingForegroundService.ACTION_START), 0, START_ID + 1)
            answer.await()?.let { throw it }
        }
        val action = checkNotNull(
            NotificationCompat.getAction(notificationPoster.postedNotifications.last().second, 0)
        )
        assertThat(action.title.toString()).isEqualTo("Resume")
        service.onStartCommand(shadowOf(checkNotNull(action.actionIntent)).savedIntent, 0, START_ID)

        val deadlineNanos = System.nanoTime() + ACTION_WAIT_NANOS
        while (service.hasActionsInFlight && System.nanoTime() < deadlineNanos) {
            ShadowLooper.idleMainLooper()
            delay(POLL_INTERVAL_MILLIS)
        }
        assertThat(service.hasActionsInFlight).isFalse()
    }

    private companion object {
        const val START_ID = 7
        const val ACTION_WAIT_NANOS = 3_000_000_000L
        const val POLL_INTERVAL_MILLIS = 15L
        val REFUSAL = SecurityException("Starting FGS with type location requires permissions")
    }
}
