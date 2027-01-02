package app.openhikes.core.location

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.HikeClock
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.JunctionSpeechStatus
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.TrailJunction
import app.openhikes.core.model.TrailJunctionRead
import app.openhikes.core.testing.FakeAppReviewPrompt
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import java.time.Instant
import kotlin.math.PI
import kotlin.math.cos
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

/** Switchbacks 15 m apart, walked from the top down against the way they are stored. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class TrailWalkSwitchbackTest {
    private lateinit var clock: TestClock
    private lateinit var hikeClock: HikeClock
    private lateinit var hikeRepository: DefaultTrailWalkControllerTest.WalkTestHikeRepository
    private lateinit var locationFeed: LocalFakeLocationFeed
    private lateinit var hike: Hike
    private lateinit var profile: RouteProfile

    @Before
    fun setUp() {
        clock = TestClock(Instant.ofEpochMilli(START_TIME_MILLIS))
        hikeClock = HikeClock(clock)
        // One leg after another, each walked back the other way 15 m further north.
        val corners = (0 until LEGS).flatMap { leg ->
            val ends = listOf(0, LEG_METERS).map { east -> leg * APART_METERS to east }
            if (leg % 2 == 0) ends else ends.reversed()
        }
        val route = corners.map { (north, east) -> placeAt(north, east) }
        profile = RouteProfile.from(route)
        hike = Hike(
            id = HikeId("switchbacks"),
            title = "Switchbacks",
            distanceMeters = profile.totalDistanceMeters,
            dateEpochMillis = START_TIME_MILLIS,
            autoFollowEnabled = true,
            route = route
        )
        hikeRepository = DefaultTrailWalkControllerTest.WalkTestHikeRepository(listOf(hike))
        locationFeed = LocalFakeLocationFeed()
    }

    /**
     * The last match saved is from the leg before, whose own direction is the hiker's. Only the way the
     * walk has gone so far says that they are on the next one.
     */
    @Test
    fun aWalkRestoredOnItsWayDownGoesOnDown() = runTest {
        val first = createController()
        first.attachForegroundHike(hike, profile)
        for (leg in LEGS - 1 downTo 3) walkDown(leg, steps = 0..LEG_METERS step STEP_METERS)
        walkDown(leg = 2, steps = 0..90 step STEP_METERS)
        first.onAppBackgrounded()

        locationFeed = LocalFakeLocationFeed()
        val relaunched = createController()
        relaunched.restoreAtLaunch()

        walkDown(leg = 2, steps = 100..150 step STEP_METERS)

        val left = 2.0 * (LEG_METERS + APART_METERS) + LEG_METERS - 150
        assertThat(relaunched.progressState.value.metersLeft).isWithin(NEAR_METERS).of(left)
    }

    /** The places [steps] meters from the top of [leg], the trail's own direction reversed. */
    private suspend fun walkDown(leg: Int, steps: IntProgression) {
        for (walked in steps) {
            val isStoredEastward = leg % 2 == 0
            val place = placeAt(leg * APART_METERS, if (isStoredEastward) LEG_METERS - walked else walked)
            clock.advanceBy(Duration.ofSeconds(STEP_SECONDS))
            locationFeed.emitFix(
                LocationFix(
                    latitude = place.latitude,
                    longitude = place.longitude,
                    timestampEpochMillis = hikeClock.epochMillisAt(clock.monotonicMillis()),
                    horizontalAccuracyMeters = 6.0,
                    courseDegrees = if (isStoredEastward) 270.0 else 90.0,
                    speedMps = 1.4,
                    elapsedRealtimeMillis = clock.monotonicMillis()
                )
            )
        }
    }

    private fun placeAt(north: Int, east: Int) = RouteCoordinate(
        latitude = LATITUDE + north / RouteGeometry.METERS_PER_DEGREE_LATITUDE,
        longitude = LONGITUDE + east / (RouteGeometry.METERS_PER_DEGREE_LATITUDE * cos(LATITUDE * PI / 180.0))
    )

    private fun TestScope.createController(): DefaultTrailWalkController {
        val scope = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler))
        val settingsRepository = LocalFakeUserSettingsRepository()
        val recordingController = LocalFakeRecordingController()
        val context = ApplicationProvider.getApplicationContext<Context>()
        return DefaultTrailWalkController(
            clock = hikeClock,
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
            outings = OutingOwner(LocalFakeServiceBridge()),
            hikeReminderController = DefaultHikeReminderController(
                notifier = LocalFakeHikeReminderNotifier(),
                userSettingsRepository = settingsRepository,
                clock = hikeClock,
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
        const val LEGS = 6
        const val LEG_METERS = 200
        const val APART_METERS = 15
        const val STEP_METERS = 10
        const val STEP_SECONDS = 7L

        /** A match trails the hiker along their own leg by up to the tie-break's 20 m. */
        const val NEAR_METERS = 21.0
    }
}
