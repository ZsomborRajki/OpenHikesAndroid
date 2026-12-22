package app.openhikes.core.location

import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.model.QuickSettingsToggleOutcome
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.WeatherAlertSession
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * [HikeWeatherSync] over the real recording engine and its journal, with no screen: the stops that
 * need none, and a recording brought back after Android ended the process.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class HikeWeatherSyncEngineTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val clock = TestClock(Instant.ofEpochMilli(1_750_000_000_000L))
    private val journalDir: File by lazy { tempFolder.newFolder() }
    private val weather = LocalFakeWeatherRepository()

    /** The tile, and a paired watch through `WatchRecordingMirror`, stop a recording this way. */
    @Test
    fun aStopFromTheTileOrTheWatchEndsTheSession() = runTest {
        val process = launchProcess()
        try {
            process.walkWithAPause()
            assertThat(weather.isPinned).isTrue()
            assertThat(weather.sessions).containsExactly(WeatherAlertSession.Recording)
            assertThat(weather.moves).hasSize(6)

            val outcome = process.outsideStops().stopActiveRecording(process.controller.state.value.sessionId)

            assertThat(outcome).isInstanceOf(QuickSettingsToggleOutcome.StoppedSaved::class.java)
            assertHikeOver()
        } finally {
            process.end()
        }
    }

    @Test
    fun aStopThatCouldNotSaveEndsTheSession() = runTest {
        val process = launchProcess()
        try {
            process.walkWithAPause()
            process.hikeRepository.nextFinalizeFailure = IOException("Disk full")

            process.outsideStops().stopActiveRecording()

            assertThat(process.controller.state.value.phase).isEqualTo(RecordingPhase.FAILED)
            assertHikeOver()
        } finally {
            process.end()
        }
    }

    @Test
    fun aRecordingBroughtBackAfterTheProcessWasKilledIsFollowedAgain() = runTest {
        val killed = launchProcess()
        killed.walkWithAPause()
        val leftAt = checkNotNull(killed.controller.trace.value.lastCoordinate)
        killed.controller.flushJournal()
        killed.end()
        weather.pins.clear()
        weather.moves.clear()
        weather.sessions.clear()

        val relaunched = launchProcess()
        try {
            assertThat(weather.pins).isEmpty()
            relaunched.controller.recoverOpenSession()

            assertThat(weather.pins).containsExactly(leftAt)
            assertThat(weather.sessions).containsExactly(WeatherAlertSession.Recording)
            relaunched.emitFix(47.72300)
            assertThat(weather.moves.map { it.latitude }).containsExactly(47.72300)
        } finally {
            relaunched.end()
        }
    }

    private fun assertHikeOver() {
        assertThat(weather.isPinned).isFalse()
        assertThat(weather.sessions)
            .containsExactly(WeatherAlertSession.Recording, WeatherAlertSession.Browsing)
            .inOrder()
    }

    private fun TestScope.launchProcess(): RecordingEngineLaunch {
        val process = launchRecordingEngine(
            dispatcher = UnconfinedTestDispatcher(testScheduler),
            journalDir = journalDir,
            libraryStorage = LibraryStorage.Durable,
            clock = clock
        )
        HikeWeatherSync(
            recordingController = process.controller,
            trailWalkController = SyncWalkStub(),
            locationFeed = process.locationFeed,
            weatherRepository = weather,
            launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
            applicationScope = process.scope
        ).start()
        return process
    }

    private fun RecordingEngineLaunch.outsideStops(): QuickSettingsRecordingCoordinator {
        val snapshotStore = SyncWidgetStore()
        return QuickSettingsRecordingCoordinator(
            recordingController = controller,
            trailWalkController = SyncWalkStub(),
            launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
            snapshotStore = snapshotStore,
            updateDispatcher = SyncWidgetDispatcher(snapshotStore)
        )
    }
}
