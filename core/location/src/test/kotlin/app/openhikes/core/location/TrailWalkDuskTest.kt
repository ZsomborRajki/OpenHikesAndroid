package app.openhikes.core.location

import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.gpx.GpxParseResult
import app.openhikes.core.common.gpx.GpxParser
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeReminderKind
import app.openhikes.core.model.HikeReminderPayload
import app.openhikes.core.model.JunctionSpeechStatus
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.TrailJunction
import app.openhikes.core.model.TrailJunctionRead
import app.openhikes.core.model.WalkDaylight
import app.openhikes.core.model.WeatherDaylight
import app.openhikes.core.testing.FakeAppReviewPrompt
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.TestFixtures
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The warning of finishing after dark on a walk that has no forecast, and on one whose forecast comes
 * late. [HikeWeatherSync] runs beside it, so that anything asked of the weather would be seen.
 *
 * The walk is an evening one on the Thumsee loop, which takes longer than the light lasts.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class TrailWalkDuskTest {
    private val clock = TestClock(EVENING)
    private val hike = thumseeLoop()
    private val profile = RouteProfile.from(hike.route)
    private val library = DefaultTrailWalkControllerTest.WalkTestHikeRepository(listOf(hike))
    private val recordingController = LocalFakeRecordingController()
    private val locationFeed = LocalFakeLocationFeed()
    private val weather = LocalFakeWeatherRepository()
    private val notifier = LocalFakeHikeReminderNotifier()

    @Test
    fun aWalkStartedWithTheAppClosedIsWarnedAndAsksForNothing() = runTest {
        val controller = launchProcess()
        controller.confirmArrival(hike)

        setOffAlongTheTrail()
        walkTo(700.0)

        assertThat(controller.sessionState.value.isFollowing).isTrue()
        val posted = notifier.posted.single()
        assertThat(posted.reminder.kind).isEqualTo(HikeReminderKind.AFTER_DARK)
        assertThat(posted.warnedDusk()).isWithin(TWO_MINUTES_MILLIS).of(CIVIL_DUSK.toEpochMilli())
        // With no forecast nobody has named the trail's time zone: the phone's own is used.
        assertThat(posted.timeZoneId).isNull()
        assertThat(weather.isUntouched).isTrue()
        assertThat(checkNotNull(weather.check).mayAsk).isFalse()
    }

    @Test
    fun aForecastThatComesDuringTheWalkWarnsNoSecondTime() = runTest {
        val controller = launchProcess()
        controller.confirmArrival(hike)
        setOffAlongTheTrail()
        walkTo(700.0)
        assertThat(notifier.postedKinds).containsExactly(HikeReminderKind.AFTER_DARK)
        val withdrawn = notifier.withdrawn

        controller.onAppForegrounded()
        for (shiftMinutes in listOf(4L, -4L)) {
            forecastSaysDuskAt(CIVIL_DUSK.plus(Duration.ofMinutes(shiftMinutes)))
            for (meters in listOf(800.0, 900.0)) walkTo(meters)
        }

        assertThat(notifier.postedKinds).containsExactly(HikeReminderKind.AFTER_DARK)
        assertThat(notifier.withdrawn).isEqualTo(withdrawn)
    }

    @Test
    fun theForecastsDuskIsTheOneNamedWhenThereIsOne() = runTest {
        val said = CIVIL_DUSK.plus(Duration.ofMinutes(4))
        forecastSaysDuskAt(said)
        val controller = launchProcess()
        controller.confirmArrival(hike)

        setOffAlongTheTrail()
        walkTo(700.0)

        val posted = notifier.posted.single()
        assertThat(posted.warnedDusk()).isEqualTo(said.toEpochMilli())
        assertThat(posted.timeZoneId).isEqualTo(TRAIL_ZONE)
    }

    /** The trail was looked at yesterday, and its forecast is still held: that light is gone, its clock is not. */
    @Test
    fun aForecastOfTheDayBeforeLeavesTodaysDuskToThePhone() = runTest {
        forecastSaysDuskAt(CIVIL_DUSK.minus(Duration.ofDays(1)))
        val controller = launchProcess()
        controller.confirmArrival(hike)

        setOffAlongTheTrail()
        walkTo(700.0)

        val posted = notifier.posted.single()
        assertThat(posted.warnedDusk()).isWithin(TWO_MINUTES_MILLIS).of(CIVIL_DUSK.toEpochMilli())
        assertThat(posted.timeZoneId).isEqualTo(TRAIL_ZONE)
    }

    /** A warning notifications held back is not on screen yet, so it is told as the forecast has it by then. */
    @Test
    fun aWarningHeldBackIsToldOnceWithTheForecastThatCameMeanwhile() = runTest {
        notifier.isAuthorized = false
        val controller = launchProcess()
        controller.confirmArrival(hike)
        setOffAlongTheTrail()
        walkTo(700.0)
        assertThat(notifier.posted).isEmpty()

        val said = CIVIL_DUSK.plus(Duration.ofMinutes(4))
        forecastSaysDuskAt(said)
        walkTo(800.0)
        notifier.isAuthorized = true
        for (meters in listOf(900.0, 1_000.0)) walkTo(meters)

        val posted = notifier.posted.single()
        assertThat(posted.warnedDusk()).isEqualTo(said.toEpochMilli())
        assertThat(posted.timeZoneId).isEqualTo(TRAIL_ZONE)
    }

    /** Dusk has been, and the next one is tomorrow's: neither is news to a hiker out in the dark. */
    @Test
    fun aWalkBegunAfterDuskIsToldOfNoDusk() = runTest {
        clock.set(CIVIL_DUSK.plus(Duration.ofMinutes(10)))
        val controller = launchProcess()
        controller.confirmArrival(hike)

        setOffAlongTheTrail()
        for (meters in listOf(700.0, 800.0)) walkTo(meters)

        assertThat(controller.sessionState.value.isFollowing).isTrue()
        assertThat(notifier.posted).isEmpty()
    }

    @Test
    fun aWalkRestoredAfterTheDuskWarningIsNotWarnedAgain() = runTest {
        launchProcess().confirmArrival(hike)
        setOffAlongTheTrail()
        walkTo(700.0)
        assertThat(notifier.postedKinds).containsExactly(HikeReminderKind.AFTER_DARK)
        assertThat(library.getOpenWalksInProgress().getOrThrow().single().warnings.afterDark).isTrue()

        backgroundScope.coroutineContext.cancelChildren()
        val restored = launchProcess()
        restored.restoreAtLaunch()
        for (meters in listOf(800.0, 900.0, 1_000.0)) walkTo(meters)
        assertThat(restored.sessionState.value.isFollowing).isTrue()
        assertThat(notifier.postedKinds).containsExactly(HikeReminderKind.AFTER_DARK)
    }

    @Test
    fun aRefusedDuskWarningIsStillOwedAfterRestart() = runTest {
        notifier.refuseNextPosts = 100
        launchProcess().confirmArrival(hike)
        setOffAlongTheTrail()
        walkTo(700.0)
        assertThat(notifier.posted).isEmpty()
        assertThat(library.getOpenWalksInProgress().getOrThrow().single().warnings.afterDark).isFalse()

        backgroundScope.coroutineContext.cancelChildren()
        notifier.refuseNextPosts = 0
        launchProcess().restoreAtLaunch()
        for (meters in listOf(800.0, 900.0, 1_000.0)) walkTo(meters)
        assertThat(notifier.postedKinds).containsExactly(HikeReminderKind.AFTER_DARK)
    }

    private fun forecastSaysDuskAt(dusk: Instant) {
        weather.walkDaylightProvider = { _, _ ->
            WalkDaylight(WeatherDaylight(civilDuskEpochMillis = dusk.toEpochMilli()), TRAIL_ZONE)
        }
    }

    private fun LocalFakeHikeReminderNotifier.PostedRecord.warnedDusk(): Long =
        (reminder.payload as HikeReminderPayload.AfterDark).civilDuskEpochMillis

    /** A trail engine with no screen yet, as Android starts one for an arrival, and the weather following it. */
    private fun TestScope.launchProcess(): DefaultTrailWalkController {
        val hikeClock = HikeClock(clock)
        val scope = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler))
        val settings = LocalFakeUserSettingsRepository()
        val controller = DefaultTrailWalkController(
            clock = hikeClock,
            hikeRepository = library,
            userSettingsRepository = settings,
            weatherRepository = weather,
            locationFeed = locationFeed,
            recordingController = recordingController,
            notificationController = LiveUpdateNotificationController(
                builder = RecordingNotificationBuilder(ApplicationProvider.getApplicationContext()),
                poster = LocalFakeNotificationPoster(),
                clock = clock
            ),
            outings = OutingOwner(LocalFakeServiceBridge()),
            hikeReminderController = DefaultHikeReminderController(
                notifier = notifier,
                userSettingsRepository = settings,
                clock = hikeClock,
                applicationScope = scope
            ),
            junctionProvider = NoJunctions,
            junctionVoice = SilentJunctionVoice(),
            appReviewPrompt = FakeAppReviewPrompt(),
            applicationScope = scope
        )
        HikeWeatherSync(
            recordingController = recordingController,
            trailWalkController = controller,
            locationFeed = locationFeed,
            weatherRepository = weather,
            launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
            applicationScope = scope
        ).start()
        return controller
    }

    /** Far enough along the line, on foot, for an arrival to become a walk. */
    private suspend fun TestScope.setOffAlongTheTrail() {
        for (meters in listOf(300.0, 400.0, 500.0, 600.0)) walkTo(meters)
    }

    /** One GPS fix [alongMeters] along the trail, half a minute after the one before. */
    private suspend fun TestScope.walkTo(alongMeters: Double) {
        clock.advanceBy(Duration.ofSeconds(30))
        val point = requireNotNull(profile.coordinateAt(alongMeters))
        locationFeed.emitFix(
            LocationFix(
                latitude = point.latitude,
                longitude = point.longitude,
                timestampEpochMillis = clock.nowEpochMillis() - 1_000L,
                horizontalAccuracyMeters = 6.0,
                speedMps = 1.3
            )
        )
        testScheduler.runCurrent()
    }

    private object NoJunctions : TrailJunctionProvider {
        override suspend fun junctionsAlong(profile: RouteProfile, earlier: List<TrailJunction>) =
            TrailJunctionRead(emptyList())
    }

    private class SilentJunctionVoice : JunctionVoice {
        override val speechStatus: StateFlow<JunctionSpeechStatus> = MutableStateFlow(JunctionSpeechStatus.READY)

        override fun speak(prompt: JunctionSpeechPrompt) = Unit

        override fun stopSpeaking() = Unit
    }

    private companion object {
        const val TRAIL_ZONE = "Europe/Berlin"
        const val TWO_MINUTES_MILLIS = 120_000L

        /**
         * The end of civil twilight at 47.72° N, 12.83° E on June 15, 2026, 21:50 in Bavaria, as the
         * U.S. Naval Observatory gives it (aa.usno.navy.mil/api/rstt/oneday).
         */
        val CIVIL_DUSK: Instant = Instant.parse("2026-06-15T19:50:00Z")
        val EVENING: Instant = Instant.parse("2026-06-15T18:20:00Z")

        fun thumseeLoop(): Hike {
            val parsed = GpxParser.parseAll(TestFixtures.thumseeLoopFastGpxBytes()) as GpxParseResult.Success
            val track = parsed.value.first()
            return Hike(
                id = HikeId("thumsee-1"),
                title = TestFixtures.THUMSEE_LOOP_FAST_TITLE,
                distanceMeters = track.distanceMeters,
                dateEpochMillis = EVENING.toEpochMilli(),
                autoFollowEnabled = true,
                route = track.route
            )
        }
    }
}
