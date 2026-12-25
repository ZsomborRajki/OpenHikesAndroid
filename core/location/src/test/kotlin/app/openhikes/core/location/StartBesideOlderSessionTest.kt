package app.openhikes.core.location

import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.LibraryStorageState
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RecordingFailure
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingRecoveryState
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.File
import java.time.Duration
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

/**
 * A start that something unforeseen breaks off takes back the session it opened itself
 * ([RecordingStartScreenClosedTest]), and no other: an older one holds a hike, with its photos.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class StartBesideOlderSessionTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val clock = TestClock()
    private val library = LocalFakeHikeRepository()
    private val unforeseen = UnsupportedOperationException("No such service")

    /** The process ends within the time a recording goes on by itself, and Record is tapped before the shell looks. */
    @Test
    fun aRecordingBroughtBackByAStartThatBreaksOffKeepsItsJournalDraftAndPhotos() = runTest {
        val breakages = mapOf<String, RecordingEngineLaunch.() -> Unit>(
            "service" to { serviceBridge.nextEnsureStartedError = unforeseen },
            "location" to { locationFeed.startRegistrationResult = { throw unforeseen } }
        )
        for ((what, breakIt) in breakages) {
            for (hasPoint in listOf(false, true)) {
                val case = "$what, with a point: $hasPoint"
                val folder = tempFolder.newFolder()
                val sessionId = recordWithAPhotoUntilTheProcessEnds(folder, hasPoint)
                clock.advanceBy(Duration.ofMinutes(2))

                val next = launchEngine(folder)
                next.breakIt()
                assertWithMessage(case).that(runCatching { next.controller.start() }.exceptionOrNull())
                    .isInstanceOf(UnsupportedOperationException::class.java)
                runCurrent()

                val failed = next.controller.state.value
                assertWithMessage(case).that(failed.phase).isEqualTo(RecordingPhase.FAILED)
                assertWithMessage(case).that(failed.failure).isEqualTo(RecordingFailure.LocationUnavailable)
                assertWithMessage(case).that(failed.recoveryState).isEqualTo(RecordingRecoveryState.Absent)
                assertWithMessage(case).that(failed.sessionId).isEqualTo(sessionId)
                next.assertThatItIsKept(sessionId, case)
                next.end()

                val later = launchEngine(folder)
                later.controller.recoverOpenSession(automaticallyResume = true)
                assertWithMessage(case).that(later.controller.state.value.isRunning).isTrue()
                assertWithMessage(case).that(later.controller.state.value.sessionId).isEqualTo(sessionId)
                later.controller.discard()
                later.end()
            }
        }
    }

    /** It broke off as it went on, and so looks as one just started does until Android has taken it. */
    @Test
    fun aRecordingThereBeforeTheStartIsKeptThoughThisProcessBeganIt() = runTest {
        var storageAnswers = true
        val engine = launchEngine(tempFolder.newFolder()) {
            if (storageAnswers) LibraryStorageState.DURABLE else throw unforeseen
        }
        val sessionId = engine.startWithAPhoto()
        engine.controller.pause()
        engine.locationFeed.startRegistrationResult = { throw unforeseen }
        assertThat(runCatching { engine.controller.resume() }.isFailure).isTrue()
        assertThat(engine.controller.state.value.isCapturingFixes).isTrue()
        assertThat(engine.controller.state.value.isLocationConfirmed).isFalse()

        storageAnswers = false
        assertThat(runCatching { engine.controller.start() }.isFailure).isTrue()
        runCurrent()

        assertThat(engine.controller.state.value.sessionId).isEqualTo(sessionId)
        engine.assertThatItIsKept(sessionId, "started by this process")
        engine.end()
    }

    private suspend fun TestScope.recordWithAPhotoUntilTheProcessEnds(folder: File, hasPoint: Boolean): String {
        val engine = launchEngine(folder)
        val sessionId = engine.startWithAPhoto()
        if (hasPoint) {
            engine.emitFix(47.71842)
            runCurrent()
        }
        engine.end()
        return sessionId
    }

    private suspend fun RecordingEngineLaunch.startWithAPhoto(): String {
        controller.start()
        val sessionId = checkNotNull(controller.state.value.sessionId)
        library.addCameraPhoto(
            hikeId = HikeId(sessionId),
            rawBytes = byteArrayOf(1),
            capturedAtEpochMillis = clock.now().toEpochMilli(),
            coordinate = null,
            placeId = null,
            saveToSystemLibrary = false
        )
        return sessionId
    }

    private suspend fun RecordingEngineLaunch.assertThatItIsKept(sessionId: String, case: String) {
        assertWithMessage(case).that(journal.openSession()?.sessionId).isEqualTo(sessionId)
        val draft = library.getHike(HikeId(sessionId))
        assertWithMessage(case).that(draft?.isRecording).isTrue()
        assertWithMessage(case).that(draft?.photos).hasSize(1)
    }

    private fun TestScope.launchEngine(folder: File, storage: LibraryStorage = LibraryStorage.Durable) =
        launchRecordingEngine(
            dispatcher = StandardTestDispatcher(testScheduler),
            journalDir = folder,
            libraryStorage = storage,
            clock = clock,
            hikeRepository = library
        )
}
