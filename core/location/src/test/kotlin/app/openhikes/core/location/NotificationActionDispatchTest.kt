package app.openhikes.core.location

import android.app.Application
import android.app.Notification
import android.app.PendingIntent
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.gpx.GpxParseResult
import app.openhikes.core.common.gpx.GpxParser
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.JunctionSpeechStatus
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.TrailJunction
import app.openhikes.core.model.TrailJunctionRead
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.model.UserSettings
import app.openhikes.core.testing.FakeAppReviewPrompt
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.TestFixtures
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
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
 * Notification Pause, Resume and Not Now delivered after the app's process was recreated: each
 * action is the real `PendingIntent` an earlier process's notification held, sent and read back
 * as the service reads it, and carried out to completion by a fresh recording and walk engine
 * over the same journal and library. It reaches only the outing it was shown for.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class NotificationActionDispatchTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var clock: TestClock
    private lateinit var hike: Hike
    private lateinit var walkRepository: DefaultTrailWalkControllerTest.WalkTestHikeRepository
    private lateinit var recordingRepository: LocalFakeHikeRepository
    private lateinit var journalDir: File

    @Before
    fun setUp() {
        clock = TestClock(Instant.ofEpochMilli(START_TIME_MILLIS))
        val track = (GpxParser.parseAll(TestFixtures.thumseeLoopFastGpxBytes()) as GpxParseResult.Success).value.first()
        hike = Hike(
            id = HikeId("thumsee-1"),
            title = TestFixtures.THUMSEE_LOOP_FAST_TITLE,
            distanceMeters = track.distanceMeters,
            dateEpochMillis = START_TIME_MILLIS,
            autoFollowEnabled = true,
            route = track.route
        )
        walkRepository = DefaultTrailWalkControllerTest.WalkTestHikeRepository(listOf(hike))
        recordingRepository = LocalFakeHikeRepository()
        journalDir = tempFolder.newFolder()
    }

    @Test
    fun aRecordingsActionsReachItAfterRecreationAndNeverTheRecordingThatReplacedIt() = runTest {
        val first = launchProcess()
        val (oldPause, oldResume) = try {
            first.recording.controller.start()
            val pause = first.recordingAction("Pause")
            first.recording.controller.pause()
            val resume = first.recordingAction("Resume")
            first.recording.controller.flushJournal()
            pause to resume
        } finally {
            first.end()
        }

        val second = launchProcess()
        try {
            val recording = second.recording.controller
            recording.recoverOpenSession(automaticallyResume = false)
            assertThat(recording.state.value.phase).isEqualTo(RecordingPhase.PAUSED)

            // The restored recording is the one the actions were shown for: they still work.
            second.deliver(oldResume)
            assertThat(recording.state.value.phase).isNotEqualTo(RecordingPhase.PAUSED)
            second.deliver(oldPause)
            assertThat(recording.state.value.phase).isEqualTo(RecordingPhase.PAUSED)

            recording.discard()
            recording.start()
            val replacement = checkNotNull(recording.state.value.sessionId)
            second.deliver(oldPause)
            assertThat(recording.state.value.phase).isEqualTo(RecordingPhase.WAITING_FOR_FIX)
            recording.pause()
            second.deliver(oldResume)
            assertThat(recording.state.value.phase).isEqualTo(RecordingPhase.PAUSED)
            assertThat(recording.state.value.sessionId).isEqualTo(replacement)

            // A recording's action never falls back to a walk.
            recording.discard()
            second.walk.attachForegroundHike(hike, RouteProfile.from(hike.route))
            assertThat(second.walk.startByHand(hike.id)).isTrue()
            second.walk.pause()
            second.deliver(oldResume)
            assertThat(second.walk.sessionState.value.phase).isEqualTo(TrailWalkPhase.PAUSED)

            second.deliver(second.recordingAction("Resume", from = second.walkPoster))
            assertThat(second.walk.sessionState.value.phase).isEqualTo(TrailWalkPhase.FOLLOWING)
        } finally {
            second.end()
        }
    }

    @Test
    fun aWalksActionsReachItAfterRecreationAndNeverASecondWalkOfTheTrailOrTheRecordingItBecame() = runTest {
        val first = launchProcess()
        val (walkOnePause, walkOneResume) = try {
            first.walk.attachForegroundHike(hike, RouteProfile.from(hike.route))
            assertThat(first.walk.startByHand(hike.id)).isTrue()
            val pause = first.recordingAction("Pause", from = first.walkPoster)
            first.walk.pause()
            val resume = first.recordingAction("Resume", from = first.walkPoster)
            pause to resume
        } finally {
            first.end()
        }

        val second = launchProcess()
        try {
            val walk = second.walk
            walk.restoreAtLaunch()
            val restored = checkNotNull(walk.sessionState.value.activeWalkKey)
            second.deliver(walkOneResume)
            assertThat(walk.sessionState.value.phase).isEqualTo(TrailWalkPhase.FOLLOWING)

            // A second walk of the trail, begun at the very same clock time as the first.
            walk.endWalk()
            walk.attachForegroundHike(hike, RouteProfile.from(hike.route))
            assertThat(walk.startByHand(hike.id)).isTrue()
            assertThat(walk.sessionState.value.activeWalkKey).isEqualTo(restored)
            second.deliver(walkOnePause)
            assertThat(walk.sessionState.value.phase).isEqualTo(TrailWalkPhase.FOLLOWING)

            val walkTwoPause = second.recordingAction("Pause", from = second.walkPoster)
            second.deliver(walkTwoPause)
            assertThat(walk.sessionState.value.phase).isEqualTo(TrailWalkPhase.PAUSED)
            second.deliver(walkOneResume)
            assertThat(walk.sessionState.value.phase).isEqualTo(TrailWalkPhase.PAUSED)
            second.deliver(second.recordingAction("Resume", from = second.walkPoster))
            assertThat(walk.sessionState.value.phase).isEqualTo(TrailWalkPhase.FOLLOWING)

            // Handed to a recording, the walk's Pause leaves the recording alone.
            val handOff = walk.handOffToRecording(checkNotNull(walk.sessionState.value.activeWalkKey))
            second.recording.controller.start(carrying = handOff.seed)
            val recordingPhase = second.recording.controller.state.value.phase
            assertThat(recordingPhase).isNotEqualTo(RecordingPhase.PAUSED)
            second.deliver(walkTwoPause)
            second.deliver(walkOnePause)
            assertThat(second.recording.controller.state.value.phase).isEqualTo(recordingPhase)
        } finally {
            second.end()
        }
    }

    @Test
    fun anArrivalsNotNowNeverDismissesALaterArrivalAtTheSameTrail() = runTest {
        val first = launchProcess()
        val firstNotNow = try {
            assertThat(first.walk.confirmArrival(hike)).isEqualTo(TrailArrivalStart.CONFIRMING)
            first.recordingAction("Not Now", from = first.walkPoster)
        } finally {
            first.end()
        }

        val second = launchProcess()
        try {
            val walk = second.walk
            assertThat(walk.confirmArrival(hike)).isEqualTo(TrailArrivalStart.CONFIRMING)
            val secondArrival = checkNotNull(walk.sessionState.value.arrivingTrail)
            second.deliver(firstNotNow)
            assertThat(walk.sessionState.value.arrivingTrail).isEqualTo(secondArrival)

            walk.dismissArrival()
            assertThat(walk.confirmArrival(hike)).isEqualTo(TrailArrivalStart.CONFIRMING)
            val thirdArrival = checkNotNull(walk.sessionState.value.arrivingTrail)
            val secondNotNow = second.recordingAction("Not Now", from = second.walkPoster)
            walk.dismissArrival()
            assertThat(walk.confirmArrival(hike)).isEqualTo(TrailArrivalStart.CONFIRMING)
            val fourthArrival = checkNotNull(walk.sessionState.value.arrivingTrail)
            assertThat(fourthArrival.arrivalId).isNotEqualTo(thirdArrival.arrivalId)
            second.deliver(secondNotNow)
            assertThat(walk.sessionState.value.arrivingTrail).isEqualTo(fourthArrival)

            second.deliver(second.recordingAction("Not Now", from = second.walkPoster))
            assertThat(walk.sessionState.value.arrivingTrail).isNull()
        } finally {
            second.end()
        }
    }

    /** One process of the app: a recording engine over the shared journal and a walk engine beside it. */
    private class Process(
        val recording: RecordingEngineLaunch,
        val walk: DefaultTrailWalkController,
        val walkPoster: LocalFakeNotificationPoster,
        private val walkScope: CoroutineScope
    ) {
        /** The action titled [title] on the newest notification [from] posted that offers one. */
        fun recordingAction(
            title: String,
            from: LocalFakeNotificationPoster = recording.notificationPoster
        ): PendingIntent {
            val notifications: List<Notification> = synchronized(from.posted) { from.posted.toList() }
            return notifications.asReversed().firstNotNullOfOrNull { notification ->
                (0 until NotificationCompat.getActionCount(notification))
                    .mapNotNull { NotificationCompat.getAction(notification, it) }
                    .firstOrNull { it.title?.toString() == title }
                    ?.actionIntent
            } ?: error("No notification offered '$title'")
        }

        /** Sends [action] as the system does and carries it out, as the service would, to completion. */
        suspend fun deliver(action: PendingIntent) {
            val shadowApp = shadowOf(ApplicationProvider.getApplicationContext<Application>())
            while (shadowApp.nextStartedService != null) {
                // Drop starts queued before this one.
            }
            action.send()
            val intent = checkNotNull(shadowApp.nextStartedService) { "The action started no service" }
            NotificationActionDispatch.perform(
                action = intent.action,
                target = NotificationActionDispatch.readTarget(intent),
                recordingController = recording.controller,
                trailWalkController = walk
            )
        }

        fun end() {
            walkScope.cancel()
            recording.end()
        }
    }

    private fun TestScope.launchProcess(): Process {
        val hikeClock = HikeClock(clock)
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val recording =
            launchRecordingEngine(dispatcher, journalDir, LibraryStorage.Durable, clock, recordingRepository)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val settings = LocalFakeUserSettingsRepository(UserSettings(backgroundTrailTrackingEnabled = true))
        val poster = LocalFakeNotificationPoster()
        val walk = DefaultTrailWalkController(
            clock = hikeClock,
            hikeRepository = walkRepository,
            userSettingsRepository = settings,
            weatherRepository = LocalFakeWeatherRepository(),
            locationFeed = recording.locationFeed,
            recordingController = recording.controller,
            notificationController = LiveUpdateNotificationController(
                builder = RecordingNotificationBuilder(ApplicationProvider.getApplicationContext()),
                poster = poster,
                clock = clock
            ),
            serviceBridge = LocalFakeServiceBridge(),
            hikeReminderController = DefaultHikeReminderController(
                notifier = LocalFakeHikeReminderNotifier(),
                userSettingsRepository = settings,
                clock = hikeClock,
                applicationScope = scope
            ),
            junctionProvider = NoJunctions,
            junctionVoice = SilentJunctionVoice(),
            appReviewPrompt = FakeAppReviewPrompt(),
            applicationScope = scope
        )
        return Process(recording, walk, poster, scope)
    }

    private class SilentJunctionVoice : JunctionVoice {
        override val speechStatus: StateFlow<JunctionSpeechStatus> = MutableStateFlow(JunctionSpeechStatus.READY)

        override fun speak(prompt: JunctionSpeechPrompt) = Unit

        override fun stopSpeaking() = Unit
    }

    private object NoJunctions : TrailJunctionProvider {
        override suspend fun junctionsAlong(profile: RouteProfile, earlier: List<TrailJunction>) =
            TrailJunctionRead(emptyList())
    }

    private companion object {
        const val START_TIME_MILLIS = 1_750_000_000_000L
    }
}
