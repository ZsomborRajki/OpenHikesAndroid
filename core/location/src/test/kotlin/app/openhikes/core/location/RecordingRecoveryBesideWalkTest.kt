package app.openhikes.core.location

import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.LibraryStorageState
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The recorder settles what an earlier process left on many occasions, and shares its service and
 * location with the followed trail: whatever it finds, a walk under way keeps both.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RecordingRecoveryBesideWalkTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val clock = TestClock()

    @Test
    fun aWalkUnderWayBeforeTheFirstRecoveryStaysFollowed() = runTest {
        val app = launchFollowingAWalk()

        app.openShell()

        assertThat(app.isFollowing).isTrue()
        app.end()
    }

    @Test
    fun everyLaterCallerLeavesTheWalkFollowed() = runTest {
        val app = launchFollowingAWalk()
        app.openShell()

        val callers = mapOf<String, suspend () -> Unit>(
            "the tile" to { app.coordinator.toggleRecording() },
            "a launcher shortcut's Start" to { app.coordinator.foregroundStartHandoff() },
            "the recording screen" to { app.recording.recoverOpenSession() }
        )
        for ((name, call) in callers) {
            call()
            assertWithMessage(name).that(app.isFollowing).isTrue()
        }
        app.end()
    }

    /** *Try again* on a kept hike runs the recovery again, and keeps the hike once more. */
    @Test
    fun aKeptHikeTriedAgainLeavesTheWalkFollowed() = runTest {
        val journalDir = tempFolder.newFolder()
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val earlier = HikeReminderLaunch(dispatcher, journalDir, clock, libraryStorage = TEMPORARY_LIBRARY)
        earlier.startRecording()
        earlier.recording.stop()
        earlier.end()
        val walk = PausedWalkFixture(clock)
        val app = HikeReminderLaunch(dispatcher, journalDir, clock, walk.library, libraryStorage = TEMPORARY_LIBRARY)
        app.openShell()
        assertThat(app.recording.state.value.keptRecording).isNotNull()
        app.walk.resume()
        assertThat(app.isFollowing).isTrue()

        app.recording.recoverOpenSession()

        assertThat(app.recording.state.value.keptRecording).isNotNull()
        assertThat(app.isFollowing).isTrue()
        app.end()
    }

    /** A save whose files could not be deleted is cleared away by the next tap, which is a whole recovery. */
    @Test
    fun aSavedRecordingStillOnDiskIsClearedAwayAndLeavesTheWalkFollowed() = runTest {
        val app = launchFollowingAWalk()
        app.openShell()
        val files = listOf(app.engine.journal.journalFile, app.engine.journal.metadataFile)
        val leftOver = TrackJournal(
            checkNotNull(files.first().parentFile),
            app.engine.hikeClock,
            UnconfinedTestDispatcher(testScheduler)
        )
        leftOver.start(sessionId = "saved", startedAtEpochMillis = clock.now().toEpochMilli())
        leftOver.close()
        leftOver.markSaved("saved")
        assertThat(files.all { it.exists() }).isTrue()

        app.coordinator.toggleRecording()

        assertThat(files.any { it.exists() }).isFalse()
        assertThat(app.isFollowing).isTrue()
        app.end()
    }

    /** The screen that asked can be rotated away halfway; everyone else waits for the recovery to end. */
    @Test
    fun aRecoveryWhoseCallerIsGoneIsCarriedThrough() = runTest {
        val journalDir = tempFolder.newFolder()
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val earlier = HikeReminderLaunch(dispatcher, journalDir, clock)
        val interrupted = earlier.startRecording()
        earlier.recording.pause()
        earlier.end()
        val storage = CompletableDeferred<Unit>()
        var opened = 0
        val slowOnceUnderWay = LibraryStorage {
            opened += 1
            if (opened > 1) storage.await()
            LibraryStorageState.DURABLE
        }
        val app = HikeReminderLaunch(dispatcher, journalDir, clock, libraryStorage = slowOnceUnderWay)

        val screen = launch(dispatcher) { app.recording.recoverOpenSession() }
        assertThat(app.recording.state.value.phase).isEqualTo(RecordingPhase.RECOVERING)
        screen.cancel()
        storage.complete(Unit)

        assertThat(app.recording.state.value.sessionId).isEqualTo(interrupted.sessionId)
        assertThat(app.recording.state.value.phase).isEqualTo(RecordingPhase.PAUSED)
        app.end()
    }

    private suspend fun TestScope.launchFollowingAWalk(): HikeReminderLaunch {
        val walk = PausedWalkFixture(clock)
        val app =
            HikeReminderLaunch(UnconfinedTestDispatcher(testScheduler), tempFolder.newFolder(), clock, walk.library)
        app.walk.restoreAtLaunch()
        app.walk.resume()
        assertThat(app.isFollowing).isTrue()
        return app
    }
}
