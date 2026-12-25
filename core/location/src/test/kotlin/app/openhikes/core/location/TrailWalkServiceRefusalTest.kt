package app.openhikes.core.location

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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * A followed trail whose start, resume or restore comes to nothing only after the screen that asked
 * has closed, because Android refuses the location service or because the hiker went Back: what is
 * shown and stored must still be what became of the walk.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class TrailWalkServiceRefusalTest {
    private val clock = TestClock(Instant.ofEpochMilli(START_TIME_MILLIS))
    private val hike = thumseeLoop()
    private val hikeRepository = DefaultTrailWalkControllerTest.WalkTestHikeRepository(listOf(hike))
    private val settingsRepository = LocalFakeUserSettingsRepository()
    private val locationFeed = LocalFakeLocationFeed()
    private val serviceBridge = LocalFakeServiceBridge()

    @Test
    fun aRefusedResumeLeavesTheWalkPausedAndTheNextOneGoesOn() = runTest {
        val controller = createController()
        assertThat(controller.startByHand(hike.id)).isTrue()
        assertThat(controller.pause()).isTrue()

        refusedAfterTheScreenClosed { controller.resume() }

        assertThat(controller.sessionState.value.phase).isEqualTo(TrailWalkPhase.PAUSED)
        assertThat(storedPhases()).containsExactly(TrailWalkPhase.PAUSED)

        assertThat(controller.resume()).isTrue()
        assertThat(controller.sessionState.value.phase).isEqualTo(TrailWalkPhase.FOLLOWING)
    }

    @Test
    fun aRefusedStartLeavesNoWalk() = runTest {
        val controller = createController()

        refusedAfterTheScreenClosed { controller.startByHand(hike.id) }

        assertThat(controller.sessionState.value.isWalkActive).isFalse()
        assertThat(storedPhases()).isEmpty()
        assertThat(locationFeed.activeProfile.value).isNull()
    }

    /** The checkpoint is on disk already when the hike's sheet closes: only the word of it is still to come. */
    @Test
    fun aStartCanceledWhileItsCheckpointIsStoredLeavesNoWalk() = runTest {
        val controller = createController()
        controller.restoreAtLaunch()
        val stored = CompletableDeferred<Unit>().also { hikeRepository.walkReplies += it }
        val screen = launch { controller.startByHand(hike.id) }
        runCurrent()
        assertThat(storedPhases()).containsExactly(TrailWalkPhase.FOLLOWING)

        screen.cancel()
        stored.complete(Unit)
        runCurrent()

        assertThat(screen.isCancelled).isTrue()
        assertThat(controller.sessionState.value.isWalkActive).isFalse()
        assertThat(storedPhases()).isEmpty()
        assertThat(serviceBridge.ensureStartedCount).isEqualTo(0)
        assertThat(locationFeed.activeProfile.value).isNull()
    }

    @Test
    fun aWalkRestoredAtLaunchAndRefusedIsPaused() = runTest {
        createController().startByHand(hike.id)
        val relaunched = createController()

        refusedAfterTheScreenClosed { relaunched.restoreAtLaunch() }

        assertThat(relaunched.sessionState.value.phase).isEqualTo(TrailWalkPhase.PAUSED)
        assertThat(storedPhases()).containsExactly(TrailWalkPhase.PAUSED)
    }

    /** Runs [ask] from a screen that closes before Android refuses the service and the database is next written. */
    private fun TestScope.refusedAfterTheScreenClosed(ask: suspend () -> Unit) {
        val answer = CompletableDeferred<Unit>()
        val stored = CompletableDeferred<Unit>()
        serviceBridge.onEnsureStarted = {
            serviceBridge.onEnsureStarted = null
            hikeRepository.nextPersistGate = stored
            withContext(NonCancellable) { answer.await() }
            throw SecurityException("Starting FGS with type location requires permissions")
        }
        val screen = launch { ask() }
        runCurrent()
        screen.cancel()
        answer.complete(Unit)
        runCurrent()
        stored.complete(Unit)
        runCurrent()
        assertThat(screen.isCompleted).isTrue()
    }

    private suspend fun storedPhases(): List<TrailWalkPhase> =
        hikeRepository.getOpenWalksInProgress().getOrThrow().map { it.phase }

    private fun thumseeLoop(): Hike {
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

    private fun TestScope.createController(): DefaultTrailWalkController {
        val hikeClock = HikeClock(clock)
        val scope = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler))
        return DefaultTrailWalkController(
            clock = hikeClock,
            hikeRepository = hikeRepository,
            userSettingsRepository = settingsRepository,
            weatherRepository = LocalFakeWeatherRepository(),
            locationFeed = locationFeed,
            recordingController = LocalFakeRecordingController(),
            notificationController = LiveUpdateNotificationController(
                builder = RecordingNotificationBuilder(ApplicationProvider.getApplicationContext()),
                poster = LocalFakeNotificationPoster(),
                clock = clock
            ),
            outings = OutingOwner(serviceBridge),
            hikeReminderController = DefaultHikeReminderController(
                notifier = LocalFakeHikeReminderNotifier(),
                userSettingsRepository = settingsRepository,
                clock = hikeClock,
                applicationScope = scope
            ),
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
