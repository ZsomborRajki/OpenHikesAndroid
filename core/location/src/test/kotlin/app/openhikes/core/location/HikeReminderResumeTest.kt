package app.openhikes.core.location

import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeReminderKind
import app.openhikes.core.model.LiveUpdateActionTarget
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.time.Duration
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** *Resume* on a reminder that outlived the process that posted it. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HikeReminderResumeTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val clock = TestClock()
    private val recordings = LocalFakeHikeRepository()
    private lateinit var journalDir: File

    @Before
    fun setUp() {
        journalDir = tempFolder.newFolder()
    }

    @Test
    fun anOpenRecordingThatTheNewProcessHasNotRecoveredGoesOn() = runTest {
        val reminded = pausedRecordingOfAClosedApp()

        inNewProcess { app ->
            assertThat(app.recording.state.value.phase).isEqualTo(RecordingPhase.IDLE)

            assertThat(app.handler.resume(reminded)).isEqualTo(HikeReminderLanding.Recording)

            assertThat(app.recording.state.value.sessionId).isEqualTo(reminded.sessionId)
            assertThat(app.recording.state.value.isRunning).isTrue()
            assertThat(app.withdrawnReminders()).contains(HikeReminderKind.RESUME_RECORDING)
        }
    }

    @Test
    fun aPausedWalkThatTheNewProcessHasNotRestoredGoesOn() = runTest {
        val walk = PausedWalkFixture(clock)

        inNewProcess(walk) { app ->
            assertThat(app.walk.sessionState.value.isWalkActive).isFalse()

            assertThat(app.handler.resume(walk.target)).isEqualTo(HikeReminderLanding.Hike(walk.hike.id))

            assertThat(app.walk.sessionState.value.walkedHikeId).isEqualTo(walk.hike.id)
            assertThat(app.walk.sessionState.value.phase).isEqualTo(TrailWalkPhase.FOLLOWING)
            assertThat(app.withdrawnReminders()).contains(HikeReminderKind.RESUME_WALK)
        }
    }

    @Test
    fun aSecondTapShowsTheSameRecording() = runTest {
        val reminded = pausedRecordingOfAClosedApp()

        inNewProcess { app ->
            app.handler.resume(reminded)

            assertThat(app.handler.resume(reminded)).isEqualTo(HikeReminderLanding.Recording)

            assertThat(app.recording.state.value.sessionId).isEqualTo(reminded.sessionId)
            assertThat(app.recording.state.value.isRunning).isTrue()
        }
    }

    @Test
    fun aRecordingThatCannotGoOnIsShownWithTheReason() = runTest {
        val reminded = pausedRecordingOfAClosedApp()

        inNewProcess { app ->
            app.engine.locationFeed.setPermission(LocationPermissionStatus.DENIED)

            assertThat(app.handler.resume(reminded)).isEqualTo(HikeReminderLanding.Recording)

            assertThat(app.recording.state.value.sessionId).isEqualTo(reminded.sessionId)
            assertThat(app.recording.state.value.isCapturingFixes).isFalse()
            assertThat(app.recording.state.value.failure).isNotNull()
        }
    }

    @Test
    fun aRecordingSavedInTheMeantimeOpensAsTheHikeItBecame() = runTest {
        val reminded = inNewProcess { app ->
            app.startRecording().also { app.recording.stop() }
        }

        inNewProcess { app ->
            assertThat(app.handler.resume(reminded))
                .isEqualTo(HikeReminderLanding.Hike(HikeId(reminded.sessionId)))

            assertThat(app.recording.state.value.phase).isEqualTo(RecordingPhase.IDLE)
            assertThat(recordings.hikes.first().map { it.id }).containsExactly(HikeId(reminded.sessionId))
        }
    }

    @Test
    fun anotherPausedRecordingStaysPaused() = runTest {
        val reminded = inNewProcess { app ->
            app.startRecording().also { app.recording.stop() }
        }
        val other = pausedRecordingOfAClosedApp()

        inNewProcess { app ->
            assertThat(app.handler.resume(reminded))
                .isEqualTo(HikeReminderLanding.Hike(HikeId(reminded.sessionId)))

            assertThat(app.recording.state.value.sessionId).isEqualTo(other.sessionId)
            assertThat(app.recording.state.value.phase).isEqualTo(RecordingPhase.PAUSED)
        }
    }

    @Test
    fun aStoppedRecordingWaitingForTheLibraryIsShownAsKept() = runTest {
        val reminded = inNewProcess(libraryStorage = TEMPORARY_LIBRARY) { app ->
            app.startRecording().also { app.recording.stop() }
        }

        inNewProcess(libraryStorage = TEMPORARY_LIBRARY) { app ->
            assertThat(app.handler.resume(reminded)).isEqualTo(HikeReminderLanding.Recording)

            assertThat(app.recording.state.value.keptRecording?.sessionId).isEqualTo(reminded.sessionId)
            assertThat(app.recording.state.value.phase).isEqualTo(RecordingPhase.IDLE)
        }
    }

    @Test
    fun anotherWalkOnTheSameTrailStaysPaused() = runTest {
        val walk = PausedWalkFixture(clock)
        val earlier = walk.target.copy(walkId = "an-earlier-walk")

        inNewProcess(walk) { app ->
            assertThat(app.handler.resume(earlier)).isEqualTo(HikeReminderLanding.Hike(walk.hike.id))

            assertThat(app.walk.sessionState.value.phase).isEqualTo(TrailWalkPhase.PAUSED)
            assertThat(app.withdrawnReminders()).doesNotContain(HikeReminderKind.RESUME_WALK)
        }
    }

    @Test
    fun aWalkBesideAPausedRecordingLeavesBothPaused() = runTest {
        val recording = pausedRecordingOfAClosedApp()
        val walk = PausedWalkFixture(clock)

        inNewProcess(walk) { app ->
            assertThat(app.handler.resume(walk.target)).isEqualTo(HikeReminderLanding.Hike(walk.hike.id))

            assertThat(app.recording.state.value.sessionId).isEqualTo(recording.sessionId)
            assertThat(app.recording.state.value.phase).isEqualTo(RecordingPhase.PAUSED)
            assertThat(app.walk.sessionState.value.phase).isEqualTo(TrailWalkPhase.PAUSED)
            assertThat(app.withdrawnReminders()).doesNotContain(HikeReminderKind.RESUME_WALK)
        }
    }

    @Test
    fun aWalkThatIsOverTakesItsReminderAlong() = runTest {
        val walk = PausedWalkFixture(clock)

        inNewProcess { app ->
            assertThat(app.handler.resume(walk.target)).isEqualTo(HikeReminderLanding.Hike(walk.hike.id))

            assertThat(app.walk.sessionState.value.isWalkActive).isFalse()
            assertThat(app.withdrawnReminders()).contains(HikeReminderKind.RESUME_WALK)
        }
    }

    /** The stand-in lacks every hike, so the walk is not over and its page would say the hike is gone. */
    @Test
    fun aWalkOnALaunchThatCannotOpenTheLibraryIsNotCalledOver() = runTest {
        val walk = PausedWalkFixture(clock)

        inNewProcess(libraryStorage = TEMPORARY_LIBRARY) { app ->
            assertThat(app.handler.resume(walk.target)).isNull()

            assertThat(app.withdrawnReminders()).doesNotContain(HikeReminderKind.RESUME_WALK)
        }
    }

    /** A recording paused by a process that Android has closed since. */
    private suspend fun TestScope.pausedRecordingOfAClosedApp(): LiveUpdateActionTarget.Recording =
        inNewProcess { app -> app.startRecording().also { app.recording.pause() } }

    private suspend fun <T> TestScope.inNewProcess(
        walk: PausedWalkFixture? = null,
        libraryStorage: LibraryStorage = LibraryStorage.Durable,
        block: suspend (HikeReminderLaunch) -> T
    ): T {
        clock.advanceBy(Duration.ofMinutes(1))
        val dispatcher: CoroutineDispatcher = UnconfinedTestDispatcher(testScheduler)
        val app = if (walk == null) {
            HikeReminderLaunch(dispatcher, journalDir, clock, recordings = recordings, libraryStorage = libraryStorage)
        } else {
            HikeReminderLaunch(dispatcher, journalDir, clock, walk.library, recordings, libraryStorage)
        }
        return try {
            block(app)
        } finally {
            app.end()
        }
    }
}
