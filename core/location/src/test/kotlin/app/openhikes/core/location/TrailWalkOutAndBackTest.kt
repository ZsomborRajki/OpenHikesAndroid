package app.openhikes.core.location

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.HikeClock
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
    private lateinit var hikeClock: HikeClock
    private lateinit var hikeRepository: DefaultTrailWalkControllerTest.WalkTestHikeRepository
    private lateinit var locationFeed: LocalFakeLocationFeed
    private lateinit var hike: Hike
    private lateinit var profile: RouteProfile
    private val reviewPrompt = FakeAppReviewPrompt()

    @Before
    fun setUp() {
        clock = TestClock(Instant.ofEpochMilli(START_TIME_MILLIS))
        hikeClock = HikeClock(clock)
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
    fun aClockChangedOnTheWayOutAndPutBackOnTheWayHomeStillReachesTheEnd() = runTest {
        val controller = createController()
        controller.attachForegroundHike(hike, profile)

        walk(from = 0, to = 700)
        clock.set(clock.now().minus(Duration.ofHours(1)))
        walk(from = 710, to = TURN_METERS)
        walk(from = TURN_METERS, to = 1_000)
        clock.set(clock.now().plus(Duration.ofHours(1)))
        walk(from = 990, to = 0)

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
        walk(from = 0, to = TURN_METERS)
        walk(from = TURN_METERS, to = 1_350)
        first.onAppBackgrounded()
        val saved = hikeRepository.getOpenWalksInProgress().getOrThrow().single()
        assertThat(saved.lastFollowedDistanceMeters).isWithin(PERSISTED_NEAR_METERS).of(1_650.0)

        // Android ended the app past the turn; it is opened again further on.
        locationFeed = LocalFakeLocationFeed()
        val relaunched = createController()
        relaunched.restoreAtLaunch()
        walk(from = 1_250, to = 0)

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

    /** Turned round 180 m short of the tip: home again, 12% of the trail was never walked. */
    @Test
    fun aWalkTurnedRoundShortOfTheTipIsNotAFinishedTrail() = runTest {
        val controller = createController()
        controller.attachForegroundHike(hike, profile)

        walk(from = 0, to = 1_320)
        walk(from = 1_320, to = 0)

        assertThat(controller.sessionState.value.isWalkActive).isTrue()
        assertThat(controller.progressState.value.metersLeft).isWithin(NEAR_METERS).of(0.0)
        controller.endWalk()
        assertEndedShortOfTheTip()
    }

    @Test
    fun aWalkRestoredAfterTurningRoundShortOfTheTipIsNotAFinishedTrail() = runTest {
        val first = createController()
        first.attachForegroundHike(hike, profile)
        walk(from = 0, to = 1_320)
        first.onAppBackgrounded()

        locationFeed = LocalFakeLocationFeed()
        val relaunched = createController()
        relaunched.restoreAtLaunch()
        walk(from = 1_290, to = 1_270)
        assertThat(relaunched.progressState.value.metersLeft).isWithin(NEAR_METERS).of(1_270.0)
        walk(from = 1_260, to = 0)

        assertThat(relaunched.sessionState.value.isWalkActive).isTrue()
        relaunched.endWalk()
        assertEndedShortOfTheTip()
    }

    /** The course settles on the way back after 30 m, which is no 400 m walked. */
    @Test
    fun anArrivalNearTheTipStartsNoWalkBeforeAHundredMetersAreWalked() = runTest {
        val controller = createController()
        assertThat(controller.confirmArrival(hike)).isEqualTo(TrailArrivalStart.CONFIRMING)

        assertStartsOnlyAfterAHundredMeters(controller)
    }

    @Test
    fun anOpenHikeNearTheTipStartsNoWalkBeforeAHundredMetersAreWalked() = runTest {
        val controller = createController()
        controller.attachForegroundHike(hike, profile)

        assertStartsOnlyAfterAHundredMeters(controller)
    }

    private suspend fun assertStartsOnlyAfterAHundredMeters(controller: DefaultTrailWalkController) {
        walk(from = 1_320, to = 1_320)
        walk(from = 1_310, to = 1_230)
        assertThat(controller.sessionState.value.isWalkActive).isFalse()

        walk(from = 1_220, to = 1_100)
        assertThat(controller.sessionState.value.isWalkActive).isTrue()
        assertThat(controller.progressState.value.lastMatchedDistanceMeters).isWithin(NEAR_METERS).of(1_900.0)
    }

    private fun assertEndedShortOfTheTip() {
        val walk = hikeRepository.savedWalks().single()
        assertThat(walk.endReason).isEqualTo(TrailWalkEndReason.ENDED)
        assertThat(walk.coveredFraction).isWithin(0.03).of(0.88)
        assertThat(reviewPrompt.asked).isEmpty()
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
                    timestampEpochMillis = hikeClock.epochMillisAt(clock.monotonicMillis()),
                    horizontalAccuracyMeters = 6.0,
                    courseDegrees = if (to >= from) 0.0 else 180.0,
                    speedMps = 1.4,
                    elapsedRealtimeMillis = clock.monotonicMillis()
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
            appReviewPrompt = reviewPrompt,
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
