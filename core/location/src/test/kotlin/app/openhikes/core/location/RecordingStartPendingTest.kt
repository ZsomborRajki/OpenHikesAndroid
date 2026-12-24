package app.openhikes.core.location

import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.model.RecordingFailure
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.File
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
 * [DefaultRecordingController.isStartPending] is up from the moment a start is asked for, and down once it
 * has come to anything at all: left up, no trail could ever be followed again.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RecordingStartPendingTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private var openHandle: (File) -> TrackJournalHandle = ::FileTrackJournalHandle

    @Test
    fun aStartIsPendingFromTheTapUntilItsRecordingShows() = runTest {
        val engine = launchEngine()
        val draft = CompletableDeferred<Unit>().also { engine.hikeRepository.createDraftGate = it }

        val screen = launch { engine.controller.start() }
        testScheduler.advanceUntilIdle()
        assertThat(engine.controller.state.value.phase).isEqualTo(RecordingPhase.IDLE)
        assertThat(engine.controller.isStartPending).isTrue()

        // Closing the screen does not call the start off.
        screen.cancel()
        runCurrent()
        assertThat(engine.controller.isStartPending).isTrue()

        draft.complete(Unit)
        runCurrent()
        assertThat(engine.controller.state.value.isRunning).isTrue()
        assertThat(engine.controller.isStartPending).isFalse()
        engine.end()
    }

    @Test
    fun aStartThatWaitsForTheRecorderIsPendingToo() = runTest {
        val engine = launchEngine()
        val firstDraft = CompletableDeferred<Unit>().also { engine.hikeRepository.createDraftGate = it }
        engine.hikeRepository.failingDraftClaims = 1

        launch { engine.controller.start() }
        launch { engine.controller.start() }
        runCurrent()
        val secondDraft = CompletableDeferred<Unit>()
        engine.hikeRepository.createDraftGate = secondDraft
        firstDraft.complete(Unit)
        runCurrent()
        assertThat(engine.controller.isStartPending).isTrue()

        secondDraft.complete(Unit)
        runCurrent()
        assertThat(engine.controller.state.value.isRunning).isTrue()
        assertThat(engine.controller.isStartPending).isFalse()
        engine.end()
    }

    @Test
    fun howeverAStartEndsItIsNoLongerPending() = runTest {
        val unforeseen = UnsupportedOperationException("No such file system")
        val endings = mapOf<String, suspend RecordingEngineLaunch.() -> Unit>(
            "it runs" to { controller.start() },
            "location was allowed" to { controller.onPermissionResult(grantedFine = true) },
            "location was refused" to {
                locationFeed.setPermission(LocationPermissionStatus.DENIED)
                controller.onPermissionResult(grantedFine = false)
                assertThat(controller.state.value.failure).isEqualTo(RecordingFailure.LocationDenied)
            },
            "location is not allowed" to {
                locationFeed.setPermission(LocationPermissionStatus.DENIED)
                controller.start()
                assertThat(controller.state.value.failure).isEqualTo(RecordingFailure.LocationDenied)
            },
            "Android refused the service" to {
                serviceBridge.nextEnsureStartedError = IllegalStateException("Not allowed in the background")
                controller.start()
                assertThat(controller.state.value.failure).isEqualTo(RecordingFailure.StartRefused)
            },
            "the draft could not be made" to {
                hikeRepository.failingDraftClaims = 1
                controller.start()
                assertThat(controller.state.value.failure).isInstanceOf(RecordingFailure.Save::class.java)
            },
            "a recording is under way already" to {
                controller.start()
                controller.start()
            },
            "something unforeseen" to {
                openHandle = { throw unforeseen }
                assertThat(runCatching { controller.start() }.isFailure).isTrue()
            },
            "the process is ending" to {
                end()
                assertThat(runCatching { controller.start() }.isFailure).isTrue()
            }
        )
        for ((ending, start) in endings) {
            openHandle = ::FileTrackJournalHandle
            val engine = launchEngine()
            engine.start()
            runCurrent()
            assertWithMessage(ending).that(engine.controller.isStartPending).isFalse()
            engine.end()
        }
    }

    private fun TestScope.launchEngine() = launchRecordingEngine(
        dispatcher = StandardTestDispatcher(testScheduler),
        journalDir = tempFolder.newFolder(),
        libraryStorage = LibraryStorage.Durable,
        clock = TestClock(),
        journalHandles = { file -> openHandle(file) }
    )
}
