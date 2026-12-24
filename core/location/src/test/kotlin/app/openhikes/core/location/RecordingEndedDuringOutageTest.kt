package app.openhikes.core.location

import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.model.RecordingEnergyProfile
import app.openhikes.core.model.RecordingFailure
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingRecoveryState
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
 * A process that ends while a write of its recording waits for a retry, and what the two ways back
 * then do: the service Android starts again, which asks [CutOffHikeCheck], and the hiker's own launch.
 * What the hiker had paused or stopped records nothing more until they say so.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RecordingEndedDuringOutageTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val journalDir: File by lazy { tempFolder.newFolder("journal") }
    private val outage by lazy { JournalOutage(journalDir) }
    private val clock = TestClock()
    private val library = LocalFakeHikeRepository()

    @Test
    fun aPauseAFullPhoneCouldNotTakeWaitsForTheHikerToResume() = runTest {
        recordUntilTheProcessEnds { launch ->
            outage.blockMetadata()
            launch.controller.pause()
            runCurrent()
            assertThat(launch.controller.state.value.phase).isEqualTo(RecordingPhase.PAUSED)
            assertThat(launch.controller.state.value.failure).isNull()
        }

        assertWaitsForTheHiker()
    }

    /** Shown as paused, it would go on by itself in the next process, which could not know. */
    @Test
    fun aPauseThatCanBeWrittenNowhereEndsTheRecordingAndSaysSo() = runTest {
        recordUntilTheProcessEnds { launch ->
            outage.blockMetadata()
            outage.blockTrack()
            launch.controller.pause()
            runCurrent()
            assertThat(launch.controller.state.value.phase).isEqualTo(RecordingPhase.FAILED)
            assertThat(launch.controller.state.value.failure).isInstanceOf(RecordingFailure.Storage::class.java)
            assertThat(launch.serviceBridge.isRunning).isFalse()

            // The journal still tries: once there is room, the next process knows of the pause.
            outage.end()
            pass(seconds = 6)
        }

        assertWaitsForTheHiker()
    }

    @Test
    fun anAutoPauseTheHikerMadeTheirOwnOnAFullPhoneWaitsForThemToo() = runTest {
        recordUntilTheProcessEnds { launch ->
            outage.blockMetadata()
            standUntilAutoPaused(launch)
            launch.controller.pause()
            runCurrent()
            assertThat(launch.controller.state.value.isAutoPaused).isFalse()
        }

        assertWaitsForTheHiker()
    }

    @Test
    fun anAutoPauseAFullPhoneCouldNotTakeGoesOnByItself() = runTest {
        recordUntilTheProcessEnds { launch ->
            outage.blockMetadata()
            standUntilAutoPaused(launch)
        }

        assertGoesOn(pointCount = 2)
    }

    /** On disk it waits for the hiker, and nothing they or the walk did since says otherwise. */
    @Test
    fun locationGoingOffDuringAnAutoPauseOnAFullPhoneLeavesThatPauseStanding() = runTest {
        recordUntilTheProcessEnds { launch ->
            standUntilAutoPaused(launch)
            outage.blockMetadata()
            launch.locationFeed.isLocationOn = false
            pass(seconds = 5)
            assertThat(launch.controller.state.value.isLocationOff).isTrue()
        }

        assertThat(lookOfTheServiceStartedAgain()?.canGoOn).isFalse()
        val next = launchEngine()
        next.controller.recoverOpenSession()
        runCurrent()
        assertThat(next.controller.state.value.phase).isEqualTo(RecordingPhase.PAUSED)
        next.end()
    }

    @Test
    fun aPauseTheHikerEndedOnAFullPhoneGoesOn() = runTest {
        recordUntilTheProcessEnds { launch ->
            launch.controller.pause()
            runCurrent()
            outage.blockMetadata()
            pass(seconds = 5)
            launch.controller.resume()
            walkTo(launch, 47.71900, afterSeconds = 6)
            assertThat(launch.controller.state.value.phase).isEqualTo(RecordingPhase.RECORDING)
            pass(seconds = 5)
        }

        assertGoesOn(pointCount = 3)
    }

    /** The last write of the metadata was before the break, and what says of its end is as fresh as that. */
    @Test
    fun aLongBreakTheHikerEndedOnAFullPhoneGoesOnToo() = runTest {
        recordUntilTheProcessEnds { launch ->
            launch.controller.pause()
            runCurrent()
            outage.blockMetadata()
            pass(seconds = 600)
            launch.controller.resume()
            walkTo(launch, 47.71900, afterSeconds = 6)
            assertThat(launch.controller.state.value.phase).isEqualTo(RecordingPhase.RECORDING)
            pass(seconds = 5)
        }

        assertGoesOn(pointCount = 3)
    }

    /** A Stop too soon leaves the hike stopped on disk; the hiker then walked on with it. */
    @Test
    fun aRecordingCarriedOnAfterAStopTooSoonIsNotSavedAsStopped() = runTest {
        val launch = launchEngine()
        launch.controller.start()
        runCurrent()
        walkTo(launch, 47.71842, afterSeconds = 6)
        launch.controller.stop(customName = null, offeredTitle = null)
        assertThat(launch.controller.state.value.failure).isEqualTo(RecordingFailure.TooShort)

        outage.blockMetadata()
        pass(seconds = 3)
        launch.controller.dismissFailure()
        launch.controller.resume()
        walkTo(launch, 47.71855, afterSeconds = 6)
        walkTo(launch, 47.71870, afterSeconds = 6)
        pass(seconds = 5)
        assertThat(launch.controller.state.value.phase).isEqualTo(RecordingPhase.RECORDING)
        launch.end()

        assertGoesOn(pointCount = 3)
        assertThat(library.finalizeCount).isEqualTo(0)
    }

    @Test
    fun aStopAFullPhoneCouldNotTakeWaitsForTheHiker() = runTest {
        recordUntilTheProcessEnds { launch ->
            outage.blockMetadata()
            assertThat(launch.controller.stop(customName = null, offeredTitle = null).isFailure).isTrue()
            assertThat(launch.controller.state.value.failure).isInstanceOf(RecordingFailure.Storage::class.java)
        }

        assertWaitsForTheHiker()
    }

    /** Two points on disk, then what the test does, and the end of the process within a few seconds of it. */
    private suspend fun TestScope.recordUntilTheProcessEnds(body: suspend (RecordingEngineLaunch) -> Unit) {
        val launch = launchEngine()
        try {
            launch.controller.start()
            runCurrent()
            walkTo(launch, 47.71842, afterSeconds = 6)
            walkTo(launch, 47.71882, afterSeconds = 12)
            body(launch)
        } finally {
            launch.end()
        }
    }

    private suspend fun TestScope.standUntilAutoPaused(launch: RecordingEngineLaunch) {
        repeat(3) { walkTo(launch, 47.71882, afterSeconds = 12) }
        assertThat(launch.controller.state.value.isAutoPaused).isTrue()
    }

    private suspend fun TestScope.assertWaitsForTheHiker() {
        pass(seconds = 3)
        assertThat(lookOfTheServiceStartedAgain()).isNull()
        val next = launchEngine()
        try {
            next.controller.recoverOpenSession()
            runCurrent()
            val state = next.controller.state.value
            assertThat(state.phase).isEqualTo(RecordingPhase.PAUSED)
            assertThat(state.recoveryState).isInstanceOf(RecordingRecoveryState.NeedsDecision::class.java)
            assertThat(next.locationFeed.activeProfile.value).isAnyOf(null, RecordingEnergyProfile.PausedWatch)
            assertThat(next.controller.stats.value.pointCount).isEqualTo(2)

            outage.end()
            next.controller.resume()
            walkTo(next, 47.71950, afterSeconds = 6)
            assertThat(next.controller.state.value.phase).isEqualTo(RecordingPhase.RECORDING)
            assertThat(next.controller.stats.value.pointCount).isEqualTo(3)
        } finally {
            next.end()
        }
    }

    private suspend fun TestScope.assertGoesOn(pointCount: Int) {
        pass(seconds = 3)
        assertThat(lookOfTheServiceStartedAgain()?.canGoOn).isTrue()
        val next = launchEngine()
        try {
            next.controller.recoverOpenSession()
            runCurrent()
            assertThat(next.controller.state.value.recoveryState).isEqualTo(RecordingRecoveryState.Resumed)
            assertThat(next.controller.state.value.phase).isEqualTo(RecordingPhase.RECORDING)
            assertThat(next.controller.stats.value.pointCount).isEqualTo(pointCount)
        } finally {
            next.end()
        }
    }

    private suspend fun TestScope.lookOfTheServiceStartedAgain(): CutOffHike? {
        val process = launchEngine()
        return try {
            CutOffHikeCheck(process.journal, library, process.locationFeed, process.hikeClock).find()
        } finally {
            process.end()
        }
    }

    private fun TestScope.launchEngine(): RecordingEngineLaunch = launchRecordingEngine(
        StandardTestDispatcher(testScheduler),
        journalDir,
        LibraryStorage.Durable,
        clock,
        library,
        launchConfig = LaunchConfig(isUiTesting = true, autoPauseSecondsOverride = AUTO_PAUSE_SECONDS)
    )

    private fun TestScope.pass(seconds: Int) = repeat(seconds) {
        clock.advanceBy(Duration.ofSeconds(1))
        advanceTimeBy(1_000L)
        runCurrent()
    }

    private suspend fun TestScope.walkTo(launch: RecordingEngineLaunch, latitude: Double, afterSeconds: Int) {
        pass(afterSeconds)
        launch.emitFix(latitude)
        runCurrent()
    }

    private companion object {
        const val AUTO_PAUSE_SECONDS = 30.0
    }
}
