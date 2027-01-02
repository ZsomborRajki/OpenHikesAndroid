package app.openhikes.core.location

import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.model.QuickSettingsToggleOutcome
import app.openhikes.core.model.RecordingFailure
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A Stop that could not be written, and the next one, wherever that comes from. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class StopAfterFailedStopTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val clock = TestClock()
    private val handles = FaultyHandleFactory()

    @Test
    fun theTilesStopKeepsTheNameAndTheEndOfTheFirstHoweverOftenItFails() = runFailedStop { launch, stoppedAt ->
        val tile = launch.outsideStops()
        assertThat(tile.toggleRecording()).isInstanceOf(QuickSettingsToggleOutcome.Failed::class.java)
        val failure = launch.controller.state.value.failure as RecordingFailure.Storage
        assertThat(failure.failedStop?.customName).isEqualTo(TYPED_NAME)
        assertThat(failure.failedStop?.endedAtEpochMillis).isEqualTo(stoppedAt)

        handles.failAllSynchronizes = false
        clock.advanceBy(Duration.ofMinutes(10))
        assertThat(tile.toggleRecording()).isInstanceOf(QuickSettingsToggleOutcome.StoppedSaved::class.java)

        launch.assertSaved(name = TYPED_NAME, endedAt = stoppedAt)
    }

    @Test
    fun theWatchsStopOnceTheFailureIsDismissedKeepsThemToo() = runFailedStop { launch, stoppedAt ->
        handles.failAllSynchronizes = false
        launch.controller.dismissFailure()
        assertThat(launch.controller.state.value.phase).isEqualTo(RecordingPhase.PAUSED)

        val sessionId = launch.controller.state.value.sessionId
        assertThat(launch.outsideStops().stopActiveRecording(expectedSessionId = sessionId))
            .isInstanceOf(QuickSettingsToggleOutcome.StoppedSaved::class.java)

        launch.assertSaved(name = TYPED_NAME, endedAt = stoppedAt)
    }

    @Test
    fun aStopThatBringsANameTakesItAndStillEndsTheHikeAtTheFirst() = runFailedStop { launch, stoppedAt ->
        handles.failAllSynchronizes = false
        launch.controller.dismissFailure()
        // The name question holds what was typed before.
        assertThat(launch.controller.settledStopDecision()?.typedName).isEqualTo(TYPED_NAME)

        launch.controller.stop(customName = "Lake Loop", offeredTitle = "Morning Hike").getOrThrow()

        launch.assertSaved(name = "Lake Loop", endedAt = stoppedAt)
    }

    @Test
    fun aRecordingThatWentOnEndsWhenItIsReallyStopped() = runFailedStop { launch, stoppedAt ->
        handles.failAllSynchronizes = false
        launch.controller.dismissFailure()
        launch.controller.resume()
        runCurrent()
        walkTo(launch, 47.71900)
        clock.advanceBy(Duration.ofMinutes(1))
        val stoppedAgainAt = clock.now().toEpochMilli()
        assertThat(stoppedAgainAt).isGreaterThan(stoppedAt)
        assertThat(launch.controller.settledStopDecision()?.typedName).isNull()

        assertThat(launch.outsideStops().toggleRecording())
            .isInstanceOf(QuickSettingsToggleOutcome.StoppedSaved::class.java)

        launch.assertSaved(name = null, endedAt = stoppedAgainAt)
    }

    @Test
    fun theNextRecordingKnowsNothingOfAFailedStopThatWasDiscarded() = runFailedStop { launch, _ ->
        handles.failAllSynchronizes = false
        launch.controller.discard()
        launch.controller.start()
        runCurrent()
        walkTo(launch, 47.71842)
        walkTo(launch, 47.71855)
        walkTo(launch, 47.71868)
        val stoppedAt = clock.now().toEpochMilli()

        assertThat(launch.outsideStops().toggleRecording())
            .isInstanceOf(QuickSettingsToggleOutcome.StoppedSaved::class.java)

        launch.assertSaved(name = null, endedAt = stoppedAt)
    }

    /** A named Stop on a phone that takes no write, and ten minutes after it. */
    private fun runFailedStop(body: suspend TestScope.(RecordingEngineLaunch, Long) -> Unit) = runTest {
        val launch = launchRecordingEngine(
            StandardTestDispatcher(testScheduler),
            tempFolder.newFolder("journal"),
            LibraryStorage.Durable,
            clock,
            journalHandles = handles,
            launchConfig = LaunchConfig(isUiTesting = true)
        )
        try {
            launch.controller.start()
            runCurrent()
            walkTo(launch, 47.71842)
            walkTo(launch, 47.71855)
            handles.failAllSynchronizes = true
            walkTo(launch, 47.71868)
            val stoppedAt = clock.now().toEpochMilli()
            assertThat(launch.controller.stop(TYPED_NAME, offeredTitle = "Morning Hike").isFailure).isTrue()
            clock.advanceBy(Duration.ofMinutes(10))
            body(launch, stoppedAt)
        } finally {
            launch.end()
        }
    }

    private suspend fun TestScope.walkTo(launch: RecordingEngineLaunch, latitude: Double) {
        clock.advanceBy(Duration.ofSeconds(10))
        launch.emitFix(latitude)
        runCurrent()
    }

    /** What the Quick Settings tile taps, and the watch's Stop goes through. */
    private fun RecordingEngineLaunch.outsideStops(): QuickSettingsRecordingCoordinator {
        val snapshotStore = SyncWidgetStore()
        return QuickSettingsRecordingCoordinator(
            recordingController = controller,
            trailWalkController = NoTrailWalk(),
            launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
            snapshotStore = snapshotStore,
            updateDispatcher = SyncWidgetDispatcher(snapshotStore)
        )
    }

    private suspend fun RecordingEngineLaunch.assertSaved(name: String?, endedAt: Long) {
        assertThat(controller.state.value.phase).isEqualTo(RecordingPhase.IDLE)
        val saved = checkNotNull(controller.completedSave.value).hikeId
        assertThat(hikeRepository.observeHike(saved).first()?.customName).isEqualTo(name)
        assertThat(hikeRepository.lastFinalizedEndedAtEpochMillis).isEqualTo(endedAt)
    }

    private companion object {
        const val TYPED_NAME = "Ridge Loop"
    }
}
