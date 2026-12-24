package app.openhikes.core.location

import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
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

/** What the notice makes of the recorder's own failures when the hiker is faster than it. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FailedStartNoticeTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val shade = FakeInterruptedHikeNotifier()

    @Test
    fun theNextStartThatFailsTheSameWayIsToldThoughTheOneBeforeWasJustDismissed() = running {
        engine.hikeRepository.failingDraftClaims = 2
        start()
        assertThat(shade.told).hasSize(1)

        busy.isHolding = true
        engine.controller.dismissFailure()
        start()
        busy.release()
        testScope.runCurrent()

        assertThat(shade.told).hasSize(2)
    }

    @Test
    fun aFailedStartSeenOnTheScreenMarksNothingOfTheRecordingThatFollows() = running {
        engine.hikeRepository.failingDraftClaims = 1
        start()

        busy.isHolding = true
        notice.onRecordingScreenSeen(engine.controller.state.value)
        start()
        busy.release()
        testScope.runCurrent()

        assertThatTheRecordingWouldBeFoundCutOff()
    }

    @Test
    fun aRecordingSeenBrokenOffMarksNothingOfTheOneThatFollows() = running {
        engine.locationFeed.startRegistrationResult = { LocationRegistrationResult.ProviderUnavailable() }
        start()
        assertThat(engine.controller.state.value.sessionId).isNotNull()

        busy.isHolding = true
        notice.onRecordingScreenSeen(engine.controller.state.value)
        engine.controller.discard()
        engine.locationFeed.startRegistrationResult = { LocationRegistrationResult.Registered }
        start()
        busy.release()
        testScope.runCurrent()

        assertThatTheRecordingWouldBeFoundCutOff()
    }

    private class Launch(
        val testScope: TestScope,
        val engine: RecordingEngineLaunch,
        val notice: InterruptedHikeNotice,
        private val cutOffHikes: CutOffHikeCheck,
        /** What the notice runs on, apart from the recorder. */
        val busy: HoldingDispatcher
    ) {
        suspend fun start() {
            engine.controller.start()
            testScope.runCurrent()
        }

        suspend fun assertThatTheRecordingWouldBeFoundCutOff() {
            assertThat(engine.controller.state.value.isRunning).isTrue()
            assertThat(cutOffHikes.find()).isNotNull()
        }
    }

    private fun running(body: suspend Launch.() -> Unit) = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val clock = TestClock()
        val engine = launchRecordingEngine(dispatcher, tempFolder.newFolder(), LibraryStorage.Durable, clock)
        val busy = HoldingDispatcher(dispatcher)
        val cutOffHikes = CutOffHikeCheck(
            engine.journal,
            WalksInProgressRepository(),
            engine.locationFeed,
            engine.hikeClock
        )
        val notice = InterruptedHikeNotice(
            recordingController = engine.controller,
            trailWalkController = SyncWalkStub(),
            cutOffHikes = cutOffHikes,
            notifier = shade,
            hikeReminderController = engine.reminderController,
            applicationScope = CoroutineScope(backgroundScope.coroutineContext + busy)
        )
        notice.start()
        runCurrent()
        try {
            Launch(this, engine, notice, cutOffHikes, busy).body()
        } finally {
            engine.end()
        }
    }
}
