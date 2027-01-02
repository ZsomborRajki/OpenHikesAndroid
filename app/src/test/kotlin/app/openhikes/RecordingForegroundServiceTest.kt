package app.openhikes

import android.app.Application
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.location.LocationPermissionStatus
import app.openhikes.core.location.RecordingController
import app.openhikes.core.location.RecordingForegroundService
import app.openhikes.core.location.RecordingNotificationBuilder
import app.openhikes.core.location.RecordingServicePromotionGate
import app.openhikes.core.location.TrailArrivalStart
import app.openhikes.core.location.TrailWalkController
import app.openhikes.core.location.di.RecordingJournalDir
import app.openhikes.core.model.GpxImportResult
import app.openhikes.core.model.Hike
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.testing.android.FakeLocationFeed
import app.openhikes.core.testing.android.FakeNotificationPoster
import app.openhikes.testing.JourneyApplication_Application
import app.openhikes.testing.idleMainLooperUntil
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.flow.first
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
@Suppress("TooManyFunctions")
class RecordingForegroundServiceTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    @Inject
    lateinit var recordingController: RecordingController

    @Inject
    lateinit var trailWalkController: TrailWalkController

    @Inject
    lateinit var hikeRepository: HikeRepository

    @Inject
    lateinit var locationFeed: FakeLocationFeed

    @Inject
    lateinit var promotionGate: RecordingServicePromotionGate

    @Inject
    lateinit var notificationPoster: FakeNotificationPoster

    @Inject
    @RecordingJournalDir
    lateinit var journalDir: File

    private var nextStartId = 1

    @Before
    fun setUp() {
        hiltRule.inject()
        locationFeed.setPermission(LocationPermissionStatus.GRANTED_FINE)
        notificationPoster.reset()
        clearQueuedStartedServices()
    }

    @After
    fun tearDown() = runBlocking {
        trailWalkController.dismissArrival()
        trailWalkController.endWalk()
        recordingController.discard()
        journalDir.deleteRecursively()
        clearQueuedStartedServices()
        Unit
    }

    @Test
    fun actionStartPromotesLocationForegroundServiceWithOngoingNotification() = runBlocking {
        recordingController.start()
        val context = ApplicationProvider.getApplicationContext<Context>()

        @Suppress("DEPRECATION")
        val serviceInfo = context.packageManager.getServiceInfo(
            ComponentName(context, RecordingForegroundService::class.java),
            0
        )
        assertThat(serviceInfo.foregroundServiceType and ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
            .isNotEqualTo(0)

        val controller = Robolectric.buildService(
            RecordingForegroundService::class.java,
            Intent(RecordingForegroundService.ACTION_START)
        )
        val service = controller.create().startCommand(0, 0).get()
        val shadowService = shadowOf(service)

        assertThat(shadowService.lastForegroundNotificationId)
            .isEqualTo(RecordingNotificationBuilder.NOTIFICATION_ID)
        val notification = checkNotNull(shadowService.lastForegroundNotification)
        assertThat(NotificationCompat.getActionCount(notification)).isEqualTo(1)
        assertThat(NotificationCompat.getAction(notification, 0)?.title?.toString()).isEqualTo("Pause")
        controller.destroy()
        Unit
    }

    @Test
    fun pendingStartupNotificationHasNoUntargetedActionButtons() {
        val controller = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val service = controller.get()
        service.onStartCommand(Intent(RecordingForegroundService.ACTION_START), 0, nextId())
        val notification = checkNotNull(shadowOf(service).lastForegroundNotification)

        assertThat(NotificationCompat.getActionCount(notification)).isEqualTo(0)
        drainMainLooper()
        controller.destroy()
    }

    @Test
    fun pauseResumeAndStopActionsManageForegroundLifecycle() = runBlocking {
        recordingController.start()
        val serviceController = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val service = serviceController.get()
        val shadowService = shadowOf(service)

        service.onStartCommand(Intent(RecordingForegroundService.ACTION_START), Service.START_FLAG_RETRY, nextId())
        assertThat(shadowService.isStoppedBySelf).isFalse()

        val pauseAction = actionIntentOf(checkNotNull(shadowService.lastForegroundNotification), "Pause")
        deliverPendingIntent(service, pauseAction)
        waitUntilRecordingPhase(RecordingPhase.PAUSED)

        val resumeAction = postedResume()
        deliverPendingIntent(service, resumeAction)
        waitUntilRecordingPhase(RecordingPhase.WAITING_FOR_FIX)

        service.onStartCommand(Intent(RecordingForegroundService.ACTION_STOP_SERVICE), 0, nextId())
        ShadowLooper.idleMainLooper()
        assertThat(shadowService.isForegroundStopped).isTrue()
        assertThat(shadowService.isStoppedBySelf).isTrue()
        serviceController.destroy()
        Unit
    }

    @Test
    fun stopHeldBeforePromotionStopsTheServiceOnceItPromotes() {
        promotionGate.startRequested("asked")
        assertThat(promotionGate.stopNowOrWhenPromoted()).isFalse()

        val controller = Robolectric.buildService(
            RecordingForegroundService::class.java,
            Intent(RecordingForegroundService.ACTION_START)
                .putExtra(RecordingForegroundService.EXTRA_START_REQUEST_ID, "asked")
        )
        val shadowService = shadowOf(controller.create().startCommand(0, 0).get())

        assertThat(shadowService.lastForegroundNotificationId)
            .isEqualTo(RecordingNotificationBuilder.NOTIFICATION_ID)
        assertThat(shadowService.isForegroundStopped).isTrue()
        assertThat(shadowService.isStoppedBySelf).isTrue()
        controller.destroy()
    }

    @Test
    fun staleWalkPauseActionDoesNotPauseRecordingAfterHandOff() = runBlocking {
        val hike = seedFollowableHike("handoff-trail")
        assertThat(trailWalkController.startByHand(hike.id)).isTrue()
        val walkKey = checkNotNull(trailWalkController.sessionState.value.activeWalkKey)

        val serviceController = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val service = serviceController.get()
        service.onStartCommand(Intent(RecordingForegroundService.ACTION_START), 0, nextId())
        val oldWalkPause = actionIntentOf(checkNotNull(shadowOf(service).lastForegroundNotification), "Pause")

        val handOff = trailWalkController.handOffToRecording(walkKey)
        recordingController.start(carrying = handOff.seed)
        waitUntilRecordingPhase(RecordingPhase.WAITING_FOR_FIX)
        service.onStartCommand(Intent(RecordingForegroundService.ACTION_START), 0, nextId())

        deliverPendingIntent(service, oldWalkPause)
        awaitActions(service)

        assertThat(recordingController.state.value.phase).isEqualTo(RecordingPhase.WAITING_FOR_FIX)
        assertThat(shadowOf(service).isStoppedBySelf).isFalse()

        val currentRecordingPause = actionIntentOf(checkNotNull(shadowOf(service).lastForegroundNotification), "Pause")
        deliverPendingIntent(service, currentRecordingPause)
        waitUntilRecordingPhase(RecordingPhase.PAUSED)
        serviceController.destroy()
        Unit
    }

    @Test
    fun staleWalkActionsDoNotAffectSecondWalkOfSameTrail() = runBlocking {
        val hike = seedFollowableHike("same-trail")
        assertThat(trailWalkController.startByHand(hike.id)).isTrue()

        val serviceController = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val service = serviceController.get()
        service.onStartCommand(Intent(RecordingForegroundService.ACTION_START), 0, nextId())
        val walkOnePause = actionIntentOf(checkNotNull(shadowOf(service).lastForegroundNotification), "Pause")

        deliverPendingIntent(service, walkOnePause)
        waitUntilWalkPhase(TrailWalkPhase.PAUSED)
        val walkOneResume = postedResume()

        trailWalkController.endWalk()
        // The second walk starts at the same clock time as the first: only its walk ID tells them apart.
        assertThat(trailWalkController.startByHand(hike.id)).isTrue()
        service.onStartCommand(Intent(RecordingForegroundService.ACTION_START), 0, nextId())

        deliverPendingIntent(service, walkOnePause)
        awaitActions(service)
        assertThat(trailWalkController.sessionState.value.phase).isEqualTo(TrailWalkPhase.FOLLOWING)

        val walkTwoPause = actionIntentOf(checkNotNull(shadowOf(service).lastForegroundNotification), "Pause")
        deliverPendingIntent(service, walkTwoPause)
        waitUntilWalkPhase(TrailWalkPhase.PAUSED)

        deliverPendingIntent(service, walkOneResume)
        awaitActions(service)
        assertThat(trailWalkController.sessionState.value.phase).isEqualTo(TrailWalkPhase.PAUSED)

        val walkTwoResume = postedResume()
        deliverPendingIntent(service, walkTwoResume)
        waitUntilWalkPhase(TrailWalkPhase.FOLLOWING)
        serviceController.destroy()
        Unit
    }

    @Test
    fun staleRecordingResumeDoesNotRestartDifferentPausedRecordingOrWalk() = runBlocking {
        recordingController.start()
        recordingController.pause()
        waitUntilRecordingPhase(RecordingPhase.PAUSED)
        val recordingOneResume = postedResume()

        recordingController.discard()
        waitUntilRecordingPhase(RecordingPhase.IDLE)

        recordingController.start()
        recordingController.pause()
        waitUntilRecordingPhase(RecordingPhase.PAUSED)
        val recordingTwoResume = postedResume()

        val serviceController = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val service = serviceController.get()
        service.onStartCommand(Intent(RecordingForegroundService.ACTION_START), 0, nextId())

        deliverPendingIntent(service, recordingOneResume)
        awaitActions(service)
        assertThat(recordingController.state.value.phase).isEqualTo(RecordingPhase.PAUSED)

        deliverPendingIntent(service, recordingTwoResume)
        waitUntilRecordingPhase(RecordingPhase.WAITING_FOR_FIX)
        recordingController.discard()
        waitUntilRecordingPhase(RecordingPhase.IDLE)

        val hike = seedFollowableHike("paused-walk-trail")
        assertThat(trailWalkController.startByHand(hike.id)).isTrue()
        assertThat(trailWalkController.pause()).isTrue()
        waitUntilWalkPhase(TrailWalkPhase.PAUSED)

        deliverPendingIntent(service, recordingOneResume)
        awaitActions(service)
        assertThat(trailWalkController.sessionState.value.phase).isEqualTo(TrailWalkPhase.PAUSED)
        serviceController.destroy()
        Unit
    }

    @Test
    fun staleNotNowDoesNotDismissNewerArrivalAndCurrentNotNowDismissesIt() = runBlocking {
        val hike = seedFollowableHike("arrival-trail")
        assertThat(trailWalkController.confirmArrival(hike)).isEqualTo(TrailArrivalStart.CONFIRMING)

        val serviceController = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val service = serviceController.get()
        service.onStartCommand(Intent(RecordingForegroundService.ACTION_START), 0, nextId())
        val arrivalOneNotNow = actionIntentOf(checkNotNull(shadowOf(service).lastForegroundNotification), "Not Now")

        trailWalkController.dismissArrival()
        assertThat(trailWalkController.sessionState.value.arrivingTrail).isNull()

        assertThat(trailWalkController.confirmArrival(hike)).isEqualTo(TrailArrivalStart.CONFIRMING)
        val secondArrival = checkNotNull(trailWalkController.sessionState.value.arrivingTrail)
        service.onStartCommand(Intent(RecordingForegroundService.ACTION_START), 0, nextId())
        val arrivalTwoNotNow = actionIntentOf(checkNotNull(shadowOf(service).lastForegroundNotification), "Not Now")

        deliverPendingIntent(service, arrivalOneNotNow)
        awaitActions(service)
        assertThat(trailWalkController.sessionState.value.arrivingTrail).isEqualTo(secondArrival)
        assertThat(shadowOf(service).isStoppedBySelf).isFalse()

        deliverPendingIntent(service, arrivalTwoNotNow)
        waitUntilArrivalCleared()
        waitUntilStoppedBySelf(service)
        serviceController.destroy()
        Unit
    }

    @Test
    fun missingIdentityAndStaleActionOnIdleRecreatedServiceDoNothingAndStopService() = runBlocking {
        recordingController.start()
        val serviceOneController = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val serviceOne = serviceOneController.get()
        serviceOne.onStartCommand(Intent(RecordingForegroundService.ACTION_START), 0, nextId())
        val stalePause = actionIntentOf(checkNotNull(shadowOf(serviceOne).lastForegroundNotification), "Pause")
        serviceOneController.destroy()

        // Missing identity never pauses an active recording.
        val activeServiceController = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val activeService = activeServiceController.get()
        activeService.onStartCommand(Intent(RecordingForegroundService.ACTION_START), 0, nextId())
        activeService.onStartCommand(Intent(RecordingForegroundService.ACTION_PAUSE), 0, nextId())
        awaitActions(activeService)
        assertThat(recordingController.state.value.phase).isEqualTo(RecordingPhase.WAITING_FOR_FIX)
        assertThat(shadowOf(activeService).isStoppedBySelf).isFalse()
        activeServiceController.destroy()

        // After the recording ends and the service is recreated idle, delivering the stale action stops it.
        recordingController.discard()
        waitUntilRecordingPhase(RecordingPhase.IDLE)

        val idleServiceController = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val idleService = idleServiceController.get()
        deliverPendingIntent(idleService, stalePause)
        waitUntilStoppedBySelf(idleService)
        idleServiceController.destroy()
        Unit
    }

    @Test
    fun staleActionOnActionOnlyInstanceStopsItAndLeavesRestoredPausedRecording() = runBlocking {
        recordingController.start()
        recordingController.pause()
        waitUntilRecordingPhase(RecordingPhase.PAUSED)
        val oldRecordingResume = postedResume()
        recordingController.discard()
        waitUntilRecordingPhase(RecordingPhase.IDLE)

        // A paused recording under way with no service running, as one restored with pause reminders off.
        recordingController.start()
        recordingController.pause()
        waitUntilRecordingPhase(RecordingPhase.PAUSED)
        clearQueuedStartedServices()

        val serviceController = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val service = serviceController.get()
        deliverPendingIntent(service, oldRecordingResume)
        awaitActions(service)

        assertThat(recordingController.state.value.phase).isEqualTo(RecordingPhase.PAUSED)
        assertThat(shadowOf(service).isStoppedBySelf).isTrue()
        assertThat(shadowOf(service).lastForegroundNotification).isNull()
        serviceController.destroy()
        Unit
    }

    private suspend fun seedFollowableHike(id: String): Hike {
        val result = hikeRepository.importGpxBytes(
            bytes = TestFixtures.thumseeLoopFastGpxBytes(),
            fileName = "$id.gpx"
        )
        val imported = (result as GpxImportResult.Success).importedHikes.single()
        hikeRepository.setAutoFollowEnabled(imported.id, true)
        val hike = checkNotNull(hikeRepository.observeHike(imported.id).first())
        trailWalkController.attachForegroundHike(hike, RouteProfile.from(hike.route))
        return hike
    }

    private fun actionIntentOf(notification: Notification, expectedTitle: String): PendingIntent =
        checkNotNull(actionIntentOrNull(notification, expectedTitle)) {
            "Expected notification action '$expectedTitle' among " +
                "${NotificationCompat.getActionCount(notification)} actions"
        }

    private fun actionIntentOrNull(notification: Notification, title: String): PendingIntent? =
        (0 until NotificationCompat.getActionCount(notification))
            .mapNotNull { NotificationCompat.getAction(notification, it) }
            .firstOrNull { it.title?.toString() == title }
            ?.actionIntent

    /**
     * Resume on the notification of the outing that is paused now. It is posted from another thread
     * some time after the pause, and until then the last one can be an earlier outing's.
     */
    private fun postedResume(): PendingIntent {
        val outing = recordingController.state.value.sessionId ?: trailWalkController.sessionState.value.walkId
        checkNotNull(outing) { "Nothing is paused" }
        idleMainLooperUntil("a notification that resumes $outing") { latestResume()?.outing() == outing }
        return checkNotNull(latestResume())
    }

    private fun latestResume(): PendingIntent? =
        notificationPoster.postedNotifications.lastOrNull()?.second?.let { actionIntentOrNull(it, "Resume") }

    private fun PendingIntent.outing(): String? = shadowOf(this).savedIntent.run {
        getStringExtra(RecordingForegroundService.EXTRA_RECORDING_SESSION_ID)
            ?: getStringExtra(RecordingForegroundService.EXTRA_WALK_ID)
    }

    private fun deliverPendingIntent(service: RecordingForegroundService, pendingIntent: PendingIntent) {
        clearQueuedStartedServices()
        pendingIntent.send()
        val app = ApplicationProvider.getApplicationContext<Application>()
        val delivered = checkNotNull(shadowOf(app).nextStartedService) {
            "PendingIntent did not enqueue a service start intent"
        }
        service.onStartCommand(delivered, 0, nextId())
    }

    private fun clearQueuedStartedServices() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val shadowApp = shadowOf(app)
        while (shadowApp.nextStartedService != null) {
            // Drain earlier service start intents.
        }
    }

    private fun nextId(): Int = nextStartId++

    private fun drainMainLooper() {
        repeat(DRAIN_PASSES) {
            ShadowLooper.idleMainLooper()
        }
    }

    private fun awaitActions(service: RecordingForegroundService) =
        idleMainLooperUntil("the service to have carried out its actions") { !service.hasActionsInFlight }

    private fun waitUntilRecordingPhase(target: RecordingPhase) =
        idleMainLooperUntil("the recording to be $target") { recordingController.state.value.phase == target }

    private fun waitUntilWalkPhase(target: TrailWalkPhase) =
        idleMainLooperUntil("the walk to be $target") { trailWalkController.sessionState.value.phase == target }

    private fun waitUntilArrivalCleared() = idleMainLooperUntil("the arrival to be dismissed") {
        trailWalkController.sessionState.value.arrivingTrail == null
    }

    private fun waitUntilStoppedBySelf(service: RecordingForegroundService) =
        idleMainLooperUntil("the service to stop itself") { shadowOf(service).isStoppedBySelf }

    private companion object {
        const val DRAIN_PASSES = 5
    }
}
