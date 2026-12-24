package app.openhikes.core.location

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.gpx.GpxParseResult
import app.openhikes.core.common.gpx.GpxParser
import app.openhikes.core.model.AppReviewMoment
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.JunctionSpeechStatus
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.TrailJunction
import app.openhikes.core.model.TrailJunctionRead
import app.openhikes.core.model.TrailWalkEndReason
import app.openhikes.core.model.TrailWalkPolicy
import app.openhikes.core.testing.FakeAppReviewPrompt
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.TestFixtures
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

/**
 * The walk engine tells the rating prompt of every walk it keeps, and only one that reached its
 * trail's end asks: an End, however far along, is the hiker's own End question's to report, and a
 * walk a recording takes over from is no finish. See [app.openhikes.core.common.AppReviewPrompt].
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class TrailWalkReviewPromptTest {
    private lateinit var clock: TestClock
    private lateinit var hikeRepository: DefaultTrailWalkControllerTest.WalkTestHikeRepository
    private lateinit var locationFeed: LocalFakeLocationFeed
    private lateinit var hike: Hike
    private lateinit var profile: RouteProfile
    private val reviewPrompt = FakeAppReviewPrompt()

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
    fun aWalkThatReachesItsTrailsEndAsksOnce() = runTest {
        val controller = createController()
        controller.attachForegroundHike(hike, profile)
        assertThat(controller.startByHand(hike.id)).isTrue()

        walkTheWholeTrail()

        assertThat(controller.sessionState.value.isWalkActive).isFalse()
        val kept = hikeRepository.savedWalks().single()
        assertThat(kept.endReason).isEqualTo(TrailWalkEndReason.REACHED_END)
        assertThat(reviewPrompt.asked).containsExactly(AppReviewMoment.TRAIL_FINISHED)
    }

    @Test
    fun anEndPartwayAndAWalkHandedToARecordingAskNothing() = runTest {
        val controller = createController()
        controller.attachForegroundHike(hike, profile)
        assertThat(controller.startByHand(hike.id)).isTrue()
        for (coord in TestFixtures.TRAIL_POINTS) {
            emitCoordinate(coord, stepMillis = 15_000L)
        }
        assertThat(controller.endWalk()).isInstanceOf(TrailWalkEnd.Kept::class.java)
        assertThat(reviewPrompt.asked).isEmpty()

        // Covered almost to the end, then handed to a recording: *Record Instead* is a start.
        clock.advanceBy(Duration.ofSeconds(10))
        assertThat(controller.startByHand(hike.id)).isTrue()
        walkTheWholeTrail(stoppingShortBy = SHORT_OF_THE_END)
        val walkKey = checkNotNull(controller.sessionState.value.activeWalkKey)
        val handOff = controller.handOffToRecording(walkKey).end as TrailWalkEnd.Kept
        assertThat(handOff.walk.coveredFraction).isAtLeast(TrailWalkPolicy.REACHED_END_FRACTION)
        assertThat(reviewPrompt.asked).isEmpty()
    }

    @Test
    fun aWalkEndedByARedrawnRouteAsksNothing() = runTest {
        val controller = createController()
        controller.attachForegroundHike(hike, profile)
        assertThat(controller.startByHand(hike.id)).isTrue()
        walkTheWholeTrail(stoppingShortBy = SHORT_OF_THE_END)

        controller.onHikeRouteChanged(hike.id, newRoute = hike.route.dropLast(1))

        assertThat(hikeRepository.savedWalks().single().endReason).isEqualTo(TrailWalkEndReason.ROUTE_CHANGED)
        assertThat(reviewPrompt.asked).isEmpty()
    }

    /** Every point of the trail in order, or all but the last [stoppingShortBy] of them. */
    private suspend fun walkTheWholeTrail(stoppingShortBy: Int = 0) {
        for (point in hike.route.dropLast(stoppingShortBy)) {
            emitCoordinate(GeoCoordinate(point.latitude, point.longitude), stepMillis = 15_000L)
        }
    }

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
        return DefaultTrailWalkController(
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
            outings = OutingOwner(LocalFakeServiceBridge()),
            hikeReminderController = reminderController,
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
        override val speechStatus: StateFlow<JunctionSpeechStatus> = MutableStateFlow(JunctionSpeechStatus.READY)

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

        /** Points short of the loop's end: 67 m from it, more than 99% covered, but not reached. */
        const val SHORT_OF_THE_END = 5
    }
}
