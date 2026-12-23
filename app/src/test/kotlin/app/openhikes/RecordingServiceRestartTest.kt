package app.openhikes

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.location.LocationPermissionStatus
import app.openhikes.core.location.LocationRegistrationResult
import app.openhikes.core.location.RecordingController
import app.openhikes.core.location.RecordingForegroundService
import app.openhikes.core.location.RecordingNotificationBuilder
import app.openhikes.core.location.TrackJournal
import app.openhikes.core.location.TrailWalkController
import app.openhikes.core.location.di.RecordingJournalDir
import app.openhikes.core.model.GpxImportResult
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingPoint
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.model.TrailWalkRecord
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.testing.android.FakeLocationFeed
import app.openhikes.core.testing.android.FakeNotificationPoster
import app.openhikes.core.testing.android.FakeRecordingServiceBridge
import app.openhikes.testing.JourneyApplication_Application
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import java.io.File
import java.time.Duration
import javax.inject.Inject
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * The service after Android ended the process under a hike and started it again: a new process, with
 * nothing in memory and no intent, over what the last one kept on disk.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = JourneyApplication_Application::class)
class RecordingServiceRestartTest {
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
    lateinit var serviceBridge: FakeRecordingServiceBridge

    @Inject
    lateinit var notificationPoster: FakeNotificationPoster

    @Inject
    lateinit var clock: TestClock

    @Inject
    @RecordingJournalDir
    lateinit var journalDir: File

    @Inject
    @IoDispatcher
    lateinit var ioDispatcher: CoroutineDispatcher

    private val application = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var restarted: ServiceController<RecordingForegroundService>

    @Before
    fun setUp() {
        hiltRule.inject()
        shadowOf(application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        notificationPoster.reset()
        createService()
    }

    @After
    fun tearDown() = runBlocking {
        serviceBridge.onStopService = null
        restarted.destroy()
        trailWalkController.endWalk()
        recordingController.discard()
        journalDir.deleteRecursively()
        Unit
    }

    @Test
    fun aServiceCarryingAHikeAsksToBeStartedAgainAndOneThatDoesNotDoesNot() = runBlocking {
        val service = restarted.get()
        recordingController.start()

        assertThat(service.onStartCommand(Intent(RecordingForegroundService.ACTION_START), 0, 1))
            .isEqualTo(Service.START_STICKY)
        // A button on the notification of an outing that is over does nothing, this included.
        assertThat(service.onStartCommand(Intent(RecordingForegroundService.ACTION_PAUSE), 0, 2))
            .isEqualTo(Service.START_STICKY)
        awaitActions(service)
        assertThat(service.onStartCommand(Intent(RecordingForegroundService.ACTION_STOP_SERVICE), 0, 3))
            .isEqualTo(Service.START_NOT_STICKY)

        val refused = Robolectric.buildService(RecordingForegroundService::class.java).create()
        shadowOf(refused.get()).setThrowInStartForeground(REFUSAL)
        assertThat(refused.get().onStartCommand(Intent(RecordingForegroundService.ACTION_START), 0, 1))
            .isEqualTo(Service.START_NOT_STICKY)
        refused.destroy()
        Unit
    }

    /** With nothing on disk to say that the hiker paused, a restart would go on recording. */
    @Test
    fun aServiceWhosePauseIsNowhereOnDiskAsksForNoRestartUntilItIsOrIsOver() = runBlocking {
        val service = restarted.get()
        recordingController.start()
        assertThat(service.onStartCommand(Intent(RecordingForegroundService.ACTION_START), 0, 1))
            .isEqualTo(Service.START_STICKY)

        blockEveryWrite()
        recordingController.pause()
        assertThat(answerAskedForAgain(service, startId = 2)).isEqualTo(Service.START_NOT_STICKY)
        assertThat(shadowOf(service).isStoppedBySelf).isFalse()
        assertThat(recordingController.state.value.phase).isEqualTo(RecordingPhase.PAUSED)

        // The hiker's Resume ends it before the disk takes anything.
        recordingController.resume()
        assertThat(answerAskedForAgain(service, startId = 3)).isEqualTo(Service.START_STICKY)

        recordingController.pause()
        assertThat(answerAskedForAgain(service, startId = 4)).isEqualTo(Service.START_NOT_STICKY)
        allowWrites()
        recordingController.flushJournal()
        assertThat(answerAskedForAgain(service, startId = 5)).isEqualTo(Service.START_STICKY)
    }

    @Test
    fun aRecordingGoesOnUnderItsNotificationWithTheTimeBetweenLeftOut() = runBlocking {
        leaveARecordingUnderWay()
        clock.advanceBy(Duration.ofSeconds(40))

        val answer = restart()

        val state = recordingController.state.value
        assertThat(answer).isEqualTo(Service.START_STICKY)
        assertThat(state.sessionId).isEqualTo(SESSION)
        assertThat(state.phase).isEqualTo(RecordingPhase.RECORDING)
        assertThat(locationFeed.activeProfile.value).isNotNull()
        assertThat(recordingController.stats.value.pointCount).isEqualTo(2)
        val service = shadowOf(restarted.get())
        assertThat(service.isStoppedBySelf).isFalse()
        assertThat(service.lastForegroundNotificationId).isEqualTo(RecordingNotificationBuilder.NOTIFICATION_ID)
        assertThat(shade()).isEmpty()

        // Its end is the service's end, as in the process that started it.
        recordingController.discard()
        waitUntil { service.isStoppedBySelf }
        assertThat(service.isStoppedBySelf).isTrue()
    }

    @Test
    fun aRecordingThatCannotGoOnIsToldAndLeftAsItWas() = runBlocking {
        val whys = listOf<Pair<String, suspend () -> Unit>>(
            APP_CLOSED to { shadowOf(restarted.get()).setThrowInStartForeground(REFUSAL) },
            APP_CLOSED to { clock.advanceBy(Duration.ofMinutes(6)) },
            LOCATION_NOT_ALLOWED to { locationFeed.setPermission(LocationPermissionStatus.GRANTED_COARSE) }
        )
        leaveARecordingUnderWay()
        val journal = File(journalDir, TrackJournal.JOURNAL_FILE_NAME).readBytes()

        for ((why, happened) in whys) {
            application.getSystemService(NotificationManager::class.java).cancelAll()
            restarted.destroy()
            createService()
            happened()

            restart()

            assertThat(shade()).containsExactly("Recording stopped" to why)
            assertThat(shadowOf(restarted.get()).isStoppedBySelf).isTrue()
            assertThat(shadowOf(restarted.get()).lastForegroundNotification).isNull()
            assertThat(serviceBridge.ensureStartedCount).isEqualTo(0)
            assertThat(locationFeed.activeProfile.value).isNull()
            assertThat(File(journalDir, TrackJournal.JOURNAL_FILE_NAME).readBytes()).isEqualTo(journal)
        }

        // Opening the app brings it back, for the hiker to go on with or to save.
        locationFeed.setPermission(LocationPermissionStatus.GRANTED_FINE)
        recordingController.recoverOpenSession()
        assertThat(recordingController.state.value.phase).isEqualTo(RecordingPhase.PAUSED)
        assertThat(recordingController.stats.value.pointCount).isEqualTo(2)
    }

    @Test
    fun aRecordingTheHikerHadPausedIsNotStartedForThem() = runBlocking {
        leaveARecordingUnderWay(paused = true)

        restart()

        // Nothing of it was lost, and they know that it is not running.
        assertThat(shade()).isEmpty()
        assertThat(shadowOf(restarted.get()).isStoppedBySelf).isTrue()
        assertThat(shadowOf(restarted.get()).lastForegroundNotification).isNull()
        assertThat(locationFeed.activeProfile.value).isNull()
        assertThat(recordingController.state.value.sessionId).isNull()
    }

    @Test
    fun aRecordingTheHikerHadPausedOnAFullPhoneIsNotStartedForThemEither() = runBlocking {
        leaveARecordingUnderWay(paused = true, isPhoneFull = true)

        restart()

        assertThat(shade()).isEmpty()
        assertThat(shadowOf(restarted.get()).isStoppedBySelf).isTrue()
        assertThat(shadowOf(restarted.get()).lastForegroundNotification).isNull()
        assertThat(locationFeed.activeProfile.value).isNull()

        // Nor by opening the app, which has it waiting for them.
        recordingController.recoverOpenSession()
        assertThat(recordingController.state.value.phase).isEqualTo(RecordingPhase.PAUSED)
        assertThat(recordingController.stats.value.pointCount).isEqualTo(2)
    }

    /** Such as an arrival that was still being confirmed: nobody was following or recording yet. */
    @Test
    fun aRestartWithNothingUnderWayShowsNothingAndStops() = runBlocking {
        restart()

        assertThat(shade()).isEmpty()
        assertThat(notificationPoster.postedNotifications).isEmpty()
        assertThat(shadowOf(restarted.get()).lastForegroundNotification).isNull()
        assertThat(shadowOf(restarted.get()).isStoppedBySelf).isTrue()
    }

    @Test
    fun aFollowedTrailGoesOnUnderItsNotification() = runBlocking {
        val trail = leaveATrailBeingFollowed()

        restart()

        val walk = trailWalkController.sessionState.value
        assertThat(walk.walkedHikeId).isEqualTo(trail)
        assertThat(walk.phase).isEqualTo(TrailWalkPhase.FOLLOWING)
        assertThat(shadowOf(restarted.get()).isStoppedBySelf).isFalse()
        assertThat(shadowOf(restarted.get()).lastForegroundNotification).isNotNull()
        assertThat(shade()).isEmpty()
        assertThat(locationFeed.activeProfile.value).isNotNull()
        // The recorder looks for a recording to bring back here, and again when the app is opened;
        // finding none, it must not stop the very service the walk goes on in.
        recordingController.recoverOpenSession()
        assertThat(locationFeed.activeProfile.value).isNotNull()
        assertThat(serviceBridge.stopServiceCount).isEqualTo(0)
    }

    @Test
    fun aFollowedTrailThatCannotGoOnIsTold() = runBlocking {
        leaveATrailBeingFollowed()
        locationFeed.setPermission(LocationPermissionStatus.DENIED)

        restart()

        assertThat(shade()).containsExactly("Following stopped" to LOCATION_NOT_ALLOWED)
        assertThat(trailWalkController.sessionState.value.isWalkActive).isFalse()
        assertThat(shadowOf(restarted.get()).isStoppedBySelf).isTrue()
    }

    /** No location provider: the engine stops the service itself, before the walk is saved as paused. */
    @Test
    fun aFollowedTrailWhoseServiceIsGoneBeforeItIsToldIsToldAllTheSame() = runBlocking {
        leaveATrailBeingFollowed()
        locationFeed.nextRegistrationResult = LocationRegistrationResult.ProviderUnavailable("No provider")
        serviceBridge.onStopService = { restarted.get().onDestroy() }

        restart()

        assertThat(shade()).containsExactly("Following stopped" to APP_CLOSED)
        assertThat(trailWalkController.sessionState.value.phase).isEqualTo(TrailWalkPhase.PAUSED)
    }

    /** The app opened as the service brings the hike back, and the service started as the app does. */
    @Test
    fun theServiceAndTheLaunchOfTheAppBringARecordingBackOnceBetweenThem() = runBlocking {
        for (isServiceFirst in listOf(true, false)) {
            leaveARecordingUnderWay()
            val registrations = locationFeed.startCount

            bringBackFromBothSides(isServiceFirst)

            val state = recordingController.state.value
            assertWithMessage("service first: $isServiceFirst").that(state.phase).isEqualTo(RecordingPhase.RECORDING)
            assertThat(state.sessionId).isEqualTo(SESSION)
            assertThat(state.holdsRecording).isTrue()
            assertThat(recordingController.stats.value.pointCount).isEqualTo(2)
            assertThat(locationFeed.startCount).isEqualTo(registrations + 1)
            assertThat(shadowOf(restarted.get()).isStoppedBySelf).isFalse()
            assertThat(shade()).isEmpty()

            recordingController.discard()
            waitUntil { shadowOf(restarted.get()).isStoppedBySelf }
            restarted.destroy()
            createService()
        }
    }

    @Test
    fun aFollowedTrailTheAppIsBringingBackIsLeftToIt() = runBlocking {
        val trail = leaveATrailBeingFollowed()

        bringBackFromBothSides(isServiceFirst = false)

        assertThat(trailWalkController.sessionState.value.walkedHikeId).isEqualTo(trail)
        assertThat(trailWalkController.sessionState.value.phase).isEqualTo(TrailWalkPhase.FOLLOWING)
        assertThat(serviceBridge.ensureStartedCount).isEqualTo(1)
        assertThat(shadowOf(restarted.get()).isStoppedBySelf).isFalse()
        assertThat(shade()).isEmpty()
    }

    @Test
    fun aFollowedTrailTheServiceIsBringingBackIsNotBroughtBackByTheAppAgain() = runBlocking {
        val trail = leaveATrailBeingFollowed()

        bringBackFromBothSides(isServiceFirst = true)

        assertThat(trailWalkController.sessionState.value.walkedHikeId).isEqualTo(trail)
        assertThat(trailWalkController.sessionState.value.phase).isEqualTo(TrailWalkPhase.FOLLOWING)
        assertThat(serviceBridge.ensureStartedCount).isEqualTo(1)
        assertThat(shadowOf(restarted.get()).isStoppedBySelf).isFalse()
        assertThat(shade()).isEmpty()
    }

    /** The second side begins while the first waits for Android in the middle of bringing the hike back. */
    private suspend fun bringBackFromBothSides(isServiceFirst: Boolean) = coroutineScope {
        val android = CompletableDeferred<Unit>()
        val alreadyStarted = serviceBridge.ensureStartedCount
        serviceBridge.onEnsureStarted = { android.await() }
        // The two calls of the shell's look at launch, in its order.
        val look = suspend {
            recordingController.recoverOpenSession()
            trailWalkController.restoreAtLaunch()
        }
        val startService = {
            startId += 1
            restarted.get().onStartCommand(null, 0, startId)
        }
        val launch = if (isServiceFirst) {
            startService()
            null
        } else {
            launch(ioDispatcher) { look() }
        }
        waitUntil { serviceBridge.ensureStartedCount > alreadyStarted }
        assertThat(serviceBridge.ensureStartedCount).isEqualTo(alreadyStarted + 1)

        val second = if (isServiceFirst) launch(ioDispatcher) { look() } else null
        if (!isServiceFirst) {
            startService()
            waitUntil { shadowOf(restarted.get()).lastForegroundNotification != null }
        }
        android.complete(Unit)
        waitUntil { listOfNotNull(launch, second).all { it.isCompleted } }
        awaitActions(restarted.get())
        serviceBridge.onEnsureStarted = null
    }

    private var startId = 0

    private fun createService() {
        restarted = Robolectric.buildService(RecordingForegroundService::class.java).create()
    }

    /** Android's start of a service whose process ended: the same service, and no intent. */
    private suspend fun restart(): Int {
        startId += 1
        val answer = restarted.get().onStartCommand(null, 0, startId)
        awaitActions(restarted.get())
        return answer
    }

    private suspend fun leaveARecordingUnderWay(paused: Boolean = false, isPhoneFull: Boolean = false) {
        val journal = TrackJournal(journalDir, clock, ioDispatcher)
        journal.start(SESSION, clock.now().toEpochMilli(), title = "Morning Hike")
        for (latitude in listOf(47.71842, 47.71900)) {
            journal.append(
                RecordingPoint(
                    latitude = latitude,
                    longitude = 12.83177,
                    timestampEpochMillis = clock.now().toEpochMilli(),
                    horizontalAccuracyMeters = 4.0,
                    elevationMeters = 540.0,
                    speedMps = 1.4
                )
            )
            clock.advanceBy(Duration.ofSeconds(10))
        }
        if (isPhoneFull) check(metadataCopy.mkdirs())
        val failure = runCatching {
            if (paused) journal.pause(clock.now().toEpochMilli(), byHiker = true)
            journal.close()
        }.exceptionOrNull()
        assertThat(failure != null).isEqualTo(isPhoneFull)
    }

    /** The new copy each write of the journal's metadata makes: a folder in its place refuses it. */
    private val metadataCopy get() = File(journalDir, "${TrackJournal.METADATA_FILE_NAME}.tmp")
    private val track get() = File(journalDir, TrackJournal.JOURNAL_FILE_NAME)
    private val trackAside get() = File(journalDir, "track.aside")

    private fun blockEveryWrite() {
        check(metadataCopy.mkdirs() && track.renameTo(trackAside) && track.mkdirs())
    }

    private fun allowWrites() {
        check(metadataCopy.delete() && track.delete() && trackAside.renameTo(track))
    }

    /** What the service answers the start it asks of itself, which Android would deliver. */
    private suspend fun answerAskedForAgain(service: RecordingForegroundService, startId: Int): Int {
        var asked: Intent? = null
        waitUntil {
            asked = asked ?: shadowOf(application).nextStartedService
            asked != null
        }
        return service.onStartCommand(checkNotNull(asked) { "No new answer was offered" }, 0, startId)
    }

    private suspend fun leaveATrailBeingFollowed(): HikeId {
        val imported = hikeRepository.importGpxBytes(TestFixtures.thumseeLoopFastGpxBytes(), "trail.gpx")
        val hikeId = (imported as GpxImportResult.Success).importedHikes.single().id
        val route = checkNotNull(hikeRepository.observeHike(hikeId).first()).route
        hikeRepository.saveWalkInProgress(
            hikeId,
            TrailWalkRecord(
                hikeId = hikeId.value,
                startedAtEpochMillis = clock.now().toEpochMilli(),
                routeDistanceMeters = RouteProfile.from(route).totalDistanceMeters
            )
        ).getOrThrow()
        return hikeId
    }

    /** The title and text of what waits in the notification shade, apart from the ongoing notification. */
    private fun shade(): List<Pair<String, String>> =
        shadowOf(application.getSystemService(NotificationManager::class.java)).allNotifications
            .filter { NotificationCompat.getChannelId(it) != RecordingNotificationBuilder.CHANNEL_ID }
            .map { shown ->
                shown.extras.getCharSequence(NotificationCompat.EXTRA_TITLE).toString() to
                    shown.extras.getCharSequence(NotificationCompat.EXTRA_TEXT).toString()
            }

    private suspend fun awaitActions(service: RecordingForegroundService) {
        waitUntil { !service.hasActionsInFlight }
        assertWithMessage("still at work").that(service.hasActionsInFlight).isFalse()
    }

    private suspend fun waitUntil(condition: () -> Boolean) {
        val deadlineNanos = System.nanoTime() + WAIT_NANOS
        while (!condition() && System.nanoTime() < deadlineNanos) {
            ShadowLooper.idleMainLooper()
            delay(POLL_INTERVAL_MILLIS)
        }
    }

    private companion object {
        const val SESSION = "11111111-2222-4333-8444-555555555555"
        const val APP_CLOSED = "OpenHikes was closed. What was already saved is kept."
        const val LOCATION_NOT_ALLOWED =
            "OpenHikes may no longer use your precise location. What was already saved is kept."
        const val WAIT_NANOS = 10_000_000_000L
        const val POLL_INTERVAL_MILLIS = 15L
        val REFUSAL = SecurityException("Starting FGS with type location requires permissions")
    }
}
