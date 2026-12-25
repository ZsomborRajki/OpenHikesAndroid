package app.openhikes.core.location

import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.gpx.GpxParseResult
import app.openhikes.core.common.gpx.GpxParser
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.model.ArrivalConfirmation
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.JunctionSpeechStatus
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.TrailJunction
import app.openhikes.core.model.TrailJunctionRead
import app.openhikes.core.model.WeatherAlertSession
import app.openhikes.core.testing.FakeAppReviewPrompt
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.TestFixtures
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * *Background Trail Tracking* with [HikeWeatherSync] beside it: what trail following does while
 * OpenHikes is closed sends no position to the weather, which would hand it to a forecast service.
 * The arrival is confirmed as [BackgroundTrailTracker] confirms one.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class HikeWeatherSyncArrivalTest {
    private val clock = TestClock(Instant.ofEpochMilli(START_TIME_MILLIS))
    private val hike = thumseeLoop()
    private val profile = RouteProfile.from(hike.route)
    private val library = SlowLibrary(DefaultTrailWalkControllerTest.WalkTestHikeRepository(listOf(hike)))
    private val recordingController = LocalFakeRecordingController()
    private val locationFeed = LocalFakeLocationFeed()
    private val weather = LocalFakeWeatherRepository()

    @Test
    fun aWalkStartedOnArrivalAsksForNoWeatherUntilTheAppIsOpened() = runTest {
        val controller = launchProcess()
        controller.onAppForegrounded()
        controller.onAppBackgrounded()
        assertThat(controller.confirmArrival(hike)).isEqualTo(TrailArrivalStart.CONFIRMING)

        setOffAlongTheTrail()
        assertThat(controller.sessionState.value.isFollowing).isTrue()
        assertThat(weather.isUntouched).isTrue()

        controller.onAppForegrounded()
        walkTo(700.0)
        assertThat(weather.sessions).containsExactly(WeatherAlertSession.Walking(hike.id))
        assertThat(weather.moves).hasSize(1)

        // Opened once, the walk is the hiker's: swiping the app away again changes nothing.
        controller.onAppBackgrounded()
        walkTo(800.0)
        assertThat(weather.moves).hasSize(2)
        assertThat(controller.endWalk(null)).isInstanceOf(TrailWalkEnd.Kept::class.java)
        assertThat(weather.sessions)
            .containsExactly(WeatherAlertSession.Walking(hike.id), WeatherAlertSession.Browsing)
            .inOrder()
    }

    /** That it stays on the phone is lost with the process; that the new one has had no screen is not. */
    @Test
    fun aWalkBroughtBackWithNoScreenAsksForNoWeatherUntilTheAppIsOpened() = runTest {
        val killed = launchProcess()
        killed.confirmArrival(hike)
        setOffAlongTheTrail()
        assertThat(killed.sessionState.value.isFollowing).isTrue()

        val relaunched = launchProcess()
        relaunched.restoreAtLaunch()
        assertThat(relaunched.sessionState.value.isWalkActive).isTrue()
        walkTo(700.0)
        assertThat(weather.isUntouched).isTrue()

        relaunched.onAppForegrounded()
        assertThat(weather.sessions).containsExactly(WeatherAlertSession.Walking(hike.id))
    }

    @Test
    fun anArrivalThatGaveUpWithTheAppClosedLeavesNoPositionWithTheWeather() = runTest {
        val controller = launchProcess()
        controller.confirmArrival(hike)
        testScheduler.advanceTimeBy(ArrivalConfirmation.GIVE_UP_AFTER_MILLIS + 1L)
        assertThat(controller.sessionState.value.isConfirmingArrival).isFalse()

        // A fix still on its way as the GPS stopped.
        walkTo(300.0)

        assertThat(weather.isUntouched).isTrue()
    }

    @Test
    fun aWalkStartedOnArrivalWithTheAppOnScreenHasItsWeatherFollowed() = runTest {
        val controller = launchProcess()
        controller.onAppForegrounded()
        controller.confirmArrival(hike)

        setOffAlongTheTrail()

        assertThat(controller.sessionState.value.isFollowing).isTrue()
        assertThat(weather.moves).hasSize(4)
        assertThat(weather.sessions).containsExactly(WeatherAlertSession.Walking(hike.id))
    }

    /** A fix the check asked for with the app closed can arrive once the app is open: opening takes a moment. */
    @Test
    fun aFixTheArrivalWasConfirmedWithStaysOnThePhoneAlsoWhenItComesAsTheAppOpens() = runTest {
        val controller = launchProcess()
        controller.confirmArrival(hike)
        controller.onAppForegrounded()

        locationFeed.fixesAreKeptOnPhone = true
        walkTo(300.0)
        assertThat(controller.sessionState.value.isConfirmingArrival).isTrue()
        assertThat(weather.isUntouched).isTrue()

        locationFeed.fixesAreKeptOnPhone = false
        walkTo(320.0)
        assertThat(weather.moves).hasSize(1)
    }

    /** What a hike the hiker started finds out is never the check's, wherever the app is. */
    @Test
    fun aWalkTheHikerStartedKeepsItsWeatherWithTheAppClosed() = runTest {
        val controller = launchProcess()
        controller.onAppForegrounded()
        controller.startByHand(hike.id)
        controller.onAppBackgrounded()

        locationFeed.fixesAreKeptOnPhone = true
        walkTo(300.0)

        assertThat(controller.sessionState.value.isFollowing).isTrue()
        assertThat(weather.moves).hasSize(1)
    }

    /** The screen goes while a slow read holds the trail engine, which cannot say so until it is done. */
    @Test
    fun noPositionLeavesOnceTheScreenIsGoneEvenWhileTheEngineIsBusy() = runTest {
        val controller = launchProcess()
        controller.onAppForegrounded()
        controller.confirmArrival(hike)
        for (meters in listOf(300.0, 400.0)) walkTo(meters)
        val asked = checkNotNull(weather.check)
        assertThat(asked.mayAsk).isTrue()
        val sent = weather.moves.size
        val slowRead = CompletableDeferred<Unit>().also { library.slowRead = it }
        val busy = backgroundScope.launch { controller.startByHand(HikeId("another")) }
        testScheduler.runCurrent()

        controller.onAppBackgrounded()
        assertThat(controller.sessionState.value.usesPhoneDataOnly).isFalse()
        walkTo(500.0)
        walkTo(600.0)
        assertThat(asked.mayAsk).isFalse()
        assertThat(weather.moves).hasSize(sent)

        // The walk they set off on begins with the app closed, so nothing is asked for it either.
        slowRead.complete(Unit)
        busy.join()
        for (meters in listOf(700.0, 800.0, 900.0, 1_000.0)) walkTo(meters)
        assertThat(controller.sessionState.value.isFollowing).isTrue()
        assertThat(asked.mayAsk).isFalse()
        assertThat(asked.session).isEqualTo(WeatherAlertSession.Browsing)
        assertThat(weather.moves).hasSize(sent)
        assertThat(weather.sessions).isEmpty()

        controller.onAppForegrounded()
        assertThat(asked.mayAsk).isTrue()
        assertThat(asked.session).isEqualTo(WeatherAlertSession.Walking(hike.id))
    }

    /** A trail engine with no screen yet, and the weather following it. */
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

    /** Reading a hike waits for [slowRead], as a busy database would make it. */
    private class SlowLibrary(private val library: HikeRepository) : HikeRepository by library {
        var slowRead: CompletableDeferred<Unit>? = null

        override fun observeHike(hikeId: HikeId): Flow<Hike?> = flow {
            slowRead?.await()
            emitAll(library.observeHike(hikeId))
        }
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
        const val START_TIME_MILLIS = 1_781_510_400_000L

        fun thumseeLoop(): Hike {
            val parsed = GpxParser.parseAll(TestFixtures.thumseeLoopFastGpxBytes()) as GpxParseResult.Success
            val track = parsed.value.first()
            return Hike(
                id = HikeId("thumsee-1"),
                title = TestFixtures.THUMSEE_LOOP_FAST_TITLE,
                distanceMeters = track.distanceMeters,
                dateEpochMillis = START_TIME_MILLIS,
                autoFollowEnabled = true,
                route = track.route
            )
        }
    }
}
