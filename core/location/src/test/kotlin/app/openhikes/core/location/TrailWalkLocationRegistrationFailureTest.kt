package app.openhikes.core.location

import android.app.Notification
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.gpx.GpxParseResult
import app.openhikes.core.common.gpx.GpxParser
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.JunctionSpeechStatus
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.TrailJunction
import app.openhikes.core.model.TrailJunctionRead
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.testing.FakeAppReviewPrompt
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.TestFixtures
import com.google.common.truth.Truth.assertThat
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class TrailWalkLocationRegistrationFailureTest {
    private lateinit var clock: TestClock
    private lateinit var hikeRepository: DefaultTrailWalkControllerTest.WalkTestHikeRepository
    private lateinit var settingsRepository: LocalFakeUserSettingsRepository
    private lateinit var weatherRepository: LocalFakeWeatherRepository
    private lateinit var reminderNotifier: LocalFakeHikeReminderNotifier
    private lateinit var locationFeed: LocalFakeLocationFeed
    private lateinit var recordingController: LocalFakeRecordingController
    private lateinit var serviceBridge: LocalFakeServiceBridge
    private lateinit var notificationController: LiveUpdateNotificationController
    private lateinit var hike: Hike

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
        hikeRepository = DefaultTrailWalkControllerTest.WalkTestHikeRepository(listOf(hike))
        settingsRepository = LocalFakeUserSettingsRepository()
        weatherRepository = LocalFakeWeatherRepository()
        reminderNotifier = LocalFakeHikeReminderNotifier()
        locationFeed = LocalFakeLocationFeed()
        recordingController = LocalFakeRecordingController()
        serviceBridge = LocalFakeServiceBridge()
        val context = ApplicationProvider.getApplicationContext<Context>()
        notificationController = LiveUpdateNotificationController(
            builder = RecordingNotificationBuilder(context),
            poster = object : NotificationPoster {
                override fun canPostPromotedNotifications(): Boolean = true
                override fun post(notificationId: Int, notification: Notification) = Unit
                override fun cancel(notificationId: Int) = Unit
            },
            clock = clock
        )
    }

    @Test
    fun manualStartAndResumeFailSafelyWhenLocationRegistrationIsUnavailableAndRetrySucceeds() = runTest {
        val controller = createController()
        locationFeed.startRegistrationResult = {
            LocationRegistrationResult.ProviderUnavailable("No GPS provider")
        }

        assertThat(controller.startByHand(hike.id)).isFalse()
        assertThat(controller.sessionState.value.phase).isNull()
        assertThat(controller.sessionState.value.permissionIssue)
            .isEqualTo(TrailWalkPermissionIssue.LOCATION_UNAVAILABLE)
        assertThat(locationFeed.activeProfile.value).isNull()
        assertThat(serviceBridge.stopServiceCount).isAtLeast(1)

        // Retry succeeds once registration is available.
        locationFeed.startRegistrationResult = { LocationRegistrationResult.Registered }
        assertThat(controller.startByHand(hike.id)).isTrue()
        assertThat(controller.sessionState.value.phase).isEqualTo(TrailWalkPhase.FOLLOWING)
        assertThat(controller.sessionState.value.permissionIssue).isNull()
        assertThat(locationFeed.activeProfile.value).isNotNull()

        // Pause, fail registration on resume, verify walk stays paused and service stops.
        assertThat(controller.pause()).isTrue()
        assertThat(controller.sessionState.value.phase).isEqualTo(TrailWalkPhase.PAUSED)
        val stopsBeforeResume = serviceBridge.stopServiceCount

        locationFeed.startRegistrationResult = {
            LocationRegistrationResult.ProviderUnavailable("GPS lost")
        }
        locationFeed.updateRegistrationResult = {
            LocationRegistrationResult.ProviderUnavailable("GPS lost")
        }
        assertThat(controller.resume()).isFalse()
        assertThat(controller.sessionState.value.phase).isEqualTo(TrailWalkPhase.PAUSED)
        assertThat(controller.sessionState.value.permissionIssue)
            .isEqualTo(TrailWalkPermissionIssue.LOCATION_UNAVAILABLE)
        assertThat(locationFeed.activeProfile.value).isNull()
        assertThat(serviceBridge.stopServiceCount).isGreaterThan(stopsBeforeResume)

        // The map controls' keyed resume reports the same retryable explanation.
        val walkKey = controller.sessionState.value.activeWalkKey!!
        assertThat(controller.resume(walkKey)).isEqualTo(TrailWalkPhaseChange.PERMISSION_DENIED)
        assertThat(controller.sessionState.value.phase).isEqualTo(TrailWalkPhase.PAUSED)
        assertThat(controller.sessionState.value.permissionIssue)
            .isEqualTo(TrailWalkPermissionIssue.LOCATION_UNAVAILABLE)

        // Retry resume succeeds.
        locationFeed.startRegistrationResult = { LocationRegistrationResult.Registered }
        locationFeed.updateRegistrationResult = { LocationRegistrationResult.Registered }
        assertThat(controller.resume()).isTrue()
        assertThat(controller.sessionState.value.phase).isEqualTo(TrailWalkPhase.FOLLOWING)
        assertThat(controller.sessionState.value.permissionIssue).isNull()
        assertThat(locationFeed.activeProfile.value).isNotNull()
    }

    @Test
    fun aWalkRunsOnlyOnceItsLocationRequestIsTaken() = runTest {
        val controller = createController()
        val runningWhileAsked = mutableListOf<Boolean>()
        var answer: LocationRegistrationResult = LocationRegistrationResult.ProviderUnavailable("Location is off")
        locationFeed.startRegistrationResult = {
            assertThat(controller.sessionState.value.isFollowing).isTrue()
            runningWhileAsked += controller.sessionState.value.isRunning
            answer
        }

        assertThat(controller.startByHand(hike.id)).isFalse()
        assertThat(controller.sessionState.value.isRunning).isFalse()

        answer = LocationRegistrationResult.Registered
        assertThat(controller.startByHand(hike.id)).isTrue()
        assertThat(controller.sessionState.value.isRunning).isTrue()

        assertThat(controller.pause()).isTrue()
        assertThat(controller.sessionState.value.isRunning).isFalse()
        locationFeed.stopUpdates()
        assertThat(controller.resume()).isTrue()
        assertThat(controller.sessionState.value.isRunning).isTrue()

        locationFeed.stopUpdates()
        val relaunched = createController()
        locationFeed.startRegistrationResult = {
            runningWhileAsked += relaunched.sessionState.value.isRunning
            LocationRegistrationResult.Registered
        }
        relaunched.restoreAtLaunch()
        assertThat(relaunched.sessionState.value.isRunning).isTrue()
        assertThat(runningWhileAsked).isNotEmpty()
        assertThat(runningWhileAsked).doesNotContain(true)
    }

    @Test
    fun recoveryPausesWalkAndStopsUnusedServiceWhenLocationRegistrationFails() = runTest {
        val firstController = createController()
        assertThat(firstController.startByHand(hike.id)).isTrue()
        assertThat(firstController.sessionState.value.phase).isEqualTo(TrailWalkPhase.FOLLOWING)

        locationFeed.stopUpdates()
        locationFeed.startRegistrationResult = {
            LocationRegistrationResult.ProviderUnavailable("No provider on recovery")
        }
        val stopsBeforeRecovery = serviceBridge.stopServiceCount

        val secondController = createController()
        secondController.restoreAtLaunch()

        assertThat(secondController.sessionState.value.phase).isEqualTo(TrailWalkPhase.PAUSED)
        assertThat(secondController.sessionState.value.walkedHikeId).isEqualTo(hike.id)
        assertThat(locationFeed.activeProfile.value).isNull()
        assertThat(serviceBridge.stopServiceCount).isGreaterThan(stopsBeforeRecovery)
    }

    private fun TestScope.createController(): DefaultTrailWalkController {
        val hikeClock = HikeClock(clock)
        val scope = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler))
        val reminderController = DefaultHikeReminderController(
            notifier = reminderNotifier,
            userSettingsRepository = settingsRepository,
            clock = hikeClock,
            applicationScope = scope
        ).apply {
            hasActiveRecording = { recordingController.state.value.isActive }
        }
        return DefaultTrailWalkController(
            clock = hikeClock,
            hikeRepository = hikeRepository,
            userSettingsRepository = settingsRepository,
            weatherRepository = weatherRepository,
            locationFeed = locationFeed,
            recordingController = recordingController,
            notificationController = notificationController,
            outings = OutingOwner(serviceBridge),
            hikeReminderController = reminderController,
            junctionProvider = object : TrailJunctionProvider {
                override suspend fun junctionsAlong(
                    profile: RouteProfile,
                    earlier: List<TrailJunction>
                ): TrailJunctionRead = TrailJunctionRead(emptyList())
            },
            junctionVoice = object : JunctionVoice {
                override val speechStatus: StateFlow<JunctionSpeechStatus> =
                    MutableStateFlow(JunctionSpeechStatus.READY)
                override fun speak(prompt: JunctionSpeechPrompt) = Unit
                override fun stopSpeaking() = Unit
            },
            appReviewPrompt = FakeAppReviewPrompt(),
            applicationScope = scope
        )
    }

    private companion object {
        const val START_TIME_MILLIS = 1_710_000_000_000L
    }
}
