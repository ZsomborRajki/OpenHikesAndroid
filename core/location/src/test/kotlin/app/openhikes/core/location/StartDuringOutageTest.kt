package app.openhikes.core.location

import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.model.RecordingEnergyProfile
import app.openhikes.core.model.RecordingFailure
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingPoint
import app.openhikes.core.model.RecordingRecoveryState
import app.openhikes.core.model.RecordingSeed
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.time.Duration
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A Start that meets a journal write that fails ends in one state, and the hiker hears of that once:
 * the journal's retries go on after the start is over, and must neither tell of it again nor turn it
 * into something else.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class StartDuringOutageTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val journalDir: File by lazy { tempFolder.newFolder("journal") }
    private val outage by lazy { JournalOutage(journalDir) }
    private val clock = TestClock()
    private val library = LocalFakeHikeRepository()
    private val shade = FakeInterruptedHikeNotifier()

    @Test
    fun aStartThatCannotBeWrittenNeverBeganAndTheNextOneDoes() = launch {
        outage.blockMetadata()
        engine.controller.start()
        passTheRetries()

        val lost = engine.controller.state.value
        assertThat(lost.isStartLost).isTrue()
        assertThat(lost.failure).isInstanceOf(RecordingFailure.Storage::class.java)
        assertThat(engine.controller.isStartPending).isFalse()
        assertThat(toldOf()).containsExactly(HikeInterruption.NOT_STARTED)
        assertThat(library.drafts).isEmpty()

        outage.end()
        engine.controller.start()
        testScope.runCurrent()
        assertThat(engine.controller.state.value.isRunning).isTrue()
        assertThat(shade.recording).isNull()
    }

    @Test
    fun aTakeOverAndroidRefusedStaysThatWhileItsPauseWaitsForARetry() = launch {
        engine.serviceBridge.nextEnsureStartedError = IllegalStateException("Not allowed from the background")
        engine.serviceBridge.onEnsureStarted = { outage.blockMetadata() }
        engine.controller.start(carrying = walkedGround())
        testScope.pass(seconds = 2)
        assertThat(engine.controller.isStartPending).isFalse()
        assertThat(engine.journal.openSession()?.pausedIntervals).isEmpty()

        outage.end()
        passTheRetries()

        assertThat(engine.controller.state.value.phase).isEqualTo(RecordingPhase.PAUSED)
        assertThat(engine.controller.state.value.failure).isEqualTo(RecordingFailure.TakeOverRefused)
        assertThat(toldOf()).containsExactly(HikeInterruption.NOT_TAKEN_OVER)
        assertThat(engine.journal.openSession()?.pausedIntervals?.single()?.isOpen).isTrue()
        assertThat(engine.journal.loadSession()?.points).hasSize(2)
    }

    @Test
    fun aStartWithoutFixesStaysThatOnceTheRetriesOfItsPauseRunOut() = launch {
        engine.locationFeed.startRegistrationResult = {
            outage.blockMetadata()
            LocationRegistrationResult.ProviderUnavailable()
        }
        engine.controller.start()
        passTheRetries()

        assertThat(engine.controller.state.value.phase).isEqualTo(RecordingPhase.FAILED)
        assertThat(engine.controller.state.value.failure).isEqualTo(RecordingFailure.LocationUnavailable)
        assertThat(engine.controller.isStartPending).isFalse()
        assertThat(toldOf()).containsExactly(HikeInterruption.NO_LOCATION)
    }

    /** It began, and waits for Location: only the retries of its pause end it. */
    @Test
    fun aStartWithLocationOffEndsOnceTheRetriesOfItsPauseRunOut() = launch {
        engine.locationFeed.isLocationOn = false
        engine.serviceBridge.onEnsureStarted = { outage.blockMetadata() }
        engine.controller.start()
        testScope.pass(seconds = 2)
        assertThat(engine.controller.state.value.isLocationOff).isTrue()
        assertThat(engine.controller.isStartPending).isFalse()
        assertThat(toldOf()).isEmpty()

        passTheRetries()

        assertThat(engine.controller.state.value.phase).isEqualTo(RecordingPhase.FAILED)
        assertThat(engine.controller.state.value.failure).isInstanceOf(RecordingFailure.Storage::class.java)
        assertThat(engine.controller.state.value.isStartLost).isFalse()
        assertThat(toldOf()).containsExactly(HikeInterruption.NOT_WRITTEN)
    }

    /** Record tapped before the shell has looked at what the process before left. */
    @Test
    fun aStartOverAPauseOnlyTheTrackKnowsOfLeavesThatRecordingPaused() = runTest {
        val before = launchEngine()
        before.controller.start()
        runCurrent()
        before.emitFix(47.71842)
        runCurrent()
        outage.blockMetadata()
        before.controller.pause()
        runCurrent()
        val paused = before.controller.state.value
        before.end()

        val next = launchEngine()
        next.controller.start()
        runCurrent()

        assertThat(next.controller.state.value.phase).isEqualTo(RecordingPhase.PAUSED)
        assertThat(next.controller.state.value.sessionId).isEqualTo(paused.sessionId)
        assertThat(next.controller.state.value.recoveryState)
            .isInstanceOf(RecordingRecoveryState.NeedsDecision::class.java)
        assertThat(next.controller.isStartPending).isFalse()
        assertThat(next.locationFeed.activeProfile.value).isAnyOf(null, RecordingEnergyProfile.PausedWatch)
        next.end()
    }

    private inner class Launch(val testScope: TestScope, val engine: RecordingEngineLaunch) {
        fun toldOf(): List<HikeInterruption> = shade.told.map { it.why }

        /** Longer than every retry of a failed write together. */
        fun passTheRetries() = testScope.pass(seconds = 60)
    }

    /** The app is off screen, where the notice tells of whatever ends. */
    private fun launch(body: suspend Launch.() -> Unit) = runTest {
        val engine = launchEngine()
        InterruptedHikeNotice(
            recordingController = engine.controller,
            trailWalkController = SyncWalkStub(),
            cutOffHikes = CutOffHikeCheck(engine.journal, library, engine.locationFeed, engine.hikeClock),
            notifier = shade,
            hikeReminderController = engine.reminderController,
            applicationScope = backgroundScope
        ).start()
        runCurrent()
        try {
            Launch(this, engine).body()
        } finally {
            engine.end()
        }
    }

    private fun walkedGround(): RecordingSeed {
        val beganAt = clock.now().minus(Duration.ofMinutes(20)).toEpochMilli()
        val points = listOf(47.7100, 47.7110).mapIndexed { index, latitude ->
            RecordingPoint(
                latitude = latitude,
                longitude = 12.83177,
                timestampEpochMillis = beganAt + index * 120_000L,
                horizontalAccuracyMeters = RecordingSeed.CARRIED_ACCURACY_METERS
            )
        }
        return RecordingSeed(startedAtEpochMillis = beganAt, points = points)
    }

    private fun TestScope.launchEngine(): RecordingEngineLaunch = launchRecordingEngine(
        StandardTestDispatcher(testScheduler),
        journalDir,
        LibraryStorage.Durable,
        clock,
        library
    )

    private fun TestScope.pass(seconds: Int) = repeat(seconds) {
        clock.advanceBy(Duration.ofSeconds(1))
        advanceTimeBy(1_000L)
        runCurrent()
    }
}
