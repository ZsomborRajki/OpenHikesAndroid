package app.openhikes.core.location

import app.openhikes.core.model.RecordingPoint
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertThrows
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * A journal whose pair of files is incomplete, unreadable, or settled: only a positively absent
 * pair or a remnant proven saved, discarded, or never started lets a new recording replace it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TrackJournalIncompletePairTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val clock = TestClock()

    @Test
    fun loneTrackFileWithoutMetadataIsUnsavedRefusesReplacementAndRecoversWhenRestored() = runTest {
        val dir = tempFolder.newFolder("journal-missing-metadata")
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val first = TrackJournal(dir, clock, dispatcher)
        val sessionA = UUID.randomUUID().toString()
        val points = (0L until 5L).map { pointAt(offsetSeconds = it * 10L) }
        first.start(sessionId = sessionA, startedAtEpochMillis = clock.now().toEpochMilli(), carryingPoints = points)
        first.close()

        val savedTrackBytes = first.journalFile.readBytes()
        val savedMetadataBytes = first.metadataFile.readBytes()
        assertThat(first.metadataFile.delete()).isTrue()

        val reopened = TrackJournal(dir, clock, dispatcher)
        assertThat(reopened.holdsUnsavedSession()).isTrue()
        assertThrows(TrackJournalException.Io::class.java) {
            kotlinx.coroutines.runBlocking { reopened.loadSession() }
        }
        assertThrows(TrackJournalException.Io::class.java) {
            kotlinx.coroutines.runBlocking {
                reopened.start(sessionId = "session-b", startedAtEpochMillis = clock.now().toEpochMilli())
            }
        }
        assertThat(reopened.journalFile.readBytes()).isEqualTo(savedTrackBytes)
        assertThat(reopened.metadataFile.exists()).isFalse()

        // Restoring the missing metadata recovers session A intact.
        reopened.metadataFile.writeBytes(savedMetadataBytes)
        val loaded = checkNotNull(reopened.loadSession())
        assertThat(loaded.metadata.sessionId).isEqualTo(sessionA)
        assertThat(loaded.points).hasSize(5)

        // Removing metadata again and explicitly discarding clears the way for a fresh start.
        assertThat(reopened.metadataFile.delete()).isTrue()
        reopened.discard()
        assertThat(reopened.holdsUnsavedSession()).isFalse()
        assertThat(reopened.loadSession()).isNull()
        reopened.start(sessionId = "session-b", startedAtEpochMillis = clock.now().toEpochMilli())
        assertThat(checkNotNull(reopened.loadSession()).metadata.sessionId).isEqualTo("session-b")
    }

    @Test
    fun loneUnsavedMetadataWithoutTrackFileIsUnsavedRefusesReplacementAndRecoversWhenRestored() = runTest {
        val dir = tempFolder.newFolder("journal-missing-track")
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val first = TrackJournal(dir, clock, dispatcher)
        val sessionA = UUID.randomUUID().toString()
        val points = (0L until 5L).map { pointAt(offsetSeconds = it * 10L) }
        first.start(sessionId = sessionA, startedAtEpochMillis = clock.now().toEpochMilli(), carryingPoints = points)
        first.close()

        val savedTrackBytes = first.journalFile.readBytes()
        val savedMetadataBytes = first.metadataFile.readBytes()
        assertThat(first.journalFile.delete()).isTrue()

        val reopened = TrackJournal(dir, clock, dispatcher)
        assertThat(reopened.holdsUnsavedSession()).isTrue()
        assertThrows(TrackJournalException.Io::class.java) {
            kotlinx.coroutines.runBlocking { reopened.loadSession() }
        }
        assertThrows(TrackJournalException.Io::class.java) {
            kotlinx.coroutines.runBlocking {
                reopened.start(sessionId = "session-b", startedAtEpochMillis = clock.now().toEpochMilli())
            }
        }
        assertThat(reopened.metadataFile.readBytes()).isEqualTo(savedMetadataBytes)
        assertThat(reopened.journalFile.exists()).isFalse()

        // Restoring the missing track file recovers session A intact.
        reopened.journalFile.writeBytes(savedTrackBytes)
        val loaded = checkNotNull(reopened.loadSession())
        assertThat(loaded.metadata.sessionId).isEqualTo(sessionA)
        assertThat(loaded.points).hasSize(5)

        // Removing track file again and explicitly discarding clears the way for a fresh start.
        assertThat(reopened.journalFile.delete()).isTrue()
        reopened.discard()
        assertThat(reopened.holdsUnsavedSession()).isFalse()
        assertThat(reopened.loadSession()).isNull()
        reopened.start(sessionId = "session-b", startedAtEpochMillis = clock.now().toEpochMilli())
        assertThat(checkNotNull(reopened.loadSession()).metadata.sessionId).isEqualTo("session-b")
    }

    @Test
    fun emptyDirectoryAndSettledRemnantsAndInterruptedStartAllowCleanupAndFreshStart() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val emptyJournal = newJournal(dispatcher)
        assertThat(emptyJournal.hasSession()).isFalse()
        assertThat(emptyJournal.holdsUnsavedSession()).isFalse()
        assertThat(emptyJournal.loadSession()).isNull()

        // Proven saved remnant with only metadata surviving after track deletion.
        val savedDir = tempFolder.newFolder("journal-saved-remnant")
        val savedJournal = TrackJournal(savedDir, clock, dispatcher)
        val savedId = UUID.randomUUID().toString()
        savedJournal.start(sessionId = savedId, startedAtEpochMillis = clock.now().toEpochMilli())
        savedJournal.close()
        savedJournal.markSaved(savedId)
        assertThat(savedJournal.journalFile.delete()).isTrue()
        assertThat(savedJournal.holdsUnsavedSession()).isFalse()
        assertThat(checkNotNull(savedJournal.loadSession()).metadata.isSettled).isTrue()
        savedJournal.start(sessionId = "after-saved", startedAtEpochMillis = clock.now().toEpochMilli())
        assertThat(checkNotNull(savedJournal.loadSession()).metadata.sessionId).isEqualTo("after-saved")

        // Interrupted brand-new start whose handle open throws cleans up and leaves directory empty.
        val failingOpenDir = tempFolder.newFolder("journal-failed-start")
        val failingJournal = TrackJournal(
            directory = failingOpenDir,
            clock = clock,
            ioDispatcher = dispatcher,
            handleFactory = TrackJournalHandleFactory { throw IOException("Injected open failure") }
        )
        assertThrows(TrackJournalException.Io::class.java) {
            kotlinx.coroutines.runBlocking {
                failingJournal.start(sessionId = "aborted", startedAtEpochMillis = clock.now().toEpochMilli())
            }
        }
        val cleanReader = TrackJournal(failingOpenDir, clock, dispatcher)
        assertThat(cleanReader.holdsUnsavedSession()).isFalse()
        assertThat(cleanReader.loadSession()).isNull()
        assertThat(cleanReader.journalFile.exists()).isFalse()
        assertThat(cleanReader.metadataFile.exists()).isFalse()
    }

    @Test
    fun journalFilesThatCannotBeLookedUpAreNeverTakenAsAbsent() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val dir = tempFolder.newFolder("journal-unsearchable")
        val journal = TrackJournal(dir, clock, dispatcher)
        val sessionA = UUID.randomUUID().toString()
        journal.start(sessionA, clock.now().toEpochMilli(), carryingPoints = listOf(pointAt(offsetSeconds = 0L)))
        journal.close()
        val trackBytes = journal.journalFile.readBytes()
        val metadataBytes = journal.metadataFile.readBytes()

        assumeTrue(dir.setExecutable(false, false))
        try {
            // A process that may look inside anyway (root) cannot show the failure.
            assumeFalse(journal.journalFile.exists())
            val blocked = TrackJournal(dir, clock, dispatcher)
            assertThat(blocked.hasSession()).isTrue()
            assertThat(blocked.holdsUnsavedSession()).isTrue()
            assertThrows(TrackJournalException.Io::class.java) {
                kotlinx.coroutines.runBlocking { blocked.loadSession() }
            }
            assertThrows(TrackJournalException.Io::class.java) {
                kotlinx.coroutines.runBlocking { blocked.start("session-b", clock.now().toEpochMilli()) }
            }
        } finally {
            dir.setExecutable(true, false)
        }

        assertThat(journal.journalFile.readBytes()).isEqualTo(trackBytes)
        assertThat(journal.metadataFile.readBytes()).isEqualTo(metadataBytes)
        assertThat(checkNotNull(TrackJournal(dir, clock, dispatcher).loadSession()).metadata.sessionId)
            .isEqualTo(sessionA)
    }

    @Test
    fun settledSidecarNeverSpeaksForAnotherSessionsOrAnUnreadableTrack() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val owner = TrackJournal(tempFolder.newFolder("journal-owner"), clock, dispatcher)
        val sessionA = UUID.randomUUID().toString()
        owner.start(sessionA, clock.now().toEpochMilli(), carryingPoints = listOf(pointAt(offsetSeconds = 0L)))
        owner.close()
        val foreignTracks = mapOf(
            "foreign" to owner.journalFile.readBytes(),
            "unreadable" to byteArrayOf(1, 2, 3)
        )
        val settledFields = listOf(
            "\"savedAtEpochMillis\": 1",
            "\"discardedAtEpochMillis\": 1",
            "\"isStarting\": true"
        )

        for ((trackKind, trackBytes) in foreignTracks) {
            for (settledField in settledFields) {
                val dir = tempFolder.newFolder()
                val sidecar = """
                    {
                      "sessionId": "${UUID.randomUUID()}",
                      "startedAtEpochMillis": ${clock.now().toEpochMilli() + 1_000L},
                      "lastUpdatedAtEpochMillis": ${clock.now().toEpochMilli()},
                      $settledField
                    }
                """.trimIndent().toByteArray()
                File(dir, TrackJournal.JOURNAL_FILE_NAME).writeBytes(trackBytes)
                File(dir, TrackJournal.METADATA_FILE_NAME).writeBytes(sidecar)

                val journal = TrackJournal(dir, clock, dispatcher)
                assertWithMessage("$trackKind / $settledField").that(journal.holdsUnsavedSession()).isTrue()
                assertThrows(TrackJournalException::class.java) {
                    kotlinx.coroutines.runBlocking { journal.loadSession() }
                }
                assertThrows(TrackJournalException.Io::class.java) {
                    kotlinx.coroutines.runBlocking { journal.start("session-c", clock.now().toEpochMilli()) }
                }
                assertThat(journal.journalFile.readBytes()).isEqualTo(trackBytes)
                assertThat(journal.metadataFile.readBytes()).isEqualTo(sidecar)
            }
        }
    }

    @Test
    fun discardWhoseTrackCannotBeDeletedLeavesASettledPairNothingCanReopen() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val dir = tempFolder.newFolder("journal-failed-discard")
        var trackDeletionFails = true
        val journal = TrackJournal(
            directory = dir,
            clock = clock,
            ioDispatcher = dispatcher,
            deleteFile = { file ->
                !(trackDeletionFails && file.name == TrackJournal.JOURNAL_FILE_NAME) && file.delete()
            }
        )
        val sessionA = UUID.randomUUID().toString()
        journal.start(sessionA, clock.now().toEpochMilli(), carryingPoints = listOf(pointAt(offsetSeconds = 0L)))

        assertThrows(TrackJournalException.Io::class.java) {
            kotlinx.coroutines.runBlocking { journal.discard() }
        }

        assertThat(journal.journalFile.exists()).isTrue()
        assertThat(checkNotNull(journal.loadSession()).metadata.discardedAtEpochMillis).isNotNull()
        assertThat(TrackJournal(dir, clock, dispatcher).holdsUnsavedSession()).isFalse()
        assertThrows(TrackJournalException.Io::class.java) {
            kotlinx.coroutines.runBlocking { journal.reopenForAppending() }
        }
        assertThrows(TrackJournalException.Io::class.java) {
            kotlinx.coroutines.runBlocking { journal.pause(clock.now().toEpochMilli()) }
        }
        assertThrows(TrackJournalException.Io::class.java) {
            kotlinx.coroutines.runBlocking { journal.markSaved(sessionA) }
        }
        assertThat(checkNotNull(journal.loadSession()).metadata.discardedAtEpochMillis).isNotNull()

        trackDeletionFails = false
        journal.start("after-discard", clock.now().toEpochMilli())
        assertThat(checkNotNull(journal.loadSession()).metadata.sessionId).isEqualTo("after-discard")
    }

    @Test
    fun abortedStartWhoseTrackCannotBeDeletedKeepsItsStagingProof() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val dir = tempFolder.newFolder("journal-aborted-start")
        val failing = TrackJournal(
            directory = dir,
            clock = clock,
            ioDispatcher = dispatcher,
            handleFactory = TrackJournalHandleFactory { throw IOException("Injected open failure") },
            deleteFile = { file -> file.name != TrackJournal.JOURNAL_FILE_NAME && file.delete() }
        )
        assertThrows(TrackJournalException.Io::class.java) {
            kotlinx.coroutines.runBlocking { failing.start("aborted", clock.now().toEpochMilli()) }
        }
        assertThat(failing.journalFile.exists()).isTrue()

        val next = TrackJournal(dir, clock, dispatcher)
        assertThat(next.holdsUnsavedSession()).isFalse()
        assertThat(checkNotNull(next.loadSession()).metadata.isStarting).isTrue()
        next.start("fresh", clock.now().toEpochMilli())
        assertThat(checkNotNull(next.loadSession()).metadata.sessionId).isEqualTo("fresh")
    }

    private fun newJournal(dispatcher: kotlinx.coroutines.CoroutineDispatcher): TrackJournal = TrackJournal(
        directory = tempFolder.newFolder(),
        clock = clock,
        ioDispatcher = dispatcher
    )

    private fun pointAt(offsetSeconds: Long): RecordingPoint = RecordingPoint(
        latitude = 47.71842 + offsetSeconds * 0.0001,
        longitude = 12.83177,
        timestampEpochMillis = clock.now().toEpochMilli() + offsetSeconds * 1_000L,
        horizontalAccuracyMeters = 4.0,
        elevationMeters = 533.0,
        courseDegrees = 45.0,
        speedMps = 1.2
    )
}
