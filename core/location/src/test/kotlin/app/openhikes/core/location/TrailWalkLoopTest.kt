package app.openhikes.core.location

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.HikeClock
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.JunctionCue
import app.openhikes.core.model.JunctionManeuver
import app.openhikes.core.model.JunctionSpeechStatus
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.TrailJunction
import app.openhikes.core.model.TrailJunctionRead
import app.openhikes.core.model.TrailWalkEndReason
import app.openhikes.core.testing.FakeAppReviewPrompt
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.time.Duration
import java.time.Instant
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Round trails whose two ends meet at the trailhead, walked the stored way and the other way round. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class TrailWalkLoopTest {
    private val clock = TestClock(Instant.ofEpochMilli(START_TIME_MILLIS))
    private val hikeClock = HikeClock(clock)
    private lateinit var hikeRepository: DefaultTrailWalkControllerTest.WalkTestHikeRepository
    private lateinit var locationFeed: LocalFakeLocationFeed
    private lateinit var hike: Hike
    private lateinit var profile: RouteProfile
    private val voice = CueRecordingVoice()
    private var junctions = emptyList<TrailJunction>()

    @Test
    fun aLoopStartedByHandReachesItsEndEitherWayRound() = runTest {
        assertEveryLoopIsFinished { controller ->
            controller.attachForegroundHike(hike, profile)
            controller.startByHand(hike.id)
        }
    }

    @Test
    fun aLoopThatStartsItselfReachesItsEndEitherWayRound() = runTest {
        assertEveryLoopIsFinished { controller -> controller.attachForegroundHike(hike, profile) }
    }

    @Test
    fun aLoopStartedOnArrivalReachesItsEndEitherWayRound() = runTest {
        assertEveryLoopIsFinished { controller -> controller.confirmArrival(hike) }
    }

    /** Home again past the trailhead, half of the loop was never walked. */
    @Test
    fun aLoopJoinedHalfwayIsNotFinishedAtTheTrailhead() = runTest {
        for (isReversed in listOf(false, true)) {
            followLoop(meters = 1_000.0)
            val controller = createController()
            controller.attachForegroundHike(hike, profile)
            controller.startByHand(hike.id)

            if (isReversed) walkRound(from = 0.5, to = -0.2) else walkRound(from = 0.5, to = 1.2)

            val walk = "reversed $isReversed"
            assertWithMessage(walk).that(controller.sessionState.value.isWalkActive).isTrue()
            assertWithMessage(walk).that(controller.progressState.value.coveredFraction).isWithin(0.05).of(0.7)
            controller.endWalk()
        }
    }

    /** Found on the last stretch, far ahead along the line, the hiker walks on away from the trail's end. */
    @Test
    fun theFirstJunctionTheOtherWayRoundIsWarnedOfForThatWay() = runTest {
        followLoop(meters = 1_500.0)
        junctions = (1_300..1_460 step 40).map {
            TrailJunction(
                it.toDouble(),
                towardsEnd = JunctionManeuver.TURN_LEFT,
                towardsStart = JunctionManeuver.TURN_RIGHT
            )
        }
        val controller = createController()
        controller.attachForegroundHike(hike, profile)
        controller.startByHand(hike.id)
        controller.setJunctionWarningsEnabled(true)
        testScheduler.advanceUntilIdle()

        walkRound(from = 1.0, to = 0.8)

        assertThat(voice.cues).isNotEmpty()
        assertThat(voice.cues.map { it.maneuver }.toSet()).containsExactly(JunctionManeuver.TURN_RIGHT)
        controller.endWalk()
    }

    private suspend fun TestScope.assertEveryLoopIsFinished(begin: suspend (DefaultTrailWalkController) -> Unit) {
        for (meters in listOf(1_000.0, 1_500.0, 2_000.0)) {
            for (isReversed in listOf(false, true)) {
                followLoop(meters)
                val controller = createController()
                begin(controller)

                if (isReversed) walkRound(from = 1.0, to = 0.0) else walkRound(from = 0.0, to = 1.0)

                val loop = "$meters m, reversed $isReversed, covered ${controller.progressState.value.coveredFraction}"
                assertWithMessage(loop).that(hikeRepository.savedWalks().map { it.endReason })
                    .containsExactly(TrailWalkEndReason.REACHED_END)
            }
        }
    }

    private fun followLoop(meters: Double) {
        val points = (meters / POINT_SPACING_METERS).toInt()
        val route = (0..points).map { placeAt(it.toDouble() / points, meters) }
        profile = RouteProfile.from(route)
        hike = Hike(
            id = HikeId("loop"),
            title = "Loop",
            distanceMeters = profile.totalDistanceMeters,
            dateEpochMillis = START_TIME_MILLIS,
            autoFollowEnabled = true,
            route = route
        )
        hikeRepository = DefaultTrailWalkControllerTest.WalkTestHikeRepository(listOf(hike))
        locationFeed = LocalFakeLocationFeed()
    }

    /** The place [round] of the way round a loop of [meters], from the trailhead at its south end. */
    private fun placeAt(round: Double, meters: Double): RouteCoordinate {
        val radius = meters / (2 * PI)
        val angle = 2 * PI * round - PI / 2
        return RouteCoordinate(
            latitude = LATITUDE + radius * (1 + sin(angle)) / RouteGeometry.METERS_PER_DEGREE_LATITUDE,
            longitude = LONGITUDE +
                radius * cos(angle) / (RouteGeometry.METERS_PER_DEGREE_LATITUDE * cos(LATITUDE * PI / 180.0))
        )
    }

    /** Walks between two places, in rounds from the trailhead, with a fix about every 5 m. */
    private suspend fun walkRound(from: Double, to: Double) {
        val meters = profile.totalDistanceMeters
        val steps = (abs(to - from) * meters / STEP_METERS).toInt()
        for (step in 0..steps) {
            val round = from + (to - from) * step / steps
            val place = placeAt(round, meters)
            val course = if (to >= from) 90.0 - 360.0 * round else 270.0 - 360.0 * round
            clock.advanceBy(Duration.ofSeconds(STEP_SECONDS))
            locationFeed.emitFix(
                LocationFix(
                    latitude = place.latitude,
                    longitude = place.longitude,
                    timestampEpochMillis = hikeClock.epochMillisAt(clock.monotonicMillis()),
                    horizontalAccuracyMeters = 6.0,
                    courseDegrees = (course + 720.0) % 360.0,
                    speedMps = 1.3,
                    elapsedRealtimeMillis = clock.monotonicMillis()
                )
            )
        }
    }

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
                ): TrailJunctionRead = TrailJunctionRead(junctions)
            },
            junctionVoice = voice,
            appReviewPrompt = FakeAppReviewPrompt(),
            applicationScope = scope
        )
    }

    private class CueRecordingVoice : JunctionVoice {
        val cues = ArrayList<JunctionCue>()
        override val speechStatus: StateFlow<JunctionSpeechStatus> = MutableStateFlow(JunctionSpeechStatus.READY)

        override fun speak(prompt: JunctionSpeechPrompt) {
            if (prompt is JunctionSpeechPrompt.Cue) cues += prompt.cue
        }

        override fun stopSpeaking() = Unit
    }

    private companion object {
        const val START_TIME_MILLIS = 1_767_225_600_000L
        const val LATITUDE = 47.0
        const val LONGITUDE = 12.0
        const val POINT_SPACING_METERS = 15.0
        const val STEP_METERS = 5.0
        const val STEP_SECONDS = 4L
    }
}
