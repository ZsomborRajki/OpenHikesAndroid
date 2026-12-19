package app.openhikes.core.location

import app.openhikes.core.data.RecordedHike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RecordingDistanceAccumulator
import app.openhikes.core.model.RecordingPoint
import app.openhikes.core.model.RecordingPointFlags
import app.openhikes.core.model.RecordingPreparation
import app.openhikes.core.model.RecordingPreparationResult
import app.openhikes.core.model.TrailGraph
import app.openhikes.core.model.TrailGraphEdge
import app.openhikes.core.model.TrailGraphEdgeId
import app.openhikes.core.model.TrailGraphNode
import app.openhikes.core.model.TrailMatcher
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
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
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
    fun theTornTailBreakSurvivesASecondRecoveryBeforeTheFirstFix() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val journal = newJournal(dispatcher)
        journal.start(sessionId = UUID.randomUUID().toString(), startedAtEpochMillis = clock.now().toEpochMilli())
        journal.append(pointAt(offsetSeconds = 1L))
        journal.flush()
        journal.close()
        journal.journalFile.appendBytes(byteArrayOf(1, 2, 3))

        val firstRecovery = TrackJournal(journal.directory, clock, dispatcher)
        firstRecovery.reopenForAppending()
        firstRecovery.close()
        val metadataBeforeFirstFix = firstRecovery.metadataFile.readText()

        val secondRecovery = TrackJournal(journal.directory, clock, dispatcher)
        secondRecovery.reopenForAppending()
        secondRecovery.append(pointAt(offsetSeconds = 30L))
        secondRecovery.flush()
        secondRecovery.close()
        // The point reached disk before the metadata update.
        secondRecovery.metadataFile.writeText(metadataBeforeFirstFix)

        val thirdRecovery = TrackJournal(journal.directory, clock, dispatcher)
        thirdRecovery.reopenForAppending()
        thirdRecovery.append(pointAt(offsetSeconds = 40L))
        val session = checkNotNull(thirdRecovery.loadSession())
        assertThat(session.points.map { it.flags })
            .containsExactly(RecordingPointFlags.NONE, RecordingPointFlags.RESUMED, RecordingPointFlags.NONE)
            .inOrder()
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
    fun lostResumeRecordBreaksSurvivingRunsAcrossPreparationElevationTrailMatchingAndGpx() = runTest {
        val journal = newJournal(UnconfinedTestDispatcher(testScheduler))
        val sessionId = UUID.randomUUID().toString()
        journal.start(sessionId = sessionId, startedAtEpochMillis = 1_000L, title = "Transfer")
        transferFixture().forEach { journal.append(it) }
        journal.flush()

        val intact = checkNotNull(journal.loadSession()).points
        val intactAcc = RecordingDistanceAccumulator().apply {
            RecordingPreparation.normalizedPoints(intact).forEach(::append)
        }
        assertThat(intactAcc.distanceMeters).isWithin(1.0).of(33.36)
        assertThat(intactAcc.recordedDurationSeconds).isWithin(0.01).of(30.0)

        corruptRecordDouble(journal.journalFile, recordIndex = 2, byteOffsetInRecord = 0, value = Double.NaN)

        val decoded = checkNotNull(journal.loadSession()).points
        assertThat(decoded).hasSize(4)
        assertThat(decoded.map { it.flags }).containsExactly(
            RecordingPointFlags.NONE,
            RecordingPointFlags.NONE,
            RecordingPointFlags.NON_PEDESTRIAN or RecordingPointFlags.RESUMED,
            RecordingPointFlags.NONE
        ).inOrder()

        val normalized = RecordingPreparation.normalizedPoints(decoded)
        val accumulator = RecordingDistanceAccumulator().apply { normalized.forEach(::append) }
        assertThat(accumulator.distanceMeters).isWithin(1.0).of(22.24)
        assertThat(accumulator.recordedDurationSeconds).isWithin(0.01).of(20.0)
        assertThat(accumulator.elevationGainMeters).isWithin(0.01).of(0.0)
        assertThat(TrailMatcher.isGap(normalized[1], normalized[2])).isFalse()

        val preparedResult = RecordingPreparation.prepareForSave(normalized, startedAtEpochMillis = 1_000L)
        val prepared = (preparedResult as RecordingPreparationResult.Success).prepared
        assertThat(prepared.distanceMeters).isWithin(1.0).of(22.24)
        assertThat(prepared.routeLengthMeters).isWithin(1.0).of(22.24)
        assertThat(prepared.recordedSeconds).isWithin(0.01).of(20.0)
        assertThat(prepared.elevationGainMeters).isWithin(0.01).of(0.0)

        val gpx = RecordedHike.gpx(
            hikeId = HikeId(sessionId),
            title = "Transfer",
            customName = null,
            startedAtEpochMillis = 1_000L,
            prepared = prepared
        )
        assertThat(Regex("<trkseg>").findAll(gpx.xml).count()).isEqualTo(2)
    }

    @Test
    fun outOfRangeTimestampIsALostRecordAndBreaksTheTransfer() = runTest {
        val journal = newJournal(UnconfinedTestDispatcher(testScheduler))
        journal.start(sessionId = UUID.randomUUID().toString(), startedAtEpochMillis = 1_000L)
        transferFixture().forEach { journal.append(it) }
        journal.flush()

        corruptRecordDouble(journal.journalFile, recordIndex = 2, byteOffsetInRecord = 16, value = 1e20)

        val decoded = checkNotNull(journal.loadSession()).points
        assertThat(decoded.map { it.timestampEpochMillis })
            .containsExactly(1_000L, 11_000L, 731_000L, 741_000L)
            .inOrder()
        val accumulator = RecordingDistanceAccumulator().apply {
            RecordingPreparation.normalizedPoints(decoded).forEach(::append)
        }
        assertThat(accumulator.distanceMeters).isWithin(1.0).of(22.24)
        assertThat(accumulator.recordedDurationSeconds).isWithin(0.01).of(20.0)
    }

    @Test
    fun betterDuplicateOfTheRecoveredResumeFixKeepsTheBreakThroughTrailMatchedStop() = runTest {
        val journal = newJournal(UnconfinedTestDispatcher(testScheduler))
        journal.start(sessionId = UUID.randomUUID().toString(), startedAtEpochMillis = 1_000L)
        val fixture = transferFixture()
        fixture.take(4).forEach { journal.append(it) }
        journal.append(fixture[3].copy(horizontalAccuracyMeters = 1.0, flags = RecordingPointFlags.NONE))
        journal.append(fixture[4])
        journal.flush()

        corruptRecordDouble(journal.journalFile, recordIndex = 2, byteOffsetInRecord = 0, value = Double.NaN)

        val decoded = checkNotNull(journal.loadSession()).points
        val normalized = RecordingPreparation.normalizedPoints(decoded)
        assertThat(normalized.map { it.timestampEpochMillis })
            .containsExactly(1_000L, 11_000L, 731_000L, 741_000L)
            .inOrder()
        assertThat(normalized[2].horizontalAccuracyMeters).isEqualTo(1.0)
        assertThat(normalized[2].hasFlag(RecordingPointFlags.RESUMED)).isTrue()

        val result = RecordingPreparation.prepareForSave(
            decoded,
            startedAtEpochMillis = 1_000L,
            graph = northboundTrail()
        )
        val prepared = (result as RecordingPreparationResult.Success).prepared
        assertThat(checkNotNull(prepared.matchResult).points).isNotEmpty()
        assertThat(prepared.distanceMeters).isWithin(1.0).of(22.24)
        assertThat(prepared.recordedSeconds).isWithin(0.01).of(20.0)
        assertThat(prepared.route.count { it.isPauseBoundary }).isEqualTo(1)
    }

    @Test
    fun backdatedTrimCarriesTheBreakOfADiscardedResumeFixToTheNextKeptRecord() = runTest {
        val startMillis = clock.now().toEpochMilli()
        val journal = newJournal(UnconfinedTestDispatcher(testScheduler))
        journal.start(sessionId = UUID.randomUUID().toString(), startedAtEpochMillis = startMillis)
        val beyondTransfer = 0.0100
        listOf(1L, 2L, 30L, 31L, 25L).forEach { journal.append(pointAt(offsetSeconds = it)) }
        listOf(5L, 6L).forEach {
            val point = pointAt(offsetSeconds = it)
            journal.append(point.copy(latitude = point.latitude + beyondTransfer))
        }
        journal.flush()
        corruptRecordDouble(journal.journalFile, recordIndex = 3, byteOffsetInRecord = 0, value = Double.NaN)

        val cutoff = startMillis + 10_000L
        journal.pauseDiscardingPointsAfter(atEpochMillis = cutoff, cutoffEpochMillis = cutoff)

        val loaded = checkNotNull(journal.loadSession()).points
        assertThat(loaded.map { it.timestampEpochMillis - startMillis })
            .containsExactly(1_000L, 2_000L, 5_000L, 6_000L)
            .inOrder()
        assertThat(loaded.map { it.flags }).containsExactly(
            RecordingPointFlags.NONE,
            RecordingPointFlags.NONE,
            RecordingPointFlags.RESUMED,
            RecordingPointFlags.NONE
        ).inOrder()
        val accumulator = RecordingDistanceAccumulator().apply {
            RecordingPreparation.normalizedPoints(loaded).forEach(::append)
        }
        assertThat(accumulator.distanceMeters).isLessThan(100.0)
    }

    @Test
    fun consecutiveBadRecordsAndLeadingBadRecordPreserveSurvivingRunsAndFlags() = runTest {
        val journal = newJournal(UnconfinedTestDispatcher(testScheduler))
        journal.start(sessionId = UUID.randomUUID().toString(), startedAtEpochMillis = clock.now().toEpochMilli())
        journal.append(pointAt(offsetSeconds = 0L))
        journal.append(pointAt(offsetSeconds = 10L))
        journal.append(pointAt(offsetSeconds = 20L))
        journal.append(pointAt(offsetSeconds = 30L))
        journal.append(pointAt(offsetSeconds = 40L, flags = RecordingPointFlags.NON_PEDESTRIAN))
        journal.append(pointAt(offsetSeconds = 50L))
        journal.flush()

        corruptRecordDouble(journal.journalFile, recordIndex = 2, byteOffsetInRecord = 0, value = Double.NaN)
        corruptRecordDouble(journal.journalFile, recordIndex = 3, byteOffsetInRecord = 16, value = Double.NaN)

        val loaded = checkNotNull(journal.loadSession())
        assertThat(loaded.points).hasSize(4)
        assertThat(loaded.points.map { it.flags }).containsExactly(
            RecordingPointFlags.NONE,
            RecordingPointFlags.NONE,
            RecordingPointFlags.NON_PEDESTRIAN or RecordingPointFlags.RESUMED,
            RecordingPointFlags.NONE
        ).inOrder()

        val leadingBadJournal = newJournal(UnconfinedTestDispatcher(testScheduler))
        leadingBadJournal.start(
            sessionId = UUID.randomUUID().toString(),
            startedAtEpochMillis = clock.now().toEpochMilli()
        )
        leadingBadJournal.append(pointAt(offsetSeconds = 0L))
        leadingBadJournal.append(pointAt(offsetSeconds = 10L))
        leadingBadJournal.append(pointAt(offsetSeconds = 20L))
        leadingBadJournal.flush()

        corruptRecordDouble(
            leadingBadJournal.journalFile,
            recordIndex = 0,
            byteOffsetInRecord = 0,
            value = Double.NaN
        )

        val leadingLoaded = checkNotNull(leadingBadJournal.loadSession())
        assertThat(leadingLoaded.points).hasSize(2)
        assertThat(leadingLoaded.points.map { it.flags }).containsExactly(
            RecordingPointFlags.NONE,
            RecordingPointFlags.NONE
        ).inOrder()
    }

    @Test
    fun pauseDiscardingPointsAfterUsesPhysicalOffsetsAcrossLostRecord() = runTest {
        val startMillis = clock.now().toEpochMilli()
        val cutoff = startMillis + 6_000L

        val inOrderJournal = newJournal(UnconfinedTestDispatcher(testScheduler))
        inOrderJournal.start(sessionId = UUID.randomUUID().toString(), startedAtEpochMillis = startMillis)
        inOrderJournal.append(pointAt(offsetSeconds = 1L))
        inOrderJournal.append(pointAt(offsetSeconds = 3L))
        inOrderJournal.append(pointAt(offsetSeconds = 5L))
        inOrderJournal.append(pointAt(offsetSeconds = 12L))
        inOrderJournal.append(pointAt(offsetSeconds = 20L))
        inOrderJournal.flush()
        corruptRecordDouble(inOrderJournal.journalFile, recordIndex = 1, byteOffsetInRecord = 0, value = Double.NaN)

        inOrderJournal.pauseDiscardingPointsAfter(atEpochMillis = cutoff, cutoffEpochMillis = cutoff)

        val inOrderLoaded = checkNotNull(inOrderJournal.loadSession())
        assertThat(inOrderLoaded.points.map { it.timestampEpochMillis - startMillis })
            .containsExactly(1_000L, 5_000L)
            .inOrder()
        assertThat(inOrderLoaded.points.map { it.flags })
            .containsExactly(RecordingPointFlags.NONE, RecordingPointFlags.RESUMED)
            .inOrder()

        val outOfOrderJournal = newJournal(UnconfinedTestDispatcher(testScheduler))
        outOfOrderJournal.start(sessionId = UUID.randomUUID().toString(), startedAtEpochMillis = startMillis)
        outOfOrderJournal.append(pointAt(offsetSeconds = 1L))
        outOfOrderJournal.append(pointAt(offsetSeconds = 3L))
        outOfOrderJournal.append(pointAt(offsetSeconds = 12L))
        outOfOrderJournal.append(pointAt(offsetSeconds = 5L))
        outOfOrderJournal.append(pointAt(offsetSeconds = 20L))
        outOfOrderJournal.flush()
        corruptRecordDouble(outOfOrderJournal.journalFile, recordIndex = 1, byteOffsetInRecord = 0, value = Double.NaN)

        outOfOrderJournal.pauseDiscardingPointsAfter(atEpochMillis = cutoff, cutoffEpochMillis = cutoff)

        val outOfOrderLoaded = checkNotNull(outOfOrderJournal.loadSession())
        assertThat(outOfOrderLoaded.points.map { it.timestampEpochMillis - startMillis })
            .containsExactly(1_000L, 5_000L)
            .inOrder()
        assertThat(outOfOrderLoaded.points.map { it.flags })
            .containsExactly(RecordingPointFlags.NONE, RecordingPointFlags.RESUMED)
            .inOrder()
    }

    @Test
    fun tornTailWithNoFollowingPointPreservesRunAndBreaksOnlyOnSubsequentAppend() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val stopDir = tempFolder.newFolder("journal-torn-stop")
        val stopJournal = TrackJournal(stopDir, clock, dispatcher)
        val startedAt = clock.now().toEpochMilli()
        stopJournal.start(sessionId = UUID.randomUUID().toString(), startedAtEpochMillis = startedAt)
        stopJournal.append(pointAt(offsetSeconds = 0L))
        stopJournal.append(pointAt(offsetSeconds = 10L))
        stopJournal.flush()
        stopJournal.close()
        RandomAccessFile(stopJournal.journalFile, "rw").use { raf ->
            raf.seek(raf.length())
            raf.write(byteArrayOf(1, 2, 3, 4, 5))
        }

        val readBeforeStop = checkNotNull(TrackJournal(stopDir, clock, dispatcher).loadSession())
        assertThat(readBeforeStop.points.map { it.flags })
            .containsExactly(RecordingPointFlags.NONE, RecordingPointFlags.NONE)
            .inOrder()

        val stopped = TrackJournal(stopDir, clock, dispatcher)
        stopped.reopenForAppending()
        stopped.finish(atEpochMillis = startedAt + 15_000L)
        val readAfterStop = checkNotNull(stopped.loadSession())
        assertThat(readAfterStop.points.map { it.flags })
            .containsExactly(RecordingPointFlags.NONE, RecordingPointFlags.NONE)
            .inOrder()

        val appendDir = tempFolder.newFolder("journal-torn-append")
        val appendJournal = TrackJournal(appendDir, clock, dispatcher)
        appendJournal.start(sessionId = UUID.randomUUID().toString(), startedAtEpochMillis = startedAt)
        appendJournal.append(pointAt(offsetSeconds = 0L))
        appendJournal.append(pointAt(offsetSeconds = 10L))
        appendJournal.flush()
        appendJournal.close()
        RandomAccessFile(appendJournal.journalFile, "rw").use { raf ->
            raf.seek(raf.length())
            raf.write(byteArrayOf(1, 2, 3, 4, 5))
        }

        val recovered = TrackJournal(appendDir, clock, dispatcher)
        recovered.reopenForAppending()
        recovered.append(pointAt(offsetSeconds = 30L, flags = RecordingPointFlags.NON_PEDESTRIAN))
        recovered.flush()
        val readAfterAppend = checkNotNull(recovered.loadSession())
        assertThat(readAfterAppend.points.map { it.flags }).containsExactly(
            RecordingPointFlags.NONE,
            RecordingPointFlags.NONE,
            RecordingPointFlags.NON_PEDESTRIAN or RecordingPointFlags.RESUMED
        ).inOrder()
    }

    /** The ticket's walk: two short runs 10 s apart either side of a 700 s, 1.1 km paused transfer. */
    private fun transferFixture(): List<RecordingPoint> = listOf(
        RecordingPoint(0.0, 0.0, 1_000L, 3.0, elevationMeters = 500.0),
        RecordingPoint(0.0001, 0.0, 11_000L, 3.0, elevationMeters = 500.0),
        RecordingPoint(0.0100, 0.0, 721_000L, 3.0, elevationMeters = 800.0, flags = RecordingPointFlags.RESUMED),
        RecordingPoint(
            0.0101,
            0.0,
            731_000L,
            3.0,
            elevationMeters = 800.0,
            flags = RecordingPointFlags.NON_PEDESTRIAN
        ),
        RecordingPoint(0.0102, 0.0, 741_000L, 3.0, elevationMeters = 800.0)
    )

    /** A footpath due north along longitude 0 under the whole [transferFixture]. */
    private fun northboundTrail(): TrailGraph {
        val nodes = (0..12).map { TrailGraphNode(it.toLong() + 1, it * 0.001, 0.0) }
        val edges = nodes.zipWithNext().mapIndexed { index, (from, to) ->
            TrailGraphEdge(TrailGraphEdgeId(1, index), from.id, to.id, lengthMeters = 0.0, highway = "path")
        }
        return TrailGraph(nodes, edges)
    }

    private fun corruptRecordDouble(file: File, recordIndex: Int, byteOffsetInRecord: Int, value: Double) {
        val bytes = file.readBytes()
        val offset = TrackJournalCodec.HEADER_BYTE_COUNT +
            recordIndex * TrackJournalCodec.RECORD_BYTE_COUNT +
            byteOffsetInRecord
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putDouble(offset, value)
        file.writeBytes(bytes)
    }

    @Test
    fun oneShotFlushFailureSchedulesBoundedRetryAndPersistsExactOnce() = runTest {
        val dir = tempFolder.newFolder("journal-one-shot-retry")
        val dispatcher = StandardTestDispatcher(testScheduler)
        val handleFactory = FaultyHandleFactory(remainingSyncFailures = 1)
        val journal = TrackJournal(
            directory = dir,
            clock = clock,
            ioDispatcher = dispatcher,
            handleFactory = handleFactory,
            flushScope = backgroundScope
        )
        val failures = mutableListOf<TrackJournalFlushFailure>()
        val collectJob = backgroundScope.launch(dispatcher) {
            journal.backgroundFlushFailures.toList(failures)
        }
        val sessionId = UUID.randomUUID().toString()
        val point = pointAt(offsetSeconds = 1L)
        journal.start(sessionId = sessionId, startedAtEpochMillis = clock.now().toEpochMilli())
        journal.append(point)
        runCurrent()

        val flushError = runCatching { journal.flush() }.exceptionOrNull()
        assertThat(flushError).isInstanceOf(TrackJournalException.Io::class.java)
        assertThat(handleFactory.syncAttempts).isEqualTo(1)
        assertThat(journal.journalFile.length()).isEqualTo(TrackJournalCodec.HEADER_BYTE_COUNT.toLong())

        clock.advanceBy(Duration.ofSeconds(60))
        advanceTimeBy(60_000L)
        runCurrent()

        assertThat(handleFactory.syncAttempts).isEqualTo(2)
        assertThat(journal.journalFile.length()).isEqualTo(
            (TrackJournalCodec.HEADER_BYTE_COUNT + TrackJournalCodec.RECORD_BYTE_COUNT).toLong()
        )
        assertThat(failures).isEmpty()

        val freshReader = TrackJournal(directory = dir, clock = clock, ioDispatcher = dispatcher)
        val loaded = checkNotNull(freshReader.loadSession())
        assertThat(loaded.metadata.sessionId).isEqualTo(sessionId)
        assertThat(loaded.points).hasSize(1)
        assertThat(loaded.points.single().timestampEpochMillis).isEqualTo(point.timestampEpochMillis)
        collectJob.cancel()
    }

    @Test
    fun sustainedFlushFailureStopsAfterBoundedRetriesAndPreservesPendingForRecovery() = runTest {
        val dir = tempFolder.newFolder("journal-sustained-failure")
        val dispatcher = StandardTestDispatcher(testScheduler)
        val handleFactory = FaultyHandleFactory(failAllSynchronizes = true)
        val journal = TrackJournal(
            directory = dir,
            clock = clock,
            ioDispatcher = dispatcher,
            handleFactory = handleFactory,
            flushScope = backgroundScope
        )
        val failures = mutableListOf<TrackJournalFlushFailure>()
        val collectJob = backgroundScope.launch(dispatcher) {
            journal.backgroundFlushFailures.toList(failures)
        }
        val sessionId = UUID.randomUUID().toString()
        val point = pointAt(offsetSeconds = 1L)
        journal.start(sessionId = sessionId, startedAtEpochMillis = clock.now().toEpochMilli())
        journal.append(point)
        runCurrent()

        val flushError = runCatching { journal.flush() }.exceptionOrNull()
        assertThat(flushError).isInstanceOf(TrackJournalException.Io::class.java)

        clock.advanceBy(Duration.ofSeconds(60))
        advanceTimeBy(60_000L)
        runCurrent()

        val expectedAttempts = 1 + TrackJournal.MAX_FLUSH_RETRY_ATTEMPTS
        assertThat(handleFactory.syncAttempts).isEqualTo(expectedAttempts)
        assertThat(failures).hasSize(1)

        // Full storage must not retry forever.
        clock.advanceBy(Duration.ofMinutes(5))
        advanceTimeBy(300_000L)
        runCurrent()
        assertThat(handleFactory.syncAttempts).isEqualTo(expectedAttempts)

        val readerDuringFailure = TrackJournal(directory = dir, clock = clock, ioDispatcher = dispatcher)
        assertThat(checkNotNull(readerDuringFailure.loadSession()).points).isEmpty()

        // Once storage recovers, pending records are still preserved and flush exact-once.
        assertThat(journal.isUnresolved(failures.single())).isTrue()
        handleFactory.failAllSynchronizes = false
        journal.flush()
        assertThat(journal.isUnresolved(failures.single())).isFalse()
        val readerAfterRecovery = TrackJournal(directory = dir, clock = clock, ioDispatcher = dispatcher)
        val recovered = checkNotNull(readerAfterRecovery.loadSession())
        assertThat(recovered.metadata.sessionId).isEqualTo(sessionId)
        assertThat(recovered.points).hasSize(1)
        assertThat(recovered.points.single().timestampEpochMillis).isEqualTo(point.timestampEpochMillis)
        collectJob.cancel()
    }

    @Test
    fun scheduledRetryCannotWriteIntoDiscardedOrSubsequentSession() = runTest {
        val dir = tempFolder.newFolder("journal-retry-session-isolation")
        val dispatcher = StandardTestDispatcher(testScheduler)
        val handleFactory = FaultyHandleFactory(remainingSyncFailures = 1)
        val journal = TrackJournal(
            directory = dir,
            clock = clock,
            ioDispatcher = dispatcher,
            handleFactory = handleFactory,
            flushScope = backgroundScope
        )
        journal.start(sessionId = "discarded-session", startedAtEpochMillis = clock.now().toEpochMilli())
        journal.append(pointAt(offsetSeconds = 1L))
        runCurrent()
        assertThat(runCatching { journal.flush() }.exceptionOrNull()).isInstanceOf(TrackJournalException.Io::class.java)

        clock.advanceBy(Duration.ofSeconds(1))
        advanceTimeBy(1_000L)
        journal.discard()
        clock.advanceBy(Duration.ofSeconds(60))
        advanceTimeBy(60_000L)
        runCurrent()

        assertThat(handleFactory.syncAttempts).isEqualTo(1)
        assertThat(journal.journalFile.exists()).isFalse()
        assertThat(journal.metadataFile.exists()).isFalse()

        // Repeat with an immediate subsequent session before the failed session's retry would fire.
        handleFactory.remainingSyncFailures = 1
        journal.start(sessionId = "old-session", startedAtEpochMillis = clock.now().toEpochMilli())
        journal.append(pointAt(offsetSeconds = 2L))
        runCurrent()
        assertThat(runCatching { journal.flush() }.exceptionOrNull()).isInstanceOf(TrackJournalException.Io::class.java)

        journal.discard()
        val nextPoint = pointAt(offsetSeconds = 10L)
        journal.start(sessionId = "new-session", startedAtEpochMillis = clock.now().toEpochMilli())
        journal.append(nextPoint)
        runCurrent()

        clock.advanceBy(Duration.ofSeconds(60))
        advanceTimeBy(60_000L)
        runCurrent()

        val freshReader = TrackJournal(directory = dir, clock = clock, ioDispatcher = dispatcher)
        val loaded = checkNotNull(freshReader.loadSession())
        assertThat(loaded.metadata.sessionId).isEqualTo("new-session")
        assertThat(loaded.points).hasSize(1)
        assertThat(loaded.points.single().timestampEpochMillis).isEqualTo(nextPoint.timestampEpochMillis)
    }

    @Test
    fun readTriggeredFlushFailureKeepsBoundedRetryScheduled() = runTest {
        val dir = tempFolder.newFolder("journal-read-flush-retry")
        val dispatcher = StandardTestDispatcher(testScheduler)
        val handleFactory = FaultyHandleFactory(remainingSyncFailures = 2)
        val journal = TrackJournal(
            directory = dir,
            clock = clock,
            ioDispatcher = dispatcher,
            handleFactory = handleFactory,
            flushScope = backgroundScope
        )
        val failures = mutableListOf<TrackJournalFlushFailure>()
        backgroundScope.launch(dispatcher) { journal.backgroundFlushFailures.toList(failures) }
        val point = pointAt(offsetSeconds = 1L)
        journal.start(sessionId = "read-session", startedAtEpochMillis = clock.now().toEpochMilli())
        journal.append(point)
        runCurrent()

        assertThat(runCatching { journal.flush() }.exceptionOrNull()).isInstanceOf(TrackJournalException.Io::class.java)
        assertThat(runCatching { journal.loadSession() }.exceptionOrNull())
            .isInstanceOf(TrackJournalException.Io::class.java)
        assertThat(handleFactory.syncAttempts).isEqualTo(2)

        clock.advanceBy(Duration.ofSeconds(60))
        advanceTimeBy(60_000L)
        runCurrent()

        assertThat(handleFactory.syncAttempts).isEqualTo(3)
        assertThat(failures).isEmpty()
        val loaded = checkNotNull(TrackJournal(dir, clock, dispatcher).loadSession())
        assertThat(loaded.points.map { it.timestampEpochMillis }).containsExactly(point.timestampEpochMillis)
    }

    @Test
    fun wallClockRollbackDoesNotDelayQuietFeedScheduledFlush() = runTest {
        val dir = tempFolder.newFolder("journal-wall-clock-rollback")
        val dispatcher = StandardTestDispatcher(testScheduler)
        val journal = TrackJournal(
            directory = dir,
            clock = clock,
            ioDispatcher = dispatcher,
            flushScope = backgroundScope
        )
        val initialInstant = clock.now()
        journal.start(sessionId = "rollback-session", startedAtEpochMillis = initialInstant.toEpochMilli())

        // Roll wall clock back by one hour without rewinding monotonic time.
        clock.set(initialInstant.minus(Duration.ofHours(1)))
        val point = pointAt(offsetSeconds = 1L)
        journal.append(point)
        runCurrent()
        assertThat(journal.journalFile.length()).isEqualTo(TrackJournalCodec.HEADER_BYTE_COUNT.toLong())

        clock.advanceBy(Duration.ofMillis(TrackJournal.MAX_FLUSH_INTERVAL_MILLIS))
        advanceTimeBy(TrackJournal.MAX_FLUSH_INTERVAL_MILLIS)
        runCurrent()

        val freshReader = TrackJournal(directory = dir, clock = clock, ioDispatcher = dispatcher)
        val loaded = checkNotNull(freshReader.loadSession())
        assertThat(loaded.points).hasSize(1)
        assertThat(loaded.metadata.lastUpdatedAtEpochMillis).isEqualTo(clock.now().toEpochMilli())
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

    private class FaultyHandleFactory(
        var failNextSynchronize: Boolean = false,
        var remainingSyncFailures: Int = 0,
        var failAllSynchronizes: Boolean = false
    ) : TrackJournalHandleFactory {
        var syncAttempts: Int = 0
            private set

        override fun open(file: File): TrackJournalHandle {
            val delegate = FileTrackJournalHandle(file)
            return object : TrackJournalHandle {
                override fun seekToEnd(): Long = delegate.seekToEnd()

                override fun write(bytes: ByteArray) = delegate.write(bytes)

                override fun synchronize() {
                    syncAttempts += 1
                    val failureMessage = when {
                        failAllSynchronizes -> "Injected sustained fsync failure"
                        remainingSyncFailures > 0 -> {
                            remainingSyncFailures -= 1
                            "Injected transient fsync failure"
                        }
                        failNextSynchronize -> {
                            failNextSynchronize = false
                            "Injected fsync failure"
                        }
                        else -> null
                    }
                    if (failureMessage != null) throw IOException(failureMessage)
                    delegate.synchronize()
                }

                override fun truncate(length: Long) = delegate.truncate(length)

                override fun close() = delegate.close()
            }
        }
    }
}
