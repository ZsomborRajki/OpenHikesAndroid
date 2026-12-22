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
            val answer = promotionGate.startRequested("asked")
            val serviceController = Robolectric.buildService(RecordingForegroundService::class.java).create()
            val service = serviceController.get()
            shadowOf(service).setThrowInStartForeground(refusal)

            service.onStartCommand(startFor("asked"), 0, START_ID)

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

        val answer = promotionGate.startRequested("later")
        shadowOf(service).setThrowInStartForeground(REFUSAL)
        service.onStartCommand(startFor("later"), 0, START_ID + 1)

        // It runs in the foreground, which is all that was asked for.
        assertThat(answer.await()).isNull()
        assertThat(shadowOf(service).isStoppedBySelf).isFalse()
        assertThat(shadowOf(service).lastForegroundNotification).isNotNull()
        serviceController.destroy()
        Unit
    }

    /**
     * Two starts at once, a trail's in the background and a recording's from the screen. The
     * recording was noted down first, but the trail's start reached Android before it.
     */
    @Test
    fun aRefusedStartNeitherAnswersNorStopsTheOneQueuedBehindIt() = runBlocking {
        recordingController.start()
        val serviceController = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val service = serviceController.get()
        val fromTheScreen = promotionGate.startRequested("screen")
        val background = promotionGate.startRequested("background")

        shadowOf(service).setThrowInStartForeground(REFUSAL)
        service.onStartCommand(startFor("background"), 0, START_ID)
        assertThat(fromTheScreen.isCompleted).isFalse()
        assertThat(background.await()).isEqualTo(REFUSAL)
        assertThat(shadowOf(service).stopSelfId).isEqualTo(START_ID)

        shadowOf(service).setThrowInStartForeground(null)
        service.onStartCommand(startFor("screen"), 0, START_ID + 1)
        assertThat(fromTheScreen.await()).isNull()
        assertThat(shadowOf(service).lastForegroundNotification).isNotNull()
        serviceController.destroy()
        Unit
    }

    /**
     * The whole way of a Resume for a recording with no service: the engine asks for one to go to
     * the foreground, Android refuses it there, and the notification keeps its Resume.
     */
    @Test
    fun aResumeRefusedInTheServiceLeavesTheRecordingPausedAndTheNextOneGoesOn() = runBlocking {
        recordingController.start()
        recordingController.pause()
        val sessionId = recordingController.state.value.sessionId

        val refusing = Robolectric.buildService(RecordingForegroundService::class.java).create()
        shadowOf(refusing.get()).setThrowInStartForeground(REFUSAL)
        assertThat(resumeThrough(refusing.get())).isEqualTo(RecordingFailure.ResumeRefused)

        val refused = recordingController.state.value
        assertThat(refused.phase).isEqualTo(RecordingPhase.PAUSED)
        assertThat(refused.failure).isEqualTo(RecordingFailure.ResumeRefused)
        assertThat(refused.sessionId).isEqualTo(sessionId)
        assertThat(shadowOf(refusing.get()).isStoppedBySelf).isTrue()
        assertThat(notificationPoster.isShowing(RecordingNotificationBuilder.NOTIFICATION_ID)).isTrue()
        val action = checkNotNull(
            NotificationCompat.getAction(notificationPoster.postedNotifications.last().second, 0)
        )
        assertThat(action.title.toString()).isEqualTo("Resume")
        refusing.destroy()

        val allowed = Robolectric.buildService(RecordingForegroundService::class.java).create()
        assertThat(resumeThrough(allowed.get())).isNull()

        assertThat(recordingController.state.value.phase).isEqualTo(RecordingPhase.WAITING_FOR_FIX)
        assertThat(recordingController.state.value.failure).isNull()
        assertThat(recordingController.state.value.sessionId).isEqualTo(sessionId)
        assertThat(shadowOf(allowed.get()).isStoppedBySelf).isFalse()
        assertThat(shadowOf(allowed.get()).lastForegroundNotification).isNotNull()
        allowed.destroy()
        Unit
    }

    /** Resumes with [service] getting the start the engine asks for; returns what kept it from going on. */
    private suspend fun resumeThrough(service: RecordingForegroundService): RecordingFailure? {
        serviceBridge.onEnsureStarted = {
            val answer = promotionGate.startRequested("resume")
            service.onStartCommand(startFor("resume"), 0, START_ID)
            answer.await()?.let { throw it }
        }
        return recordingController.resume(recordingController.state.value.sessionId)
    }

    /** The start that asks for the service under [requestId], as the bridge sends it. */
    private fun startFor(requestId: String): Intent = Intent(RecordingForegroundService.ACTION_START)
        .putExtra(RecordingForegroundService.EXTRA_START_REQUEST_ID, requestId)

    private companion object {
        const val START_ID = 7
        val REFUSAL = SecurityException("Starting FGS with type location requires permissions")
    }
}
