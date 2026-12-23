package app.openhikes.core.location

import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.model.EmptySessionDiscardResult
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RecordingFailure
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingPoint
import app.openhikes.core.model.RecordingSeed
import app.openhikes.core.model.TrackJournalSession
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.time.Duration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A start is carried through once asked for, though the hiker goes straight Back: closing the
 * recording screen ends the coroutine that asked, and nothing else.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RecordingStartScreenClosedTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var journalDir: File
    private val clock = TestClock()
    private var openHandle: (File) -> TrackJournalHandle = ::FileTrackJournalHandle

    @Before
    fun setUp() {
        journalDir = tempFolder.newFolder("journal")
    }

    @Test
    fun aStartRunsThoughTheScreenClosedWhileItsDraftWasBeingMade() = recording {
        startAndCloseTheScreen { controller.start() }

        assertThatItRecords()
    }

    @Test
    fun aStartLetThroughByThePermissionAnswerRunsThoughTheScreenClosed() = recording {
        startAndCloseTheScreen { controller.onPermissionResult(grantedFine = true) }

        assertThatItRecords()
    }

    @Test
    fun aStartThatFailsAfterTheScreenClosedLeavesNothingForTheNextOneToResume() = recording {
        hikeRepository.failingDraftClaims = 1
        startAndCloseTheScreen { controller.start() }

        assertThat(controller.state.value.phase).isEqualTo(RecordingPhase.FAILED)
        assertThat(controller.state.value.failure).isInstanceOf(RecordingFailure.Save::class.java)
        assertThatNothingIsLeft()

        clock.advanceBy(Duration.ofMinutes(2))
        controller.start()
        assertThat(controller.state.value.phase).isEqualTo(RecordingPhase.WAITING_FOR_FIX)
        assertThat(controller.state.value.sessionStartedAtEpochMillis).isEqualTo(clock.now().toEpochMilli())
    }

    @Test
    fun aDiscardThatArrivesDuringTheStartEndsIt() = recording {
        val draft = holdDraft()
        val screen = testScope.launch { controller.start() }
        testScope.runCurrent()
        screen.cancel()
        val discard = testScope.launch { controller.discard() }
        testScope.runCurrent()
        assertThat(discard.isCompleted).isFalse()

        draft.complete(Unit)
        testScope.runCurrent()

        assertThat(discard.isCompleted).isTrue()
        assertThat(controller.state.value.phase).isEqualTo(RecordingPhase.IDLE)
        assertThat(locationFeed.activeProfile.value).isNull()
        assertThat(serviceBridge.isRunning).isFalse()
        assertThatNothingIsLeft()
    }

    /** What the tile and the map's Stop do: ask what a stop comes to, then end that very recording. */
    @Test
    fun aStopThatArrivesDuringTheStartEndsTheRecordingThatComesOfIt() = recording {
        val draft = holdDraft()
        val screen = testScope.launch { controller.start() }
        testScope.runCurrent()
        screen.cancel()
        val stop = testScope.async {
            controller.settledStopDecision()?.let { controller.discardSessionIfEmpty(it.sessionId) }
        }
        testScope.runCurrent()
        assertThat(stop.isCompleted).isFalse()

        draft.complete(Unit)
        testScope.runCurrent()

        assertThat(stop.getCompleted()).isEqualTo(EmptySessionDiscardResult.Discarded)
        assertThat(controller.state.value.phase).isEqualTo(RecordingPhase.IDLE)
        assertThat(locationFeed.activeProfile.value).isNull()
        assertThat(serviceBridge.isRunning).isFalse()
        assertThatNothingIsLeft()
    }

    @Test
    fun aSaveAskedForDuringTheStartIsAnsweredByTheRecordingThatComesOfIt() = recording {
        val draft = holdDraft()
        val screen = testScope.launch { controller.start() }
        testScope.runCurrent()
        screen.cancel()
        val stop = testScope.async { controller.stop(customName = "Ridge") }
        testScope.runCurrent()
        assertThat(stop.isCompleted).isFalse()

        draft.complete(Unit)
        testScope.runCurrent()

        // Nothing walked yet makes no hike, and the stop says so rather than find no recording.
        assertThat(stop.getCompleted().isFailure).isTrue()
        assertThat(controller.state.value.failure).isEqualTo(RecordingFailure.TooShort)
        assertThat(controller.state.value.sessionId).isNotNull()
        assertThat(locationFeed.activeProfile.value).isNull()
    }

    @Test
    fun aSecondStartWhileTheFirstIsUnderWayAddsNoRecording() = recording {
        val draft = holdDraft()
        val closed = testScope.launch { controller.start() }
        testScope.runCurrent()
        closed.cancel()
        clock.advanceBy(Duration.ofSeconds(5))
        val reopened = testScope.launch { controller.start() }
        testScope.runCurrent()
        val firstStartedAt = clock.now().minusSeconds(5).toEpochMilli()

        draft.complete(Unit)
        testScope.runCurrent()

        assertThat(reopened.isCompleted).isTrue()
        assertThat(serviceBridge.ensureStartedCount).isEqualTo(1)
        assertThat(controller.state.value.sessionStartedAtEpochMillis).isEqualTo(firstStartedAt)
        assertThatItRecords()
    }

    @Test
    fun anUnforeseenFailureReachesTheCallerThatWaits() = recording {
        val unforeseen = UnsupportedOperationException("No such file system")
        openHandle = { throw unforeseen }

        val heard = runCatching { controller.start() }.exceptionOrNull()

        assertThat(heard).isInstanceOf(UnsupportedOperationException::class.java)
        assertThat(heard).hasMessageThat().isEqualTo(unforeseen.message)
        assertThatNothingIsLeft()
    }

    /** The test fails on any exception that nothing catches, as the app would crash on it. */
    @Test
    fun anUnforeseenFailureWithNobodyWaitingEndsOnlyThatStart() = recording {
        lateinit var screen: Job
        openHandle = {
            screen.cancel()
            throw UnsupportedOperationException("No such file system")
        }
        screen = testScope.launch { controller.start() }
        testScope.runCurrent()

        assertThat(screen.isCancelled).isTrue()
        assertThat(controller.state.value.phase).isEqualTo(RecordingPhase.FAILED)
        assertThat(controller.state.value.failure).isEqualTo(RecordingFailure.StartRefused)
        assertThat(engineScopeIsActive()).isTrue()
        assertThatNothingIsLeft()

        openHandle = ::FileTrackJournalHandle
        controller.start()
        assertThatItRecords()
    }

    @Test
    fun aDraftThatFailsInAnUnforeseenWayLeavesNoOpenJournal() = recording {
        val draft = holdDraft()
        val screen = testScope.launch { controller.start() }
        testScope.runCurrent()
        screen.cancel()
        draft.completeExceptionally(UnsupportedOperationException("No such table"))
        testScope.runCurrent()

        assertThat(controller.state.value.phase).isEqualTo(RecordingPhase.FAILED)
        assertThatNothingIsLeft()
    }

    /** Its session shows a moment before Android is asked for the service and for fixes. */
    @Test
    fun aRecordingThatShowsAlreadyButNeverRanIsTakenBack() = recording {
        val unforeseen = UnsupportedOperationException("No such service")
        val breakages = listOf<() -> Unit>(
            { serviceBridge.nextEnsureStartedError = unforeseen },
            { locationFeed.startRegistrationResult = { throw unforeseen } }
        )
        for (breakIt in breakages) {
            breakIt()
            startAndCloseTheScreen { controller.start() }

            assertThat(controller.state.value.isStartLost).isTrue()
            assertThat(controller.state.value.failure).isEqualTo(RecordingFailure.StartRefused)
            assertThat(serviceBridge.isRunning).isFalse()
            assertThat(engineScopeIsActive()).isTrue()
            assertThatNothingIsLeft()
        }
    }

    @Test
    fun aTakeOverThatShowsAlreadyButNeverRanKeepsTheGroundPaused() = recording {
        val begunAt = clock.now().toEpochMilli() - 60_000L
        val walked = RecordingPoint(
            latitude = 47.7184,
            longitude = 12.8317,
            timestampEpochMillis = begunAt,
            horizontalAccuracyMeters = RecordingSeed.CARRIED_ACCURACY_METERS
        )
        locationFeed.startRegistrationResult = { throw UnsupportedOperationException("No such provider") }
        startAndCloseTheScreen { controller.start(RecordingSeed(begunAt, listOf(walked))) }

        val kept = controller.state.value
        assertThat(kept.phase).isEqualTo(RecordingPhase.PAUSED)
        assertThat(kept.failure).isEqualTo(RecordingFailure.TakeOverRefused)
        assertThat(serviceBridge.isRunning).isFalse()
        val stored = checkNotNull(storedSession())
        assertThat(stored.points).containsExactly(walked)
        // So a later launch asks, and does not go on by itself.
        assertThat(stored.metadata.goesOnByItself(clock.now().toEpochMilli())).isFalse()
    }

    private class Launch(val testScope: TestScope, private val engine: RecordingEngineLaunch) {
        val controller = engine.controller
        val hikeRepository = engine.hikeRepository
        val serviceBridge = engine.serviceBridge
        val locationFeed = engine.locationFeed
        private val journal = engine.journal

        fun engineScopeIsActive(): Boolean = engine.scope.isActive

        suspend fun storedSession(): TrackJournalSession? = journal.loadSession()

        /** Holds a start between the journal it has written and the session it has yet to publish. */
        fun holdDraft() = CompletableDeferred<Unit>().also { hikeRepository.createDraftGate = it }

        suspend fun startAndCloseTheScreen(start: suspend () -> Unit) {
            val draft = holdDraft()
            val screen = testScope.launch { start() }
            testScope.runCurrent()
            assertThat(journal.openSession()).isNotNull()
            assertThat(controller.state.value.phase).isEqualTo(RecordingPhase.IDLE)

            screen.cancel()
            testScope.runCurrent()
            assertThat(screen.isCompleted).isTrue()

            draft.complete(Unit)
            testScope.runCurrent()
        }

        suspend fun assertThatItRecords() {
            val started = controller.state.value
            assertThat(started.phase).isEqualTo(RecordingPhase.WAITING_FOR_FIX)
            assertThat(started.isRunning).isTrue()
            assertThat(serviceBridge.isRunning).isTrue()
            assertThat(locationFeed.activeProfile.value).isNotNull()
            val sessionId = checkNotNull(started.sessionId)
            assertThat(checkNotNull(journal.openSession()).sessionId).isEqualTo(sessionId)
            assertThat(hikeRepository.getHike(HikeId(sessionId))?.isRecording).isTrue()

            engine.emitFix(47.71842)
            testScope.runCurrent()
            assertThat(controller.state.value.phase).isEqualTo(RecordingPhase.RECORDING)
            assertThat(checkNotNull(journal.loadSession()).points).hasSize(1)
        }

        suspend fun assertThatNothingIsLeft() {
            assertThat(controller.state.value.sessionId).isNull()
            assertThat(controller.hasUnsettledRecording()).isFalse()
            assertThat(journal.loadSession()).isNull()
            assertThat(hikeRepository.drafts).isEmpty()
        }
    }

    private fun recording(body: suspend Launch.() -> Unit) = runTest {
        val engine = launchRecordingEngine(
            dispatcher = StandardTestDispatcher(testScheduler),
            journalDir = journalDir,
            libraryStorage = LibraryStorage.Durable,
            clock = clock,
            journalHandles = { file -> openHandle(file) }
        )
        try {
            Launch(this, engine).body()
        } finally {
            engine.end()
        }
    }
}
