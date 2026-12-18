package app.openhikes.core.location

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.gpx.GpxParseResult
import app.openhikes.core.common.gpx.GpxParser
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.location.DefaultTrailWalkControllerTest.HeldDispatcher
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.JunctionSpeechStatus
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.TrailJunction
import app.openhikes.core.model.TrailJunctionRead
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.model.UserSettings
import app.openhikes.core.testing.FakeAppReviewPrompt
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.TestFixtures
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.CoroutineDispatcher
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

/**
 * The walk keeps the hiker's latest *Follow This Trail* and junction warnings choice over a read of
 * the store taken before it and delivered after it; see [HikerChoices].
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class HikerChoicesTest {
    private lateinit var clock: TestClock
    private lateinit var hikeRepository: DefaultTrailWalkControllerTest.WalkTestHikeRepository
    private lateinit var locationFeed: LocalFakeLocationFeed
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
    }

    @Test
    fun aCopyOfTheHikeReadWhileFollowWasOffDoesNotUndoTurningItBackOn() = runTest {
        val controller = createController()
        val followOff = hike.copy(autoFollowEnabled = false)
        controller.attachForegroundHike(hike, profile)
        controller.onAutoFollowChanged(hike.id, false)
        controller.attachForegroundHike(followOff, profile)
        assertThat(locationFeed.activeProfile.value).isNull()

        // Back on; the hike screen's read taken while Follow was still off reaches the walk after it.
        controller.onAutoFollowChanged(hike.id, true)
        controller.attachForegroundHike(followOff, profile)

        assertThat(locationFeed.activeProfile.value).isNotNull()
        walkOntoTheTrail()
        assertThat(controller.sessionState.value.phase).isEqualTo(TrailWalkPhase.FOLLOWING)
    }

    @Test
    fun aCopyOfTheHikeReadWhileFollowWasOnDoesNotUndoTurningItOff() = runTest {
        val controller = createController()
        controller.attachForegroundHike(hike, profile)

        controller.onAutoFollowChanged(hike.id, false)
        controller.attachForegroundHike(hike, profile)

        assertThat(locationFeed.activeProfile.value).isNull()
        walkOntoTheTrail()
        assertThat(controller.sessionState.value.isWalkActive).isFalse()
    }

    @Test
    fun anOlderCopySentJustBeforeFollowComesBackOnStillLosesWhenTheirCoroutinesRunOutOfOrder() = runTest {
        val dispatcher = HeldDispatcher()
        val controller = createController(dispatcher)
        val followOff = hike.copy(autoFollowEnabled = false)
        controller.attachForegroundHike(followOff, profile)
        dispatcher.runInOrder()
        assertThat(locationFeed.activeProfile.value).isNull()

        // The screen sends its copy again, then Follow is stored on: the change can reach the lock first.
        controller.attachForegroundHike(followOff, profile)
        controller.onAutoFollowChanged(hike.id, true)
        dispatcher.runNewestFirst()

        assertThat(locationFeed.activeProfile.value).isNotNull()
        walkOntoTheTrail(afterEachFix = dispatcher::runInOrder)
        assertThat(controller.sessionState.value.phase).isEqualTo(TrailWalkPhase.FOLLOWING)
    }

    @Test
    fun theRestOfANewCopyIsTakenWhileFollowStaysAsTheHikerLeftIt() = runTest {
        val controller = createController()
        controller.attachForegroundHike(hike, profile)
        controller.onAutoFollowChanged(hike.id, false)

        // Renamed on its screen meanwhile: the new name is taken, Follow stays off.
        controller.attachForegroundHike(hike.copy(customName = "Morning Loop"), profile)
        assertThat(controller.startByHand(hike.id)).isTrue()

        assertThat(controller.sessionState.value.walkedHikeTitle).isEqualTo("Morning Loop")
        emitCoordinate(TestFixtures.TRAIL_POINTS[0])
        assertThat(controller.progressState.value.followMarkerDistanceMeters).isNull()
    }

    @Test
    fun aDeletedHikeTakesTheHikersFollowChoiceWithIt() = runTest {
        val controller = createController()
        controller.attachForegroundHike(hike, profile)
        controller.onAutoFollowChanged(hike.id, false)
        controller.onHikeDeleted(hike.id)

        // A hike under the same id again, as a restored library brings it back, follows what it says.
        controller.attachForegroundHike(hike, profile)

        assertThat(locationFeed.activeProfile.value).isNotNull()
        walkOntoTheTrail()
        assertThat(controller.sessionState.value.phase).isEqualTo(TrailWalkPhase.FOLLOWING)
    }

    @Test
    fun aSettingsReadTakenBeforeJunctionWarningsCameOnDoesNotTurnThemBackOff() = runTest {
        val delivered = MutableStateFlow(UserSettings())
        val controller = createController(userSettings = LocalGatedUserSettingsRepository(delivered))
        controller.attachForegroundHike(hike, profile)
        assertThat(controller.startByHand(hike.id)).isTrue()

        assertThat(controller.setJunctionWarningsEnabled(true)).isTrue()
        // Read when the distance unit changed, just before warnings were stored on, and delivered after.
        delivered.value = UserSettings(distanceUnit = DistanceUnit.IMPERIAL, junctionWarningsEnabled = false)

        assertThat(controller.sessionState.value.isJunctionWarningsEnabled).isTrue()
        delivered.value = UserSettings(distanceUnit = DistanceUnit.IMPERIAL, junctionWarningsEnabled = true)
        assertThat(controller.sessionState.value.isJunctionWarningsEnabled).isTrue()
    }

    /** The trail's first four points, two seconds apart: enough to start a walk on its own. */
    private suspend fun walkOntoTheTrail(afterEachFix: () -> Unit = {}) {
        for (coordinate in TestFixtures.TRAIL_POINTS.take(4)) {
            emitCoordinate(coordinate)
            afterEachFix()
        }
    }

    private fun TestScope.createController(
        dispatcher: CoroutineDispatcher = UnconfinedTestDispatcher(testScheduler),
        userSettings: UserSettingsRepository = LocalFakeUserSettingsRepository()
    ): DefaultTrailWalkController {
        val scope = CoroutineScope(backgroundScope.coroutineContext + dispatcher)
        val recordingController = LocalFakeRecordingController()
        val reminderController = DefaultHikeReminderController(
            notifier = LocalFakeHikeReminderNotifier(),
            userSettingsRepository = LocalFakeUserSettingsRepository(),
            clock = clock,
            applicationScope = scope
        ).apply {
            hasActiveRecording = { recordingController.state.value.isActive }
        }
        val context = ApplicationProvider.getApplicationContext<Context>()
        return DefaultTrailWalkController(
            clock = clock,
            hikeRepository = hikeRepository,
            userSettingsRepository = userSettings,
            weatherRepository = LocalFakeWeatherRepository(),
            locationFeed = locationFeed,
            recordingController = recordingController,
            notificationController = LiveUpdateNotificationController(
                builder = RecordingNotificationBuilder(context),
                poster = LocalFakeNotificationPoster(),
                clock = clock
            ),
            serviceBridge = LocalFakeServiceBridge(),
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
    }

    private suspend fun emitCoordinate(coordinate: GeoCoordinate) {
        clock.advanceBy(Duration.ofSeconds(2))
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
        override val speechStatus: StateFlow<JunctionSpeechStatus> = MutableStateFlow(JunctionSpeechStatus.READY)

        override fun speak(prompt: JunctionSpeechPrompt) = Unit

        override fun stopSpeaking() = Unit
    }

    private companion object {
        const val START_TIME_MILLIS = 1_767_225_600_000L
    }
}
