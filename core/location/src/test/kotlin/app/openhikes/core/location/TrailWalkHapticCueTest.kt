package app.openhikes.core.location

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.gpx.GpxParseResult
import app.openhikes.core.common.gpx.GpxParser
import app.openhikes.core.model.ActivityHaptic
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.TrailJunction
import app.openhikes.core.model.TrailJunctionRead
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.testing.FakeAppReviewPrompt
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.TestFixtures
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The walk engine numbers a haptic cue for each change it confirms, and none for a change it did
 * not make, so every caller (the hike sheet, the map controls, the notification) is felt alike.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class TrailWalkHapticCueTest {
    private lateinit var clock: TestClock
    private lateinit var hikeRepository: DefaultTrailWalkControllerTest.WalkTestHikeRepository
    private lateinit var locationFeed: LocalFakeLocationFeed
    private lateinit var serviceBridge: LocalFakeServiceBridge
    private lateinit var hike: Hike
    private lateinit var profile: RouteProfile

    @Before
    fun setUp() {
        clock = TestClock(Instant.ofEpochMilli(START_TIME_MILLIS))
        val parsed = GpxParser.parseAll(TestFixtures.thumseeLoopFastGpxBytes()) as GpxParseResult.Success
        val track = parsed.value.first()
        hike = Hike(
            id = HikeId("thumsee-1"),
            title = TestFixtures.THUMSEE_LOOP_FAST_TITLE,
            distanceMeters = track.distanceMeters,
            dateEpochMillis = START_TIME_MILLIS,
            autoFollowEnabled = true,
            route = track.route
        )
        profile = RouteProfile.from(hike.route)
        hikeRepository = DefaultTrailWalkControllerTest.WalkTestHikeRepository(listOf(hike))
        locationFeed = LocalFakeLocationFeed()
        serviceBridge = LocalFakeServiceBridge()
    }

    @Test
    fun startPauseResumeAndAShortWalkEndedAreEachCuedOnce() = runTest {
        val controller = createController()
        controller.attachForegroundHike(hike, profile)
        assertThat(controller.cues()).isEmpty()

        assertThat(controller.startByHand(hike.id)).isTrue()
        assertThat(controller.pause()).isTrue()
        assertThat(controller.resume()).isTrue()
        assertThat(controller.endWalk()).isEqualTo(TrailWalkEnd.Discarded)
        // Ending again, with no walk under way, changes nothing and is not felt.
        controller.endWalk()

        assertThat(controller.cues()).containsExactly(
            ActivityHaptic.BEGAN,
            ActivityHaptic.PAUSED,
            ActivityHaptic.RESUMED,
            ActivityHaptic.DISCARDED
        ).inOrder()
    }

    @Test
    fun refusedChangesAreFeltAsRefusalsAndLeaveTheWalkAsItWas() = runTest {
        val controller = createController()
        controller.attachForegroundHike(hike, profile)
        assertThat(controller.startByHand(hike.id)).isTrue()

        hikeRepository.nextPersistFailure = IOException("Disk full")
        assertThat(controller.pause()).isFalse()
        assertThat(controller.sessionState.value.phase).isEqualTo(TrailWalkPhase.FOLLOWING)

        hikeRepository.nextFinishFailure = IOException("Disk full")
        assertThat(controller.endWalk()).isEqualTo(TrailWalkEnd.Refused)
        assertThat(controller.sessionState.value.phase).isEqualTo(TrailWalkPhase.FOLLOWING)

        assertThat(controller.pause()).isTrue()
        // The walk's phase is published as following before the service is asked to start; only
        // the refusal is felt, never a resume that was taken back.
        serviceBridge.nextEnsureStartedError = IllegalStateException("Background start not allowed")
        assertThat(controller.resume()).isFalse()
        assertThat(controller.sessionState.value.phase).isEqualTo(TrailWalkPhase.PAUSED)

        assertThat(controller.cues()).containsExactly(
            ActivityHaptic.BEGAN,
            ActivityHaptic.FAILED,
            ActivityHaptic.FAILED,
            ActivityHaptic.PAUSED,
            ActivityHaptic.FAILED
        ).inOrder()
    }

    @Test
    fun aRefusedStartByHandIsFeltButARefusedAutomaticStartIsNot() = runTest {
        val controller = createController()
        controller.attachForegroundHike(hike, profile)

        hikeRepository.nextPersistFailure = IOException("Disk full")
        for (coord in TestFixtures.TRAIL_POINTS.take(4)) {
            emitCoordinate(coord, stepMillis = 2_000L)
        }
        assertThat(controller.sessionState.value.isWalkActive).isFalse()
        assertThat(controller.cues()).isEmpty()

        hikeRepository.nextPersistFailure = IOException("Disk full")
        assertThat(controller.startByHand(hike.id)).isFalse()
        assertThat(controller.cues()).containsExactly(ActivityHaptic.FAILED)
    }

    @Test
    fun aWalkKeptByEndOrHandedToARecordingIsFeltAsSaved() = runTest {
        val controller = createController()
        controller.attachForegroundHike(hike, profile)
        assertThat(controller.startByHand(hike.id)).isTrue()
        for (coord in TestFixtures.TRAIL_POINTS) {
            emitCoordinate(coord, stepMillis = 15_000L)
        }
        val walkKey = checkNotNull(controller.sessionState.value.activeWalkKey)
        assertThat(controller.handOffToRecording(walkKey).end).isInstanceOf(TrailWalkEnd.Kept::class.java)

        assertThat(controller.cues()).containsExactly(ActivityHaptic.BEGAN, ActivityHaptic.SAVED).inOrder()
    }

    @Test
    fun aWalkRestoredAtLaunchIsNotFelt() = runTest {
        val first = createController()
        first.attachForegroundHike(hike, profile)
        assertThat(first.startByHand(hike.id)).isTrue()

        val relaunched = createController()
        relaunched.restoreAtLaunch()

        assertThat(relaunched.sessionState.value.phase).isEqualTo(TrailWalkPhase.FOLLOWING)
        assertThat(relaunched.sessionState.value.hapticCue).isNull()
    }

    private val cueLogs = HashMap<DefaultTrailWalkController, List<ActivityHaptic>>()

    private fun DefaultTrailWalkController.cues(): List<ActivityHaptic> = checkNotNull(cueLogs[this])

    private fun TestScope.createController(): DefaultTrailWalkController {
        val hikeClock = HikeClock(clock)
        val scope = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler))
        val settingsRepository = LocalFakeUserSettingsRepository()
        val recordingController = LocalFakeRecordingController()
        val reminderController = DefaultHikeReminderController(
            notifier = LocalFakeHikeReminderNotifier(),
            userSettingsRepository = settingsRepository,
            clock = hikeClock,
            applicationScope = scope
        ).apply {
            hasActiveRecording = { recordingController.state.value.isActive }
        }
        val context = ApplicationProvider.getApplicationContext<Context>()
        val controller = DefaultTrailWalkController(
            clock = hikeClock,
            hikeRepository = hikeRepository,
            userSettingsRepository = settingsRepository,
            weatherRepository = LocalFakeWeatherRepository(),
            locationFeed = locationFeed,
            recordingController = recordingController,
            notificationController = LiveUpdateNotificationController(
                builder = RecordingNotificationBuilder(context),
                poster = SilentNotificationPoster(),
                clock = clock
            ),
            serviceBridge = serviceBridge,
            hikeReminderController = reminderController,
            junctionProvider = object : TrailJunctionProvider {
                override suspend fun junctionsAlong(
                    profile: RouteProfile,
                    earlier: List<TrailJunction>
                ): TrailJunctionRead = TrailJunctionRead(emptyList())
            },
            junctionVoice = SilentJunctionVoice(),
            appReviewPrompt = FakeAppReviewPrompt(),
            applicationScope = scope
        )
        // Every cue published from here on, in order, read the way the shell reads them.
        val log = ArrayList<ActivityHaptic>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            activityHaptics(MutableStateFlow(RecordingSessionState()), controller.sessionState).collect { log.add(it) }
        }
        cueLogs[controller] = log
        return controller
    }

    private suspend fun emitCoordinate(coordinate: GeoCoordinate, stepMillis: Long) {
        clock.advanceBy(Duration.ofMillis(stepMillis))
        locationFeed.emitFix(
            LocationFix(
                latitude = coordinate.latitude,
                longitude = coordinate.longitude,
                timestampEpochMillis = clock.now().toEpochMilli(),
                horizontalAccuracyMeters = 6.0,
                elevationMeters = 535.0,
                speedMps = 1.4
            )
        )
    }

    private class SilentJunctionVoice : JunctionVoice {
        override val speechStatus: StateFlow<app.openhikes.core.model.JunctionSpeechStatus> =
            MutableStateFlow(app.openhikes.core.model.JunctionSpeechStatus.READY)

        override fun speak(prompt: JunctionSpeechPrompt) = Unit

        override fun stopSpeaking() = Unit
    }

    private class SilentNotificationPoster : NotificationPoster {
        override fun canPostPromotedNotifications(): Boolean = true

        override fun post(notificationId: Int, notification: android.app.Notification) = Unit

        override fun cancel(notificationId: Int) = Unit
    }

    private companion object {
        const val START_TIME_MILLIS = 1_767_225_600_000L
    }
}
