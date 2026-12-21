package app.openhikes.core.location

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeWalk
import app.openhikes.core.model.JunctionSpeechStatus
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.TrailJunction
import app.openhikes.core.model.TrailJunctionRead
import app.openhikes.core.model.TrailWalkEndReason
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.model.TrailWalkPolicy
import app.openhikes.core.testing.FakeAppReviewPrompt
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.time.Duration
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

/** A trail 1.5 km north and back along the same path, walked the whole way with the hiker's course. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class TrailWalkOutAndBackTest {
    private lateinit var clock: TestClock
    private lateinit var hikeRepository: DefaultTrailWalkControllerTest.WalkTestHikeRepository
    private lateinit var locationFeed: LocalFakeLocationFeed
    private lateinit var hike: Hike
    private lateinit var profile: RouteProfile

    @Before
    fun setUp() {
        clock = TestClock(Instant.ofEpochMilli(START_TIME_MILLIS))
        val out = (0..TURN_METERS step POINT_SPACING_METERS).toList()
        val route = (out + out.reversed().drop(1)).map { north ->
            RouteCoordinate(latitude = latitudeAt(north), longitude = LONGITUDE)
        }
        profile = RouteProfile.from(route)
        hike = Hike(
            id = HikeId("out-and-back"),
            title = "Out and back",
            distanceMeters = profile.totalDistanceMeters,
            dateEpochMillis = START_TIME_MILLIS,
            autoFollowEnabled = true,
            route = route
        )
        hikeRepository = DefaultTrailWalkControllerTest.WalkTestHikeRepository(listOf(hike))
        locationFeed = LocalFakeLocationFeed()
    }

    @Test
    fun aWalkOutAndBackReachesItsEnd() = runTest {
        val controller = createController()
        controller.attachForegroundHike(hike, profile)

        walk(from = 0, to = TURN_METERS)
        assertThat(controller.sessionState.value.phase).isEqualTo(TrailWalkPhase.FOLLOWING)
        walk(from = TURN_METERS, to = 1_000)
        assertThat(controller.progressState.value.metersLeft).isWithin(NEAR_METERS).of(1_000.0)
        assertThat(controller.progressState.value.followMarkerDistanceMeters).isWithin(NEAR_METERS).of(2_000.0)
        walk(from = 1_000, to = 0)

        assertThat(controller.sessionState.value.isWalkActive).isFalse()
        assertReachedTheEnd(hikeRepository.savedWalks().single())
    }

    @Test
    fun aWalkPausedAtTheTurnGoesOnAlongTheWayBack() = runTest {
        val controller = createController()
        controller.attachForegroundHike(hike, profile)
        walk(from = 0, to = 1_460)
        assertThat(controller.pause()).isTrue()

        // On to the turn for lunch, and off again before Resume.
        walk(from = 1_460, to = TURN_METERS)
        walk(from = TURN_METERS, to = 1_460)
        assertThat(controller.resume()).isTrue()
        walk(from = 1_460, to = 0)

        assertReachedTheEnd(hikeRepository.savedWalks().single())
    }

    @Test
    fun aWalkRestoredOnTheWayHomeGoesOnAlongTheWayBack() = runTest {
        val first = createController()
        first.attachForegroundHike(hike, profile)
        walk(from = 0, to = 1_400)
        first.onAppBackgrounded()
        val saved = hikeRepository.getOpenWalksInProgress().getOrThrow().single()
        assertThat(saved.lastFollowedDistanceMeters).isWithin(PERSISTED_NEAR_METERS).of(1_400.0)

        // Android ended the app near the turn; it is opened again on the way home.
        locationFeed = LocalFakeLocationFeed()
        val relaunched = createController()
        relaunched.restoreAtLaunch()
        walk(from = 1_350, to = 1_330)
        assertThat(relaunched.progressState.value.metersLeft).isWithin(NEAR_METERS).of(1_330.0)
        walk(from = 1_330, to = 0)

        assertReachedTheEnd(hikeRepository.savedWalks().single())
    }

    @Test
    fun aWalkStartedOnArrivalReachesItsEnd() = runTest {
        val controller = createController()
        assertThat(controller.confirmArrival(hike)).isEqualTo(TrailArrivalStart.CONFIRMING)

        walk(from = 0, to = TURN_METERS)
        assertThat(controller.sessionState.value.walkedHikeId).isEqualTo(hike.id)
        walk(from = TURN_METERS, to = 0)

        assertReachedTheEnd(hikeRepository.savedWalks().single())
    }

    private fun assertReachedTheEnd(walk: HikeWalk) {
        assertThat(walk.endReason).isEqualTo(TrailWalkEndReason.REACHED_END)
        assertThat(walk.coveredFraction).isAtLeast(TrailWalkPolicy.REACHED_END_FRACTION)
    }

    /** Walks between two places, in meters north of the trailhead, with a fix every 10 m. */
    private suspend fun walk(from: Int, to: Int) {
        val steps = if (to >= from) from..to step STEP_METERS else from downTo to step STEP_METERS
        for (north in steps) {
            clock.advanceBy(Duration.ofSeconds(STEP_SECONDS))
            locationFeed.emitFix(
                LocationFix(
                    latitude = latitudeAt(north),
                    longitude = LONGITUDE,
                    timestampEpochMillis = clock.now().toEpochMilli(),
                    horizontalAccuracyMeters = 6.0,
                    courseDegrees = if (to >= from) 0.0 else 180.0,
                    speedMps = 1.4
                )
            )
        }
    }

    private fun latitudeAt(north: Int): Double = LATITUDE + north / RouteGeometry.METERS_PER_DEGREE_LATITUDE

    private fun TestScope.createController(): DefaultTrailWalkController {
        val scope = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler))
        val settingsRepository = LocalFakeUserSettingsRepository()
        val recordingController = LocalFakeRecordingController()
        val context = ApplicationProvider.getApplicationContext<Context>()
        return DefaultTrailWalkController(
            clock = clock,
            hikeRepository = hikeRepository,
            userSettingsRepository = settingsRepository,
            weatherRepository = LocalFakeWeatherRepository(),
            locationFeed = locationFeed,
            recordingController = recordingController,
            notificationController = LiveUpdateNotificationController(
                builder = RecordingNotificationBuilder(context),
                poster = LocalFakeNotificationPoster(),
                clock = clock
            ),
            serviceBridge = LocalFakeServiceBridge(),
            hikeReminderController = DefaultHikeReminderController(
                notifier = LocalFakeHikeReminderNotifier(),
                userSettingsRepository = settingsRepository,
                clock = clock,
                applicationScope = scope
            ).apply {
                hasActiveRecording = { recordingController.state.value.isActive }
            },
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

    private class SilentJunctionVoice : JunctionVoice {
        override val speechStatus: StateFlow<JunctionSpeechStatus> = MutableStateFlow(JunctionSpeechStatus.READY)

        override fun speak(prompt: JunctionSpeechPrompt) = Unit

        override fun stopSpeaking() = Unit
    }

    private companion object {
        const val START_TIME_MILLIS = 1_767_225_600_000L
        const val LATITUDE = 47.0
        const val LONGITUDE = 12.0
        const val TURN_METERS = 1_500
        const val POINT_SPACING_METERS = 10
        const val STEP_METERS = 10
        const val STEP_SECONDS = 7L

        /** A match trails the hiker along their own leg by up to the tie-break's 20 m. */
        const val NEAR_METERS = 21.0

        /** What a walk writes while under way is up to one save interval old. */
        const val PERSISTED_NEAR_METERS = 100.0
    }
}
