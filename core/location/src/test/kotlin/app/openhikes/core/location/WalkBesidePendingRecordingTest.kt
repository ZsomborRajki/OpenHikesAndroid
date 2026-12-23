package app.openhikes.core.location

import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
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

/**
 * A recording outranks following a trail from the tap on Record, not only once it shows: no walk
 * begins beside one whose start is still under way.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class WalkBesidePendingRecordingTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val clock = TestClock()
    private val trail = PausedWalkFixture(clock).hike
    private val recordings = LocalFakeHikeRepository()
    private val draft = CompletableDeferred<Unit>().also { recordings.createDraftGate = it }

    @Test
    fun startHikeWhileTheRecordingStartsBeginsNoWalk() = runTest {
        val app = launchWithAPendingRecording()

        assertThat(app.walk.startByHand(trail.id)).isFalse()

        draft.complete(Unit)
        runCurrent()
        assertThat(app.recording.state.value.isRunning).isTrue()
        assertThat(app.walk.sessionState.value.isWalkActive).isFalse()
        app.end()
    }

    @Test
    fun reachingTheArmedTrailWhileTheRecordingStartsConfirmsNoArrival() = runTest {
        val app = launchWithAPendingRecording()

        assertThat(app.walk.confirmArrival(trail)).isEqualTo(TrailArrivalStart.NOT_STARTED)

        draft.complete(Unit)
        runCurrent()
        assertThat(app.recording.state.value.isRunning).isTrue()
        assertThat(app.walk.sessionState.value.isConfirmingArrival).isFalse()
        app.end()
    }

    @Test
    fun onceTheRecordingCameToNothingTheTrailCanBeStarted() = runTest {
        recordings.failingDraftClaims = 1
        val app = launchWithAPendingRecording()
        draft.complete(Unit)
        runCurrent()
        assertThat(app.recording.state.value.isActive).isFalse()

        assertThat(app.walk.startByHand(trail.id)).isTrue()
        assertThat(app.isFollowing).isTrue()
        app.end()
    }

    /** Record, then straight Back while the recording's draft is being made. */
    private suspend fun TestScope.launchWithAPendingRecording(): HikeReminderLaunch {
        val app = HikeReminderLaunch(
            dispatcher = StandardTestDispatcher(testScheduler),
            journalDir = tempFolder.newFolder(),
            clock = clock,
            library = DefaultTrailWalkControllerTest.WalkTestHikeRepository(listOf(trail)),
            recordings = recordings
        )
        app.openShell()
        val screen = launch { app.recording.start() }
        runCurrent()
        screen.cancel()
        runCurrent()
        return app
    }
}
