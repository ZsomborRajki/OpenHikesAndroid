package app.openhikes.core.location

import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.model.ActivityHaptic
import app.openhikes.core.model.RecordingFailure
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingPoint
import app.openhikes.core.model.RecordingPointFlags
import app.openhikes.core.model.RecordingRecoveryState
import app.openhikes.core.model.RecordingSeed
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.time.Duration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Android refusing the location service to a recording that asks for it. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RecordingServiceRefusalTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val journalDir: File by lazy { tempFolder.newFolder("journal") }
    private val clock = TestClock()
    private val refusal = SecurityException("Starting FGS with type location requires permissions")

    @Test
    fun aRefusedResumeLeavesThePauseAsItWasAndTheNextOneGoesOn() = recording {
        walkAndPause()
        val paused = controller.state.value
        val storedPause = checkNotNull(journal.loadSession()).metadata.pausedIntervals.single()
        assertThat(storedPause.endedAtEpochMillis).isNull()
        val posted = notificationPoster.posted.size
        val profile = locationFeed.activeProfile.value

        clock.advanceBy(Duration.ofMinutes(5))
        serviceBridge.nextEnsureStartedError = refusal
        assertThat(controller.resume()).isEqualTo(RecordingFailure.ResumeRefused)

        val refused = controller.state.value
        assertThat(refused.copy(failure = null, hapticCue = paused.hapticCue)).isEqualTo(paused)
        assertThat(refused.failure).isEqualTo(RecordingFailure.ResumeRefused)
        assertThat(refused.hapticCue?.haptic).isEqualTo(ActivityHaptic.FAILED)
        val stored = checkNotNull(journal.loadSession())
        assertThat(stored.points).hasSize(3)
        assertThat(stored.metadata.pausedIntervals).containsExactly(storedPause)
        // The paused notification and the watch for the hiker walking on are still there.
        assertThat(notificationPoster.posted).hasSize(posted)
        assertThat(locationFeed.activeProfile.value).isEqualTo(profile)
        assertThat(serviceBridge.stopServiceCount).isEqualTo(0)

        // Not a way to a second recording.
        controller.start()
        assertThat(controller.state.value.sessionId).isEqualTo(paused.sessionId)

        clock.advanceBy(Duration.ofMinutes(1))
        assertThat(controller.resume()).isNull()
        assertThat(controller.state.value.phase).isEqualTo(RecordingPhase.RECORDING)
        assertThat(controller.state.value.failure).isNull()
        val resumed = checkNotNull(journal.loadSession()).metadata.pausedIntervals.single()
        assertThat(resumed.startedAtEpochMillis).isEqualTo(storedPause.startedAtEpochMillis)
        assertThat(resumed.endedAtEpochMillis).isEqualTo(clock.now().toEpochMilli())
    }

    @Test
    fun everyRefusedResumeIsFeltAndTheNoticeCanBeDismissed() = recording {
        walkAndPause()
        serviceBridge.nextEnsureStartedError = refusal
        controller.resume()
        val first = checkNotNull(controller.state.value.hapticCue).serial

        serviceBridge.nextEnsureStartedError = IllegalStateException("Not allowed in background")
        controller.resume()
        assertThat(controller.state.value.failure).isEqualTo(RecordingFailure.ResumeRefused)
        assertThat(checkNotNull(controller.state.value.hapticCue).serial).isGreaterThan(first)

        controller.dismissFailure()
        assertThat(controller.state.value.failure).isNull()
        assertThat(controller.state.value.phase).isEqualTo(RecordingPhase.PAUSED)
    }

    @Test
    fun aRecordingWhoseResumeWasRefusedStopsAndSaves() = recording {
        walkAndPause()
        serviceBridge.nextEnsureStartedError = refusal
        controller.resume()

        val saved = controller.stop(customName = null, offeredTitle = "Ridge")

        assertThat(saved.isSuccess).isTrue()
        assertThat(controller.state.value.phase).isEqualTo(RecordingPhase.IDLE)
        assertThat(journal.loadSession()).isNull()
    }

    @Test
    fun aRefusedResumeHearsSoThoughTheNextOneIsAlreadyUnderWay() = recording {
        walkAndPause()
        val secondAnswer = CompletableDeferred<Unit>()
        serviceBridge.onEnsureStarted = {
            serviceBridge.onEnsureStarted = { withContext(NonCancellable) { secondAnswer.await() } }
            throw refusal
        }

        val fromTheWatch = testScope.async { controller.resume() }
        val fromThePhone = testScope.async { controller.resume() }
        testScope.runCurrent()

        val shownMeanwhile = controller.state.value.failure
        val heardOnTheWatch = fromTheWatch.await()
        // Answered before anything is asserted: a test that failed first would wait for it for good.
        secondAnswer.complete(Unit)

        // The second try had taken the first one's reason off the screen.
        assertThat(shownMeanwhile).isNull()
        assertThat(heardOnTheWatch).isEqualTo(RecordingFailure.ResumeRefused)
        assertThat(fromThePhone.await()).isNull()
        assertThat(controller.state.value.phase).isEqualTo(RecordingPhase.RECORDING)
    }

    @Test
    fun aRefusedStartLeavesNoRecordingAndTheNextOneStarts() = recording {
        serviceBridge.nextEnsureStartedError = refusal
        controller.start()

        val refused = controller.state.value
        assertThat(refused.phase).isEqualTo(RecordingPhase.FAILED)
        assertThat(refused.failure).isEqualTo(RecordingFailure.StartRefused)
        assertThat(refused.sessionId).isNull()
        assertThat(refused.isActive).isFalse()
        assertThat(journal.loadSession()).isNull()
        assertThat(controller.hasUnsettledRecording()).isFalse()
        assertThat(hikeRepository.hikes.first()).isEmpty()
        assertThat(locationFeed.activeProfile.value).isNull()

        controller.start()
        assertThat(controller.state.value.phase).isEqualTo(RecordingPhase.WAITING_FOR_FIX)
        assertThat(controller.state.value.failure).isNull()
    }

    @Test
    fun aRefusedStartThatTookOverAWalkKeepsItsGroundPaused() = recording {
        val now = clock.now().toEpochMilli()
        val walked = (0..3).map { index ->
            RecordingPoint(
                latitude = 47.7100 + index * 0.0010,
                longitude = 12.83177,
                timestampEpochMillis = now - 20 * 60_000L + index * 120_000L,
                horizontalAccuracyMeters = RecordingSeed.CARRIED_ACCURACY_METERS,
                flags = RecordingPointFlags.CARRIED
            )
        }
        serviceBridge.nextEnsureStartedError = refusal
        controller.start(
            carrying = RecordingSeed(startedAtEpochMillis = walked.first().timestampEpochMillis, points = walked)
        )

        val refused = controller.state.value
        assertThat(refused.phase).isEqualTo(RecordingPhase.PAUSED)
        assertThat(refused.failure).isEqualTo(RecordingFailure.TakeOverRefused)
        assertThat(refused.isStoppable).isTrue()
        assertThat(refused.hapticCue?.haptic).isEqualTo(ActivityHaptic.FAILED)
        assertThat(locationFeed.activeProfile.value).isNull()
        val stored = checkNotNull(journal.loadSession())
        assertThat(stored.points).isEqualTo(walked)
        assertThat(stored.metadata.pausedIntervals.single().endedAtEpochMillis).isNull()

        assertThat(controller.resume()).isNull()
        assertThat(controller.state.value.phase).isEqualTo(RecordingPhase.RECORDING)
        assertThat(controller.state.value.sessionId).isEqualTo(refused.sessionId)
        assertThat(controller.trace.value.points).hasSize(walked.size)
    }

    @Test
    fun aRefusedStartThatComesAfterTheScreenClosedStillLeavesNoRecording() = recording {
        val answer = CompletableDeferred<Unit>()
        serviceBridge.onEnsureStarted = {
            withContext(NonCancellable) { answer.await() }
            throw refusal
        }
        val screen = testScope.launch { controller.start() }
        testScope.runCurrent()
        assertThat(controller.state.value.phase).isEqualTo(RecordingPhase.WAITING_FOR_FIX)

        screen.cancel()
        answer.complete(Unit)
        testScope.runCurrent()

        assertThat(controller.state.value.phase).isEqualTo(RecordingPhase.FAILED)
        assertThat(controller.state.value.failure).isEqualTo(RecordingFailure.StartRefused)
        assertThat(controller.state.value.sessionId).isNull()
        assertThat(journal.loadSession()).isNull()
    }

    @Test
    fun aResumeGoesOnThoughTheScreenClosedBeforeAndroidAnswered() = recording {
        walkAndPause()
        val answer = CompletableDeferred<Unit>()
        serviceBridge.onEnsureStarted = { withContext(NonCancellable) { answer.await() } }
        val screen = testScope.launch { controller.resume() }
        testScope.runCurrent()
        assertThat(controller.state.value.phase).isEqualTo(RecordingPhase.PAUSED)

        screen.cancel()
        answer.complete(Unit)
        testScope.runCurrent()

        assertThat(controller.state.value.phase).isEqualTo(RecordingPhase.RECORDING)
        assertThat(checkNotNull(journal.loadSession()).metadata.pausedIntervals.single().endedAtEpochMillis)
            .isNotNull()
    }

    @Test
    fun aRecoveryRefusedAfterTheScreenClosedWaitsPausedForTheHiker() {
        recording {
            controller.start()
            repeat(3) { step -> walkTo(47.71842 + step * 0.0006) }
        }
        recording {
            val answer = CompletableDeferred<Unit>()
            serviceBridge.onEnsureStarted = {
                withContext(NonCancellable) { answer.await() }
                throw refusal
            }
            val screen = testScope.launch { controller.recoverOpenSession(automaticallyResume = true) }
            testScope.runCurrent()

            screen.cancel()
            answer.complete(Unit)
            testScope.runCurrent()

            assertThat(controller.state.value.phase).isEqualTo(RecordingPhase.PAUSED)
            assertThat(controller.state.value.recoveryState)
                .isInstanceOf(RecordingRecoveryState.NeedsDecision::class.java)
            assertThat(locationFeed.activeProfile.value).isNull()
            assertThat(checkNotNull(journal.loadSession()).metadata.pausedIntervals.single().endedAtEpochMillis)
                .isNull()
        }
    }

    private class Launch(val testScope: TestScope, engine: RecordingEngineLaunch) {
        val controller = engine.controller
        val journal = engine.journal
        val hikeRepository = engine.hikeRepository
        val serviceBridge = engine.serviceBridge
        val locationFeed = engine.locationFeed
        val notificationPoster = engine.notificationPoster
        private val clock = engine.clock
        private val emit: suspend (Double) -> Unit = { latitude -> engine.emitFix(latitude) }

        suspend fun walkTo(latitude: Double) {
            clock.advanceBy(Duration.ofSeconds(10))
            emit(latitude)
            testScope.runCurrent()
        }

        suspend fun walkAndPause() {
            controller.start()
            repeat(3) { step -> walkTo(47.71842 + step * 0.0006) }
            controller.pause()
            testScope.runCurrent()
        }
    }

    /** One process of the app over [journalDir], ended afterwards as a crash ends it. */
    private fun recording(body: suspend Launch.() -> Unit) = runTest {
        val engine = launchRecordingEngine(
            dispatcher = StandardTestDispatcher(testScheduler),
            journalDir = journalDir,
            libraryStorage = LibraryStorage.Durable,
            clock = clock
        )
        try {
            Launch(this, engine).body()
        } finally {
            engine.end()
        }
    }
}
