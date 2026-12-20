package app.openhikes.core.location

import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RecordingFailure
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A journal the file system cannot answer for, a settled sidecar beside another recording's track,
 * and a Discard the disk refuses: none is taken as an empty or settled journal, so none sweeps a
 * draft and its photos, lets a Start replace the pair, or brings a discarded hike back.
 *
 * Each [launchRecordingEngine] is a process, as in [DefaultRecordingControllerKeptJournalTest].
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DefaultRecordingControllerJournalFaultTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun aJournalThatCannotBeLookedUpIsKeptWithItsDraftAndPhotoUntilItCanBe() = runTest {
        val journalDir = tempFolder.newFolder("unsearchable")
        val clock = TestClock()
        val library = LocalFakeHikeRepository()
        val sessionId = recordActiveWalkWithPhoto(journalDir, clock, library)
        val files = journalFilesMap(journalDir)

        assumeTrue(journalDir.setExecutable(false, false))
        try {
            // A process that may look inside anyway (root) cannot show the failure.
            assumeFalse(File(journalDir, TrackJournal.JOURNAL_FILE_NAME).exists())
            val blocked = launchRecordingEngine(dispatcher(), journalDir, LibraryStorage.Durable, clock, library)
            try {
                assertThat(blocked.controller.hasUnsettledRecording()).isTrue()
                blocked.controller.recoverOpenSession(automaticallyResume = true)
                assertThat(blocked.controller.state.value.keptRecording)
                    .isEqualTo(KeptRecording(sessionId = null, waitsFor = KeptRecordingWait.SAVE_RETRY))
                blocked.controller.start()
                assertThat(blocked.controller.state.value.phase).isEqualTo(RecordingPhase.IDLE)
                assertThat(blocked.serviceBridge.ensureStartedCount).isEqualTo(0)
                assertThat(library.getHike(HikeId(sessionId))?.photos).hasSize(1)
            } finally {
                blocked.end()
            }
        } finally {
            journalDir.setExecutable(true, false)
        }

        assertThat(journalFilesMap(journalDir)).isEqualTo(files)
        val recovered = launchRecordingEngine(dispatcher(), journalDir, LibraryStorage.Durable, clock, library)
        try {
            recovered.controller.recoverOpenSession(automaticallyResume = true)
            assertThat(recovered.controller.state.value.sessionId).isEqualTo(sessionId)
            assertThat(recovered.controller.state.value.isActive).isTrue()
        } finally {
            recovered.end()
        }
    }

    @Test
    fun aSettledSidecarBesideAnotherRecordingsTrackKeepsThatRecordingAndItsDraft() = runTest {
        val sourceDir = tempFolder.newFolder("foreign-source")
        val clock = TestClock()
        val library = LocalFakeHikeRepository()
        val sessionId = recordActiveWalkWithPhoto(sourceDir, clock, library)
        val track = File(sourceDir, TrackJournal.JOURNAL_FILE_NAME).readBytes()

        val settledFields = listOf(
            "\"savedAtEpochMillis\": 1",
            "\"discardedAtEpochMillis\": 1",
            "\"isStarting\": true"
        )
        for (settledField in settledFields) {
            val journalDir = tempFolder.newFolder()
            File(journalDir, TrackJournal.JOURNAL_FILE_NAME).writeBytes(track)
            writeMetadataJson(journalDir, "00000000-0000-0000-0000-000000000042", 1L, settledField)
            val files = journalFilesMap(journalDir)
            for (storage in listOf(TEMPORARY_LIBRARY, LibraryStorage.Durable)) {
                assertIncompleteJournalBlockedAcrossStarts(
                    journalDir = journalDir,
                    storage = storage,
                    clock = clock,
                    library = library,
                    sessionId = sessionId,
                    expectedFiles = files,
                    context = "$settledField / $storage"
                )
            }
        }
    }

    @Test
    fun aDiscardThatCannotDeleteTheTrackWaitsToBeFinishedAndNeverComesBack() = runTest {
        val journalDir = tempFolder.newFolder("failed-discard")
        val clock = TestClock()
        val library = LocalFakeHikeRepository()
        val first = launchRecordingEngine(
            dispatcher(),
            journalDir,
            LibraryStorage.Durable,
            clock,
            library,
            deleteJournalFile = { file -> file.name != TrackJournal.JOURNAL_FILE_NAME && file.delete() }
        )
        val sessionId = try {
            first.walkWithAPause()
            val activeId = checkNotNull(first.controller.state.value.sessionId)
            assertThat(first.controller.discardSession(activeId)).isFalse()
            first.controller.dismissFailure()
            val failed = first.controller.state.value
            assertThat(failed.phase).isEqualTo(RecordingPhase.FAILED)
            assertThat(failed.failure).isInstanceOf(RecordingFailure.Discard::class.java)
            assertThat(failed.sessionId).isEqualTo(activeId)
            first.controller.resume()
            assertThat(first.controller.state.value.phase).isEqualTo(RecordingPhase.FAILED)
            activeId
        } finally {
            first.end()
        }

        val relaunched = launchRecordingEngine(dispatcher(), journalDir, LibraryStorage.Durable, clock, library)
        try {
            assertThat(relaunched.controller.hasUnsettledRecording()).isFalse()
            relaunched.controller.recoverOpenSession(automaticallyResume = true)
            val state = relaunched.controller.state.value
            assertThat(state.sessionId).isNull()
            assertThat(state.keptRecording).isNull()
            assertThat(journalFilesMap(journalDir)).isEmpty()
            assertThat(library.getHike(HikeId(sessionId))).isNull()
            relaunched.controller.start()
            assertThat(relaunched.controller.state.value.isActive).isTrue()
        } finally {
            relaunched.end()
        }
    }

    @Test
    fun aDiscardThatCannotWriteAnythingStaysADiscardUntilItIsFinished() = runTest {
        val journalDir = tempFolder.newFolder("read-only-discard")
        val clock = TestClock()
        val library = LocalFakeHikeRepository()
        val launch = launchRecordingEngine(dispatcher(), journalDir, LibraryStorage.Durable, clock, library)
        try {
            launch.walkWithAPause()
            launch.controller.flushJournal()
            val sessionId = checkNotNull(launch.controller.state.value.sessionId)
            assumeTrue(journalDir.setWritable(false, false))
            try {
                // A process that may write anyway (root) cannot show the failure.
                assumeFalse(File(journalDir, "probe").createNewFileQuietly())
                assertThat(launch.controller.discardSession(sessionId)).isFalse()
                launch.controller.dismissFailure()
                launch.controller.resume()
                val failed = launch.controller.state.value
                assertThat(failed.phase).isEqualTo(RecordingPhase.FAILED)
                assertThat(failed.failure).isInstanceOf(RecordingFailure.Discard::class.java)
                assertThat(failed.sessionId).isEqualTo(sessionId)
            } finally {
                journalDir.setWritable(true, false)
            }

            assertThat(launch.controller.discardSession(sessionId)).isTrue()
            assertThat(journalFilesMap(journalDir)).isEmpty()
            assertThat(library.getHike(HikeId(sessionId))).isNull()
        } finally {
            launch.end()
        }
    }

    private fun File.createNewFileQuietly(): Boolean = runCatching { createNewFile() }.getOrDefault(false)

    private fun TestScope.dispatcher() = UnconfinedTestDispatcher(testScheduler)
}
