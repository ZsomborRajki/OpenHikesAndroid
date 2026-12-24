package app.openhikes.core.location

import android.content.Context
import android.speech.tts.TextToSpeech
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.gpx.GpxParseResult
import app.openhikes.core.common.gpx.GpxParser
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.JunctionManeuver
import app.openhikes.core.model.JunctionSpeechStatus
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.TrailJunction
import app.openhikes.core.model.TrailJunctionRead
import app.openhikes.core.testing.FakeAppReviewPrompt
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.TestFixtures
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import java.time.Instant
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class JunctionSpeechRecoveryIntegrationTest {
    private lateinit var clock: TestClock
    private lateinit var hikeRepository: DefaultTrailWalkControllerTest.WalkTestHikeRepository
    private lateinit var settingsRepository: LocalFakeUserSettingsRepository
    private lateinit var weatherRepository: LocalFakeWeatherRepository
    private lateinit var reminderNotifier: LocalFakeHikeReminderNotifier
    private lateinit var locationFeed: LocalFakeLocationFeed
    private lateinit var serviceBridge: LocalFakeServiceBridge
    private lateinit var recordingController: LocalFakeRecordingController
    private lateinit var factory: FakeJunctionSpeechBackendFactory
    private var preferredLocales: List<Locale> = listOf(Locale.US)
    private lateinit var hike: Hike
    private lateinit var profile: RouteProfile
    private var stubJunctions: List<TrailJunction> = emptyList()

    @Before
    fun setUp() {
        clock = TestClock(Instant.ofEpochMilli(START_TIME_MILLIS))
        val parsed = GpxParser.parseAll(TestFixtures.thumseeLoopFastGpxBytes()) as GpxParseResult.Success
        val track = parsed.value.first()
        hike = Hike(
            id = HikeId("thumsee-speech"),
            title = TestFixtures.THUMSEE_LOOP_FAST_TITLE,
            distanceMeters = track.distanceMeters,
            dateEpochMillis = START_TIME_MILLIS,
            autoFollowEnabled = true,
            route = track.route
        )
        profile = RouteProfile.from(hike.route)
        hikeRepository = DefaultTrailWalkControllerTest.WalkTestHikeRepository(listOf(hike))
        settingsRepository = LocalFakeUserSettingsRepository()
        weatherRepository = LocalFakeWeatherRepository()
        reminderNotifier = LocalFakeHikeReminderNotifier()
        locationFeed = LocalFakeLocationFeed()
        serviceBridge = LocalFakeServiceBridge()
        recordingController = LocalFakeRecordingController()
        preferredLocales = listOf(Locale.US)
        factory = FakeJunctionSpeechBackendFactory()
        stubJunctions = listOf(
            TrailJunction(
                distanceMeters = 120.0,
                towardsEnd = JunctionManeuver.KEEP_LEFT,
                towardsStart = JunctionManeuver.TURN_RIGHT
            )
        )
    }

    @Test
    fun recoversFromInitFailureLanguageRejectionAndLateStartWithOneTimelyCue() = runTest {
        val enVoice = JunctionSpeechVoice("en-us", Locale.US, isNetworkConnectionRequired = false, isInstalled = true)
        val deVoice = JunctionSpeechVoice(
            name = "de-de",
            locale = Locale.GERMANY,
            isNetworkConnectionRequired = false,
            isInstalled = true
        )
        factory.voicesProvider = { setOf(enVoice, deVoice) }
        preferredLocales = listOf(Locale.FRANCE)

        val (controller, voice) = createController()
        controller.attachForegroundHike(hike, profile)
        assertThat(controller.startByHand(hike.id)).isTrue()

        // First initialization fails -> FAILED and engine shut down.
        assertThat(controller.setJunctionWarningsEnabled(true)).isTrue()
        testScheduler.advanceUntilIdle()
        assertThat(controller.sessionState.value.junctionSpeechStatus).isEqualTo(JunctionSpeechStatus.INITIALIZING)
        val backend0 = factory.createdBackends[0]
        backend0.completeInit(TextToSpeech.ERROR)
        testScheduler.advanceUntilIdle()
        assertThat(backend0.shutdownCount).isEqualTo(1)
        assertThat(controller.sessionState.value.junctionSpeechStatus).isEqualTo(JunctionSpeechStatus.FAILED)

        // Explicit retry rejects unsupported French -> UNSUPPORTED_LANGUAGE with zero spoken output.
        controller.retryJunctionSpeech()
        testScheduler.advanceUntilIdle()
        val backend1 = factory.createdBackends[1]
        backend1.completeInit(TextToSpeech.SUCCESS)
        testScheduler.advanceUntilIdle()
        assertThat(controller.sessionState.value.junctionSpeechStatus)
            .isEqualTo(JunctionSpeechStatus.UNSUPPORTED_LANGUAGE)
        assertThat(factory.allSpokenCalls).isEmpty()

        // Switching per-app language to German restores readiness and selects the German voice.
        preferredLocales = listOf(Locale.GERMANY)
        controller.onAppForegrounded()
        testScheduler.advanceUntilIdle()
        assertThat(controller.sessionState.value.junctionSpeechStatus).isEqualTo(JunctionSpeechStatus.READY)
        assertThat(voice.speechStatus.value).isEqualTo(JunctionSpeechStatus.READY)

        // Speak failure on active German engine releases it, then explicit retry initializes late.
        backend1.queuedSpeakResults.addLast(TextToSpeech.ERROR)
        voice.speak(JunctionSpeechPrompt.WarningsEnabled)
        testScheduler.advanceUntilIdle()
        assertThat(controller.sessionState.value.junctionSpeechStatus).isEqualTo(JunctionSpeechStatus.FAILED)

        controller.retryJunctionSpeech()
        testScheduler.advanceUntilIdle()
        val backend2 = factory.createdBackends[2]
        assertThat(controller.sessionState.value.junctionSpeechStatus).isEqualTo(JunctionSpeechStatus.INITIALIZING)

        // Approach 120 m junction while engine is still starting late -> queues one cue.
        emitDistance(0.0)
        emitDistance(40.0)
        assertThat(factory.allSpokenCalls).isEmpty()

        // Engine finishes starting late -> delivers that one timely German cue in the German voice.
        backend2.completeInit(TextToSpeech.SUCCESS)
        testScheduler.advanceUntilIdle()
        assertThat(controller.sessionState.value.junctionSpeechStatus).isEqualTo(JunctionSpeechStatus.READY)
        assertThat(factory.allSpokenCalls).hasSize(1)
        assertThat(factory.allSpokenCalls.single().voice).isEqualTo(deVoice)
        assertThat(factory.allSpokenCalls.single().text).isEqualTo("100 Meter bis zur Gabelung: Halte dich links")
    }

    @Test
    fun dropsQueuedCueWhenWalkPausesWhileSpeechStartsLate() = runTest {
        factory.voicesProvider = {
            setOf(JunctionSpeechVoice("en-us", Locale.US, isNetworkConnectionRequired = false, isInstalled = true))
        }
        val (controller, _) = createController()
        assertThat(controller.startByHand(hike.id)).isTrue()
        assertThat(controller.setJunctionWarningsEnabled(true)).isTrue()
        testScheduler.advanceUntilIdle()
        val backend = factory.createdBackends.single()

        emitDistance(0.0)
        emitDistance(40.0)
        assertThat(controller.pause()).isTrue()

        backend.completeInit(TextToSpeech.SUCCESS)
        testScheduler.advanceUntilIdle()
        assertThat(factory.allSpokenCalls).isEmpty()
    }

    @Test
    fun dropsQueuedCueWhenWalkEndsWhileSpeechStartsLate() = runTest {
        factory.voicesProvider = {
            setOf(JunctionSpeechVoice("en-us", Locale.US, isNetworkConnectionRequired = false, isInstalled = true))
        }
        val (controller, _) = createController()
        assertThat(controller.startByHand(hike.id)).isTrue()
        assertThat(controller.setJunctionWarningsEnabled(true)).isTrue()
        testScheduler.advanceUntilIdle()
        val backend = factory.createdBackends.single()

        emitDistance(0.0)
        emitDistance(40.0)
        controller.endWalk()

        backend.completeInit(TextToSpeech.SUCCESS)
        testScheduler.advanceUntilIdle()
        assertThat(backend.shutdownCount).isAtLeast(1)
        assertThat(factory.allSpokenCalls).isEmpty()
    }

    @Test
    fun dropsQueuedCueWhenRouteSwitchesWhileSpeechStartsLate() = runTest {
        factory.voicesProvider = {
            setOf(JunctionSpeechVoice("en-us", Locale.US, isNetworkConnectionRequired = false, isInstalled = true))
        }
        val (controller, _) = createController()
        assertThat(controller.startByHand(hike.id)).isTrue()
        assertThat(controller.setJunctionWarningsEnabled(true)).isTrue()
        testScheduler.advanceUntilIdle()
        val backend = factory.createdBackends.single()

        emitDistance(0.0)
        emitDistance(40.0)
        controller.onHikeRouteChanged(hike.id, hike.route.reversed())
        testScheduler.advanceUntilIdle()

        backend.completeInit(TextToSpeech.SUCCESS)
        testScheduler.advanceUntilIdle()
        assertThat(factory.allSpokenCalls).isEmpty()
    }

    @Test
    fun dropsQueuedCueWhenHikerPassesForkWhileSpeechStartsLate() = runTest {
        factory.voicesProvider = {
            setOf(JunctionSpeechVoice("en-us", Locale.US, isNetworkConnectionRequired = false, isInstalled = true))
        }
        val (controller, _) = createController()
        assertThat(controller.startByHand(hike.id)).isTrue()
        assertThat(controller.setJunctionWarningsEnabled(true)).isTrue()
        testScheduler.advanceUntilIdle()
        val backend = factory.createdBackends.single()

        // Advance onto and well past the 120 m junction before TTS initialization finishes.
        emitDistance(0.0)
        emitDistance(40.0)
        emitDistance(115.0)
        emitDistance(160.0)
        assertThat(controller.sessionState.value.lastJunctionCue).isNotNull()

        backend.completeInit(TextToSpeech.SUCCESS)
        testScheduler.advanceUntilIdle()
        assertThat(factory.allSpokenCalls).isEmpty()
    }

    private fun TestScope.createController(): Pair<DefaultTrailWalkController, AndroidJunctionVoice> {
        val hikeClock = HikeClock(clock)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val scope = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler))
        val voice = AndroidJunctionVoice(
            context = context,
            launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
            backendFactory = factory,
            appLocaleProvider = AppLocaleProvider { preferredLocales }
        )
        val reminderController = DefaultHikeReminderController(
            notifier = reminderNotifier,
            userSettingsRepository = settingsRepository,
            clock = hikeClock,
            applicationScope = scope
        )
        val notificationController = LiveUpdateNotificationController(
            builder = RecordingNotificationBuilder(context),
            poster = LocalFakeNotificationPoster(),
            clock = clock
        )
        val controller = DefaultTrailWalkController(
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
                ): TrailJunctionRead = TrailJunctionRead(stubJunctions)
            },
            junctionVoice = voice,
            appReviewPrompt = FakeAppReviewPrompt(),
            applicationScope = scope
        )
        return controller to voice
    }

    private suspend fun emitDistance(meters: Double) {
        clock.advanceBy(Duration.ofSeconds(10))
        val coord = checkNotNull(profile.coordinateAt(meters))
        locationFeed.emitFix(
            LocationFix(
                latitude = coord.latitude,
                longitude = coord.longitude,
                timestampEpochMillis = clock.now().toEpochMilli(),
                horizontalAccuracyMeters = 5.0,
                elevationMeters = 540.0,
                speedMps = 1.4
            )
        )
    }

    private companion object {
        const val START_TIME_MILLIS = 1_780_000_000_000L
    }
}
