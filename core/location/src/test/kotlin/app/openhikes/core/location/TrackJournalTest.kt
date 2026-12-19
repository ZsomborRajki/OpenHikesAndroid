package app.openhikes.core.location

import app.openhikes.core.model.RecordingPoint
import app.openhikes.core.model.RecordingPointFlags
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Duration
import java.util.UUID
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertThrows
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class TrackJournalTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val clock = TestClock()

    @Test
    fun startAndFlushRoundTripHeaderMetadataAndPoints() = runTest {
        val journal = newJournal(UnconfinedTestDispatcher(testScheduler))
        val sessionId = UUID.randomUUID().toString()
        val startedAt = clock.now().toEpochMilli()

        journal.start(
            sessionId = sessionId,
            startedAtEpochMillis = startedAt,
            title = "Morning Ridge",
            carryingPoints = listOf(
                pointAt(offsetSeconds = 0L, elevation = Double.NaN, speed = Double.POSITIVE_INFINITY)
            )
        )
        journal.append(pointAt(offsetSeconds = 2L, elevation = 540.5, speed = 1.4, flags = RecordingPointFlags.RESUMED))
        journal.flush()

        val loaded = checkNotNull(journal.loadSession())
        assertThat(journal.journalFile.length()).isEqualTo(
            (TrackJournalCodec.HEADER_BYTE_COUNT + 2 * TrackJournalCodec.RECORD_BYTE_COUNT).toLong()
        )
        assertThat(loaded.metadata.sessionId).isEqualTo(sessionId)
        assertThat(loaded.metadata.title).isEqualTo("Morning Ridge")
        assertThat(loaded.points).hasSize(2)
        assertThat(loaded.points[0].elevationMeters).isNull()
        assertThat(loaded.points[0].speedMps).isNull()
        assertThat(loaded.points[1].elevationMeters).isWithin(0.01).of(540.5)
        assertThat(loaded.points[1].hasFlag(RecordingPointFlags.RESUMED)).isTrue()
    }

    @Test
    fun batchAndTimedFlushPersistRecordsWithoutExplicitFlushCall() = runTest {
        val journal = newJournal(UnconfinedTestDispatcher(testScheduler))
        journal.start(sessionId = UUID.randomUUID().toString(), startedAtEpochMillis = clock.now().toEpochMilli())

        repeat(9) { index ->
            journal.append(pointAt(offsetSeconds = index.toLong()))
        }
        assertThat(journal.journalFile.length()).isEqualTo(TrackJournalCodec.HEADER_BYTE_COUNT.toLong())

        journal.append(pointAt(offsetSeconds = 9L))
        assertThat(journal.journalFile.length()).isEqualTo(
            (TrackJournalCodec.HEADER_BYTE_COUNT + 10 * TrackJournalCodec.RECORD_BYTE_COUNT).toLong()
        )

        clock.advanceBy(Duration.ofSeconds(6))
        journal.append(pointAt(offsetSeconds = 15L))
        assertThat(journal.journalFile.length()).isEqualTo(
            (TrackJournalCodec.HEADER_BYTE_COUNT + 11 * TrackJournalCodec.RECORD_BYTE_COUNT).toLong()
        )
    }

    @Test
    fun scheduledFlushPersistsSmallBatchWhenGpsGoesQuiet() = runTest {
        val dir = tempFolder.newFolder("journal-quiet-flush")
        val dispatcher = StandardTestDispatcher(testScheduler)
        val journal = TrackJournal(
            directory = dir,
            clock = clock,
            ioDispatcher = dispatcher,
            flushScope = backgroundScope
        )
        journal.start(sessionId = UUID.randomUUID().toString(), startedAtEpochMillis = clock.now().toEpochMilli())
        journal.append(pointAt(offsetSeconds = 1L))
        journal.append(pointAt(offsetSeconds = 2L))
        runCurrent()
        assertThat(journal.journalFile.length()).isEqualTo(TrackJournalCodec.HEADER_BYTE_COUNT.toLong())

        clock.advanceBy(Duration.ofSeconds(45))
        advanceTimeBy(45_000L)
        runCurrent()

        val readerJournal = TrackJournal(directory = dir, clock = clock, ioDispatcher = dispatcher)
        val loaded = checkNotNull(readerJournal.loadSession())
        assertThat(loaded.points).hasSize(2)
    }

    @Test
    fun writeFailureRollsBackTruncatingPartialBatchAndAllowsRetry() = runTest {
        val failingHandleFactory = FaultyHandleFactory(failNextSynchronize = false)
        val journal = TrackJournal(
            directory = tempFolder.newFolder("journal-rollback"),
            clock = clock,
            ioDispatcher = UnconfinedTestDispatcher(testScheduler),
            handleFactory = failingHandleFactory
        )
        journal.start(sessionId = UUID.randomUUID().toString(), startedAtEpochMillis = clock.now().toEpochMilli())
        journal.append(pointAt(offsetSeconds = 1L))
        journal.flush()

        val committedSize = TrackJournalCodec.HEADER_BYTE_COUNT + TrackJournalCodec.RECORD_BYTE_COUNT
        assertThat(journal.journalFile.length()).isEqualTo(committedSize.toLong())

        failingHandleFactory.failNextSynchronize = true
        journal.append(pointAt(offsetSeconds = 5L))
        assertThrows(TrackJournalException.Io::class.java) {
            kotlinx.coroutines.runBlocking { journal.flush() }
        }
        assertThat(journal.journalFile.length()).isEqualTo(committedSize.toLong())

        journal.flush()
        val loaded = checkNotNull(journal.loadSession())
        assertThat(loaded.points).hasSize(2)
    }

    @Test
    fun reopenForAppendingTruncatesTornTrailingTailBeforeAppending() = runTest {
        val dir = tempFolder.newFolder("journal-torn")
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val firstJournal = TrackJournal(dir, clock, dispatcher)
        val sessionId = UUID.randomUUID().toString()
        val startedAt = clock.now().toEpochMilli()
        firstJournal.start(sessionId = sessionId, startedAtEpochMillis = startedAt)
        firstJournal.append(pointAt(offsetSeconds = 1L))
        firstJournal.flush()
        firstJournal.close()

        RandomAccessFile(firstJournal.journalFile, "rw").use { raf ->
            raf.seek(raf.length())
            raf.write(byteArrayOf(1, 2, 3, 4, 5))
        }

        val recovered = TrackJournal(dir, clock, dispatcher)
        recovered.reopenForAppending()
        recovered.append(pointAt(offsetSeconds = 10L))
        recovered.flush()

        val session = checkNotNull(recovered.loadSession())
        assertThat(session.points).hasSize(2)
        assertThat(recovered.journalFile.length()).isEqualTo(
            (TrackJournalCodec.HEADER_BYTE_COUNT + 2 * TrackJournalCodec.RECORD_BYTE_COUNT).toLong()
        )
    }

    @Test
    fun pauseDiscardingPointsAfterTrimsBackdatedTailAndRecordsPauseInterval() = runTest {
        val journal = newJournal(UnconfinedTestDispatcher(testScheduler))
        val startMillis = clock.now().toEpochMilli()
        journal.start(sessionId = UUID.randomUUID().toString(), startedAtEpochMillis = startMillis)
        journal.append(pointAt(offsetSeconds = 1L))
        journal.append(pointAt(offsetSeconds = 5L))
        journal.append(pointAt(offsetSeconds = 12L))
        journal.append(pointAt(offsetSeconds = 20L))

        val cutoff = startMillis + 6_000L
        journal.pauseDiscardingPointsAfter(atEpochMillis = cutoff, cutoffEpochMillis = cutoff)

        val loaded = checkNotNull(journal.loadSession())
        assertThat(loaded.points).hasSize(2)
        assertThat(
            loaded.points.map {
                it.timestampEpochMillis - startMillis
            }
        ).containsExactly(1_000L, 5_000L).inOrder()
        assertThat(loaded.metadata.pausedIntervals).hasSize(1)
        assertThat(loaded.metadata.pausedIntervals.single().startedAtEpochMillis).isEqualTo(cutoff)
        assertThat(loaded.metadata.pausedIntervals.single().endedAtEpochMillis).isNull()
    }

    @Test
    fun discardAndDiscardIfSessionIsRespectSessionIdentity() = runTest {
        val journal = newJournal(UnconfinedTestDispatcher(testScheduler))
        val sessionId = UUID.randomUUID().toString()
        journal.start(sessionId = sessionId, startedAtEpochMillis = clock.now().toEpochMilli())

        journal.discardIfSessionIs("other-session")
        assertThat(journal.journalFile.exists()).isTrue()

        journal.discardIfSessionIs(sessionId)
        assertThat(journal.journalFile.exists()).isFalse()
        assertThat(journal.metadataFile.exists()).isFalse()
    }

    @Test
    fun loadSessionRejectsInvalidHeaderAndUnsupportedVersion() = runTest {
        val journal = newJournal(UnconfinedTestDispatcher(testScheduler))
        journal.start(sessionId = UUID.randomUUID().toString(), startedAtEpochMillis = clock.now().toEpochMilli())
        journal.close()

        val bytes = journal.journalFile.readBytes()
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putShort(4, 99)
        journal.journalFile.writeBytes(bytes)
        assertThrows(TrackJournalException.UnsupportedVersion::class.java) {
            kotlinx.coroutines.runBlocking { journal.loadSession() }
        }

        bytes[0] = 0x00
        journal.journalFile.writeBytes(bytes)
        assertThrows(TrackJournalException.InvalidHeader::class.java) {
            kotlinx.coroutines.runBlocking { journal.loadSession() }
        }
    }

    @Test
    fun retitlingAFinishedSessionChangesItsTitleAloneAndSurvivesAReopen() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val directory = tempFolder.newFolder()
        val journal = TrackJournal(directory = directory, clock = clock, ioDispatcher = dispatcher)
        val startedAt = clock.now().toEpochMilli()
        journal.start(sessionId = "kept", startedAtEpochMillis = startedAt, title = "Hike")
        journal.append(pointAt(offsetSeconds = 0L))
        journal.pause(startedAt + 5_000L)
        journal.resume(startedAt + 65_000L)
        journal.append(pointAt(offsetSeconds = 70L))
        journal.finish(atEpochMillis = startedAt + 80_000L, title = "Morning Hike", customName = "Ridge Loop")
        val finished = checkNotNull(journal.loadSession())

        journal.retitle("Morning Hike near Zermatt")

        val reopened = checkNotNull(
            TrackJournal(directory = directory, clock = clock, ioDispatcher = dispatcher).loadSession()
        )
        assertThat(reopened.metadata).isEqualTo(finished.metadata.copy(title = "Morning Hike near Zermatt"))
        assertThat(reopened.points).isEqualTo(finished.points)
    }

    /**
     * A session counts as unsaved from its start until it is marked saved, a mark that changes
     * nothing else and is refused for another session; unreadable metadata counts as unsaved.
     */
    @Test
    fun aSessionIsUnsavedUntilMarkedSavedAndTheMarkKeepsEverythingElse() = runTest {
        val journal = newJournal(UnconfinedTestDispatcher(testScheduler))
        val sessionId = UUID.randomUUID().toString()
        assertThat(journal.holdsUnsavedSession()).isFalse()

        journal.start(sessionId = sessionId, startedAtEpochMillis = clock.now().toEpochMilli(), title = "Ridge")
        journal.append(pointAt(offsetSeconds = 1L))
        journal.finish(atEpochMillis = clock.now().toEpochMilli() + 60_000L, customName = "Ridge Loop")
        assertThat(journal.holdsUnsavedSession()).isTrue()
        val before = checkNotNull(journal.loadSession())

        assertThrows(TrackJournalException::class.java) {
            kotlinx.coroutines.runBlocking { journal.markSaved(UUID.randomUUID().toString()) }
        }
        assertThat(journal.holdsUnsavedSession()).isTrue()

        clock.advanceBy(Duration.ofSeconds(5))
        journal.markSaved(sessionId)

        assertThat(journal.holdsUnsavedSession()).isFalse()
        val after = checkNotNull(journal.loadSession())
        assertThat(after.metadata.savedAtEpochMillis).isEqualTo(clock.now().toEpochMilli())
        assertThat(after.metadata.copy(savedAtEpochMillis = null)).isEqualTo(before.metadata)
        assertThat(after.points).isEqualTo(before.points)

        journal.metadataFile.writeText("{ not json")
        assertThat(journal.holdsUnsavedSession()).isTrue()
    }

    /**
     * A new session never replaces one not yet in the library, readable or not, and leaves its files
     * byte for byte; once that one is marked saved, or discarded, a new one starts.
     */
    @Test
    fun startRefusesToReplaceAnUnsavedSessionUntilItIsMarkedSaved() = runTest {
        val journal = newJournal(UnconfinedTestDispatcher(testScheduler))
        val keptId = UUID.randomUUID().toString()
        journal.start(sessionId = keptId, startedAtEpochMillis = clock.now().toEpochMilli(), title = "Ridge")
        journal.append(pointAt(offsetSeconds = 1L))
        journal.finish(atEpochMillis = clock.now().toEpochMilli() + 60_000L)
        val keptPoints = journal.journalFile.readBytes()
        val keptMetadata = journal.metadataFile.readBytes()

        assertThrows(TrackJournalException::class.java) {
            kotlinx.coroutines.runBlocking {
                journal.start(sessionId = "next", startedAtEpochMillis = clock.now().toEpochMilli())
            }
        }
        assertThat(journal.journalFile.readBytes()).isEqualTo(keptPoints)
        assertThat(journal.metadataFile.readBytes()).isEqualTo(keptMetadata)

        journal.metadataFile.writeText("{ not json")
        assertThrows(TrackJournalException::class.java) {
            kotlinx.coroutines.runBlocking {
                journal.start(sessionId = "next", startedAtEpochMillis = clock.now().toEpochMilli())
            }
        }
        assertThat(journal.journalFile.readBytes()).isEqualTo(keptPoints)

        journal.metadataFile.writeBytes(keptMetadata)
        journal.markSaved(keptId)
        journal.start(sessionId = "next", startedAtEpochMillis = clock.now().toEpochMilli())
        assertThat(checkNotNull(journal.loadSession()).metadata.sessionId).isEqualTo("next")
    }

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

    private fun pointAt(
        offsetSeconds: Long,
        elevation: Double? = 533.0,
        speed: Double? = 1.2,
        flags: Int = RecordingPointFlags.NONE
    ): RecordingPoint = RecordingPoint(
        latitude = 47.71842 + offsetSeconds * 0.0001,
        longitude = 12.83177,
        timestampEpochMillis = clock.now().toEpochMilli() + offsetSeconds * 1_000L,
        horizontalAccuracyMeters = 4.0,
        elevationMeters = elevation,
        courseDegrees = 45.0,
        speedMps = speed,
        flags = flags
    )

    private class FaultyHandleFactory(var failNextSynchronize: Boolean) : TrackJournalHandleFactory {
        override fun open(file: File): TrackJournalHandle {
            val delegate = FileTrackJournalHandle(file)
            return object : TrackJournalHandle {
                override fun seekToEnd(): Long = delegate.seekToEnd()

                override fun write(bytes: ByteArray) = delegate.write(bytes)

                override fun synchronize() {
                    if (failNextSynchronize) {
                        failNextSynchronize = false
                        throw IOException("Injected fsync failure")
                    }
                    delegate.synchronize()
                }

                override fun truncate(length: Long) = delegate.truncate(length)

                override fun close() = delegate.close()
            }
        }
    }
}
