package app.openhikes.core.location

import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.data.RecordingDraftPlacesJournal
import app.openhikes.core.model.GpxWaypoint
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RecordingPauseInterval
import app.openhikes.core.model.RecordingPoint
import app.openhikes.core.model.RecordingPointFlags
import app.openhikes.core.model.TrackJournalMetadata
import app.openhikes.core.model.TrackJournalSession
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/**
 * Append-only, crash-safe track journal writing fixed-width binary track points (`recording.otrk`)
 * alongside an atomic JSON metadata file (`recording.json`). A separate bounded file holds the
 * current session’s GPX waypoints. GPS batches never rewrite it.
 *
 * Every time in it is on the hike clock, which [clock] is in the app, and the metadata marks that
 * clock at each write ([TrackJournalMetadata.clockMark]), so a recovery carries the same one on.
 */
@Suppress("TooManyFunctions")
class TrackJournal(
    val directory: File,
    private val clock: OpenHikesClock,
    private val ioDispatcher: CoroutineDispatcher,
    private val handleFactory: TrackJournalHandleFactory = TrackJournalHandleFactory { file ->
        FileTrackJournalHandle(file)
    },
    private val flushScope: CoroutineScope? = null,
    /** Deletes one journal file; replaced only by tests that make a deletion fail. */
    private val deleteFile: (File) -> Boolean = File::delete
) : RecordingDraftPlacesJournal {
    val journalFile: File = File(directory, JOURNAL_FILE_NAME)
    val metadataFile: File = File(directory, METADATA_FILE_NAME)
    private val seenFile: File = File(directory, SEEN_FILE_NAME)

    private val placesFile = RecordingJournalPlaces(directory)
    private val mutex = Mutex()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val flushFailureFlow = MutableSharedFlow<TrackJournalFlushFailure>(
        extraBufferCapacity = FLUSH_FAILURE_BUFFER_CAPACITY
    )

    /**
     * Writes that failed after their bounded retries ([MAX_FLUSH_RETRY_ATTEMPTS]), whatever asked for
     * them. Each is tied to its session and batch: ask [isUnresolved] before acting on one, since a
     * later write may already have saved the batch.
     */
    val backgroundFlushFailures: Flow<TrackJournalFlushFailure> = flushFailureFlow.asSharedFlow()

    private var fileHandle: TrackJournalHandle? = null
    private var committedByteCount: Long = 0L
    private var hasTornTail: Boolean = false
    private var pendingBreakOnNextAppend: Boolean = false
    private val pending = ArrayList<RecordingPoint>()
    private var metadata: TrackJournalMetadata? = null
    private var lastFlushAtMonotonicMillis: Long? = null
    private var scheduledFlushJob: Job? = null
    private var sessionGeneration: Long = 0L
    private var scheduledFlushGeneration: Long = 0L
    private var consecutiveFlushFailures: Int = 0
    private var savedBatchCount: Long = 0L

    /**
     * Opens a new session [sessionId], replacing whatever the journal held, but never a session not
     * yet in the hike library ([holdsUnsavedSession]): that fails with [TrackJournalException.Io]
     * and leaves the journal as it was, so only its save or a discard ([discard]) makes room.
     */
    suspend fun start(
        sessionId: String,
        startedAtEpochMillis: Long,
        title: String? = null,
        carryingPoints: List<RecordingPoint> = emptyList()
    ) = mutex.withLock {
        withContext(ioDispatcher) {
            if (holdsUnsavedSessionInternal()) {
                throw TrackJournalException.Io("An unsaved recording waits in the journal")
            }
            runIo {
                closeHandleQuietly()
                directory.mkdirs()
                // The track goes first: a settled sidecar left alone still proves what it was.
                if (!deleteIfPresent(journalFile)) {
                    throw TrackJournalException.Io("Failed to delete previous track journal file")
                }
                if (!deleteIfPresent(metadataFile)) {
                    throw TrackJournalException.Io("Failed to delete previous journal metadata file")
                }

                val mark = clock.mark()
                val newMetadata = TrackJournalMetadata(
                    sessionId = sessionId,
                    startedAtEpochMillis = startedAtEpochMillis,
                    endedAtEpochMillis = null,
                    lastUpdatedAtEpochMillis = mark.epochMillis,
                    pausedIntervals = emptyList(),
                    title = title,
                    clockMark = mark
                )
                var committed = false
                try {
                    // Stage metadata as starting first so a crash before both files are committed
                    // leaves a proven interrupted brand-new start rather than an ambiguous lone file.
                    writeMetadata(newMetadata.copy(isStarting = true))
                    val initialBytes = if (carryingPoints.isEmpty()) {
                        TrackJournalCodec.encodeHeader(sessionId, startedAtEpochMillis)
                    } else {
                        TrackJournalCodec.encodeHeader(sessionId, startedAtEpochMillis) +
                            TrackJournalCodec.encodePoints(carryingPoints)
                    }
                    writeAtomicFile(journalFile, initialBytes)
                    val newHandle = handleFactory.open(journalFile)
                    fileHandle = newHandle
                    committedByteCount = newHandle.seekToEnd()
                    hasTornTail = false
                    pendingBreakOnNextAppend = false
                    sessionGeneration += 1
                    consecutiveFlushFailures = 0

                    metadata = newMetadata
                    pending.clear()
                    lastFlushAtMonotonicMillis = clock.monotonicMillis()
                    cancelScheduledFlush()
                    writeMetadata(newMetadata)
                    placesFile.initialize(newMetadata)
                    committed = true
                } finally {
                    if (!committed) cleanupAbortedStart()
                }
            }
        }
    }

    suspend fun append(point: RecordingPoint) = mutex.withLock {
        withContext(ioDispatcher) {
            runIo {
                val wasEmpty = pending.isEmpty()
                val pointToAppend = if (pendingBreakOnNextAppend) {
                    pendingBreakOnNextAppend = false
                    point.copy(flags = point.flags or RecordingPointFlags.RESUMED)
                } else {
                    point
                }
                pending.add(pointToAppend)
                val nowMonotonicMillis = clock.monotonicMillis()
                val elapsedMillis = lastFlushAtMonotonicMillis?.let { (nowMonotonicMillis - it).coerceAtLeast(0L) }
                    ?: Long.MAX_VALUE
                when {
                    pending.size >= BATCH_SIZE || elapsedMillis >= MAX_FLUSH_INTERVAL_MILLIS -> flushInternal()
                    wasEmpty || scheduledFlushJob?.isActive != true -> {
                        val remainingMillis = (MAX_FLUSH_INTERVAL_MILLIS - elapsedMillis)
                            .coerceIn(1L, MAX_FLUSH_INTERVAL_MILLIS)
                        scheduleFlush(remainingMillis)
                    }
                }
            }
        }
    }

    /** Pauses, or with a pause already open leaves it as it is, [byHiker] from now on if so asked. */
    suspend fun pause(atEpochMillis: Long, byHiker: Boolean = false) = mutex.withLock {
        withContext(ioDispatcher) {
            runIo { pauseInternal(atEpochMillis, byHiker) }
        }
    }

    suspend fun pauseDiscardingPointsAfter(atEpochMillis: Long, cutoffEpochMillis: Long) = mutex.withLock {
        withContext(ioDispatcher) {
            runIo {
                flushInternal()
                discardRecordsAfter(cutoffEpochMillis)
                pauseInternal(atEpochMillis)
            }
        }
    }

    suspend fun resume(atEpochMillis: Long) = mutex.withLock {
        withContext(ioDispatcher) {
            runIo {
                flushInternal()
                val current = metadata ?: throw TrackJournalException.Io("No recording session is open.")
                val intervals = current.pausedIntervals.toMutableList()
                val lastIdx = intervals.lastIndex
                if (lastIdx >= 0 && intervals[lastIdx].endedAtEpochMillis == null) {
                    intervals[lastIdx] = intervals[lastIdx].copy(endedAtEpochMillis = atEpochMillis)
                }
                val updated = current.copy(
                    pausedIntervals = intervals,
                    endedAtEpochMillis = null,
                    customName = null
                ).updatedNow()
                metadata = updated
                writeMetadata(updated)
            }
        }
    }

    suspend fun finish(atEpochMillis: Long, title: String? = null, customName: String? = null) = mutex.withLock {
        withContext(ioDispatcher) {
            runIo {
                flushInternal()
                val current = metadata ?: throw TrackJournalException.Io("No recording session is open.")
                val intervals = current.pausedIntervals.toMutableList()
                val lastIdx = intervals.lastIndex
                if (lastIdx >= 0 && intervals[lastIdx].endedAtEpochMillis == null) {
                    intervals[lastIdx] = intervals[lastIdx].copy(endedAtEpochMillis = atEpochMillis)
                }
                val updated = current.copy(
                    pausedIntervals = intervals,
                    endedAtEpochMillis = atEpochMillis,
                    title = title ?: current.title,
                    customName = customName
                ).updatedNow()
                metadata = updated
                writeMetadata(updated)
                closeHandle()
            }
        }
    }

    /**
     * Names the session [title] in its metadata, atomically and leaving everything else as it is:
     * the name a stopped recording kept for a later save takes then ([KeptRecording]).
     */
    suspend fun retitle(title: String) = mutex.withLock {
        withContext(ioDispatcher) {
            runIo {
                val current = metadata ?: throw TrackJournalException.Io("No recording session is open.")
                if (current.title != title) {
                    val updated = current.copy(title = title)
                    metadata = updated
                    writeMetadata(updated)
                }
            }
        }
    }

    suspend fun flush() = mutex.withLock {
        withContext(ioDispatcher) {
            runIo { flushInternal() }
        }
    }

    /** Whether [failure] still describes this session's pending batch, which no write has saved since. */
    internal suspend fun isUnresolved(failure: TrackJournalFlushFailure): Boolean = mutex.withLock {
        failure.sessionGeneration == sessionGeneration &&
            failure.savedBatchCount == savedBatchCount &&
            pending.isNotEmpty() &&
            fileHandle != null
    }

    internal suspend fun hasPendingRetry(): Boolean = mutex.withLock {
        pending.isNotEmpty() && scheduledFlushJob?.isActive == true
    }

    /** Whether any journal file may be on disk, without reading it: only proven absence says no. */
    suspend fun hasSession(): Boolean = mutex.withLock {
        withContext(ioDispatcher) {
            presenceOf(journalFile) != FilePresence.ABSENT || presenceOf(metadataFile) != FilePresence.ABSENT
        }
    }

    /**
     * Whether the journal holds a session that is not yet in the hike library: one under way, one
     * stopped and waiting to be saved, or an incomplete or unreadable pair, which counts as unsaved.
     * Only a positively absent pair, or a remnant whose metadata proves it was saved, intentionally
     * discarded, or an interrupted brand-new start ([TrackJournalMetadata.isSettled]), is not, and
     * then only while any track beside that metadata carries the same session's header. A file the
     * process cannot even look up (a denied directory, a storage error) is never taken as absent.
     */
    suspend fun holdsUnsavedSession(): Boolean = mutex.withLock {
        withContext(ioDispatcher) { holdsUnsavedSessionInternal() }
    }

    /** The session on disk that is neither stopped nor settled, or `null` without one that can be read. */
    internal suspend fun openSession(): TrackJournalMetadata? = mutex.withLock {
        withContext(ioDispatcher) {
            readMetadataOrNull()?.takeUnless { it.isSettled || it.endedAtEpochMillis != null }
        }
    }

    /** Notes that the hiker saw the [openSession] standing still on the recording screen, as it is now. */
    internal suspend fun markOpenSessionSeen() {
        val session = openSession() ?: return
        withContext(ioDispatcher) { runCatching { seenFile.writeText(session.seenMark) } }
    }

    /** Whether the hiker saw [session] standing still, and nothing was written to it since. */
    internal suspend fun wasSeen(session: TrackJournalMetadata): Boolean = withContext(ioDispatcher) {
        runCatching { seenFile.readText() }.getOrNull() == session.seenMark
    }

    private val TrackJournalMetadata.seenMark: String
        get() = "$sessionId $lastUpdatedAtEpochMillis"

    private fun readMetadataOrNull(): TrackJournalMetadata? = runCatching {
        json.decodeFromString(TrackJournalMetadata.serializer(), metadataFile.readText())
    }.getOrNull()

    private fun holdsUnsavedSessionInternal(): Boolean {
        val journalPresence = presenceOf(journalFile)
        val metadataPresence = presenceOf(metadataFile)
        if (journalPresence == FilePresence.ABSENT && metadataPresence == FilePresence.ABSENT) return false
        val onDiskMeta = if (metadataPresence == FilePresence.PRESENT && journalPresence != FilePresence.UNKNOWN) {
            readMetadataOrNull()
        } else {
            null
        }
        val trackIsItsOwn = onDiskMeta != null &&
            (journalPresence == FilePresence.ABSENT || trackHeaderMatches(journalFile, onDiskMeta))
        return !(onDiskMeta?.isSettled == true && trackIsItsOwn)
    }

    /**
     * Marks the session [sessionId] on disk as saved into the hike library, atomically, before the
     * journal is deleted: if the deletion then fails, the next launch lets go of the journal rather
     * than save it again over whatever the hiker did to the hike since (a deletion above all).
     */
    suspend fun markSaved(sessionId: String): Unit = mutex.withLock {
        withContext(ioDispatcher) {
            runIo {
                val onDisk = json.decodeFromString(TrackJournalMetadata.serializer(), metadataFile.readText())
                if (onDisk.sessionId != sessionId) {
                    throw TrackJournalException.Io("The journal holds another session")
                }
                if (onDisk.discardedAtEpochMillis != null || onDisk.isStarting) {
                    throw TrackJournalException.Io("The journal no longer holds this session")
                }
                val updated = onDisk.copy(savedAtEpochMillis = clock.now().toEpochMilli())
                if (metadata?.sessionId == sessionId) metadata = updated
                writeMetadata(updated)
                // The authoritative saved mark still stands if cleanup has to be retried.
                runCatching { placesFile.clear() }
            }
        }
    }

    override suspend fun replace(hikeId: HikeId, places: List<GpxWaypoint>?): Result<Boolean> = mutex.withLock {
        withContext(ioDispatcher) { placesFile.replace(hikeId, places, metadata, metadataFile) }
    }

    suspend fun loadSession(): TrackJournalSession? = mutex.withLock {
        withContext(ioDispatcher) {
            runIo {
                if (fileHandle != null) {
                    flushInternal()
                }
                val journalPresence = presenceOf(journalFile)
                val metadataPresence = presenceOf(metadataFile)
                if (journalPresence == FilePresence.ABSENT && metadataPresence == FilePresence.ABSENT) {
                    return@runIo null
                }
                if (journalPresence == FilePresence.UNKNOWN || metadataPresence == FilePresence.UNKNOWN) {
                    throw TrackJournalException.Io("The journal files cannot be looked up")
                }
                if (metadataPresence == FilePresence.ABSENT) {
                    throw TrackJournalException.Io("Missing journal metadata file")
                }
                val loadedMeta = json.decodeFromString(TrackJournalMetadata.serializer(), metadataFile.readText())
                if (journalPresence == FilePresence.ABSENT) {
                    if (loadedMeta.isSettled) {
                        return@runIo TrackJournalSession(metadata = loadedMeta, points = emptyList())
                    }
                    throw TrackJournalException.Io("Missing track journal file")
                }
                // A settled sidecar speaks only for its own track: another session's, or one whose
                // header cannot be read, fails here and is kept.
                TrackJournalSession(
                    metadata = loadedMeta,
                    points = decodeValidatedPoints(journalFile, loadedMeta),
                    sharePlaces = if (loadedMeta.isSettled) null else placesFile.read(loadedMeta)
                )
            }
        }
    }

    suspend fun reopenForAppending() = mutex.withLock {
        withContext(ioDispatcher) {
            runIo {
                if (fileHandle != null) return@runIo
                if (presenceOf(journalFile) != FilePresence.PRESENT ||
                    presenceOf(metadataFile) != FilePresence.PRESENT
                ) {
                    throw TrackJournalException.Io("Missing journal files for recovery")
                }
                val reopenedMeta = json.decodeFromString(TrackJournalMetadata.serializer(), metadataFile.readText())
                if (reopenedMeta.isSettled) {
                    // Saved, discarded or never started: nothing may be appended to it again.
                    throw TrackJournalException.Io("The journal no longer holds an unsaved recording")
                }
                val journalBytes = journalFile.readBytes()
                val header = TrackJournalCodec.decodeHeader(journalBytes)
                if (!TrackJournalCodec.headerMatchesMetadata(
                        header,
                        reopenedMeta.sessionId,
                        reopenedMeta.startedAtEpochMillis
                    )
                ) {
                    throw TrackJournalException.InvalidHeader("Journal header does not match metadata")
                }

                val handle = handleFactory.open(journalFile)
                try {
                    val fileSize = handle.seekToEnd()
                    val completeSize = TrackJournalCodec.HEADER_BYTE_COUNT +
                        TrackJournalCodec.pointCount(fileSize).toLong() * TrackJournalCodec.RECORD_BYTE_COUNT
                    val tornTail = fileSize != completeSize
                    val recoveredMeta = if (
                        tornTail && TrackJournalCodec.decodeIndexedRecords(journalBytes).isNotEmpty()
                    ) {
                        // Remember the gap before erasing the bytes that prove it existed.
                        reopenedMeta.copy(tornTailBreakOffset = completeSize).also(::writeMetadata)
                    } else {
                        reopenedMeta
                    }
                    if (tornTail) handle.truncate(completeSize)
                    committedByteCount = completeSize
                    hasTornTail = false
                    // If the first point was already synced, its break flag is already on disk.
                    pendingBreakOnNextAppend = recoveredMeta.tornTailBreakOffset == committedByteCount
                    fileHandle = handle
                    metadata = recoveredMeta
                    sessionGeneration += 1
                    consecutiveFlushFailures = 0
                    lastFlushAtMonotonicMillis = clock.monotonicMillis()
                } catch (error: IOException) {
                    runCatching { handle.close() }
                    throw error
                } catch (error: SecurityException) {
                    runCatching { handle.close() }
                    throw error
                }
            }
        }
    }

    suspend fun discard() = mutex.withLock {
        withContext(ioDispatcher) {
            runIo { discardInternal() }
        }
    }

    suspend fun discardIfSessionIs(sessionId: String) = mutex.withLock {
        withContext(ioDispatcher) {
            runIo {
                if (metadata?.sessionId == sessionId) {
                    discardInternal()
                }
            }
        }
    }

    suspend fun close() = mutex.withLock {
        withContext(ioDispatcher) {
            runIo {
                flushInternal()
                closeHandle()
            }
        }
    }

    private fun pauseInternal(atEpochMillis: Long, byHiker: Boolean = false) {
        flushInternal()
        val current = metadata ?: throw TrackJournalException.Io("No recording session is open.")
        val intervals = current.pausedIntervals.toMutableList()
        if (intervals.isEmpty() || intervals.last().endedAtEpochMillis != null) {
            intervals.add(RecordingPauseInterval(startedAtEpochMillis = atEpochMillis, isByHiker = byHiker))
        } else if (byHiker) {
            intervals += intervals.removeAt(intervals.lastIndex).copy(isByHiker = true)
        }
        val updated = current.copy(pausedIntervals = intervals).updatedNow()
        metadata = updated
        writeMetadata(updated)
    }

    private fun TrackJournalMetadata.updatedNow(): TrackJournalMetadata = clock.mark().let { mark ->
        copy(lastUpdatedAtEpochMillis = mark.epochMillis, clockMark = mark)
    }

    /**
     * Writes the pending batch. A failure that leaves it pending in an open session schedules a
     * bounded retry whichever caller asked, so no failed write leaves fixes in memory with no writer
     * scheduled; once the retries run out, it is reported on [backgroundFlushFailures].
     */
    private fun flushInternal(fromScheduledFlush: Boolean = false) {
        if (fromScheduledFlush) {
            scheduledFlushJob = null
        } else {
            cancelScheduledFlush()
        }
        if (pending.isEmpty()) return
        val handle = fileHandle ?: throw TrackJournalException.Io("The recording journal is closed.")
        val bytes = TrackJournalCodec.encodePoints(pending)
        appendRecordsSchedulingRetry(bytes, handle)
        pending.clear()
        consecutiveFlushFailures = 0
        savedBatchCount += 1
        lastFlushAtMonotonicMillis = clock.monotonicMillis()
        metadata?.let { current ->
            val updated = current.copy(tornTailBreakOffset = null).updatedNow()
            metadata = updated
            writeMetadata(updated)
        }
    }

    private fun appendRecordsSchedulingRetry(bytes: ByteArray, handle: TrackJournalHandle) {
        try {
            appendRecords(bytes, handle)
        } catch (error: IOException) {
            onFlushFailure(TrackJournalException.Io(error.message ?: "Journal IO failed", error))
            throw error
        } catch (error: SecurityException) {
            onFlushFailure(TrackJournalException.Io(error.message ?: "Journal access denied", error))
            throw error
        }
    }

    private fun onFlushFailure(error: TrackJournalException) {
        if (pending.isEmpty() || fileHandle == null) return
        val attempt = consecutiveFlushFailures + 1
        consecutiveFlushFailures = attempt
        if (attempt <= MAX_FLUSH_RETRY_ATTEMPTS && flushScope != null) {
            scheduleFlush(retryDelayMillis(attempt))
        } else {
            flushFailureFlow.tryEmit(TrackJournalFlushFailure(error, sessionGeneration, savedBatchCount))
        }
    }

    private fun retryDelayMillis(attempt: Int): Long =
        FLUSH_RETRY_BASE_DELAY_MILLIS * (1L shl (attempt - 1).coerceAtLeast(0))

    private fun scheduleFlush(delayMillis: Long) {
        val targetScope = flushScope ?: return
        scheduledFlushJob?.cancel()
        val expectedSessionGeneration = sessionGeneration
        val expectedFlushGeneration = ++scheduledFlushGeneration
        scheduledFlushJob = targetScope.launch {
            delay(delayMillis)
            runScheduledFlush(
                expectedSessionGeneration = expectedSessionGeneration,
                expectedFlushGeneration = expectedFlushGeneration
            )
        }
    }

    private suspend fun runScheduledFlush(expectedSessionGeneration: Long, expectedFlushGeneration: Long) {
        mutex.withLock {
            withContext(ioDispatcher) {
                currentCoroutineContext().ensureActive()
                if (
                    sessionGeneration != expectedSessionGeneration ||
                    scheduledFlushGeneration != expectedFlushGeneration
                ) {
                    return@withContext
                }
                if (pending.isEmpty() || fileHandle == null) {
                    scheduledFlushJob = null
                    return@withContext
                }
                try {
                    runIo { flushInternal(fromScheduledFlush = true) }
                } catch (_: TrackJournalException) {
                    // flushInternal scheduled the next retry, or reported the exhausted batch.
                }
            }
        }
    }

    private fun cancelScheduledFlush() {
        scheduledFlushGeneration += 1
        scheduledFlushJob?.cancel()
        scheduledFlushJob = null
    }

    private fun appendRecords(bytes: ByteArray, handle: TrackJournalHandle) {
        if (hasTornTail) {
            handle.truncate(committedByteCount)
            hasTornTail = false
        }
        try {
            handle.write(bytes)
            handle.synchronize()
        } catch (error: IOException) {
            try {
                handle.truncate(committedByteCount)
            } catch (_: IOException) {
                hasTornTail = true
            }
            throw error
        } catch (error: SecurityException) {
            try {
                handle.truncate(committedByteCount)
            } catch (_: IOException) {
                hasTornTail = true
            }
            throw error
        }
        committedByteCount += bytes.size
    }

    private fun discardRecordsAfter(cutoffEpochMillis: Long) {
        val handle = fileHandle ?: throw TrackJournalException.Io("The recording journal is closed.")
        val bytes = journalFile.readBytes()
        val decoded = TrackJournalCodec.decodeIndexedRecords(bytes)
        val firstDiscardedPosition = decoded.indexOfFirst { it.point.timestampEpochMillis > cutoffEpochMillis }
        if (firstDiscardedPosition < 0) return

        val cutPhysicalIndex = decoded[firstDiscardedPosition].physicalIndex
        // A discarded record may hold the only break the decoder found after an unreadable slot,
        // which is discarded too; the next retained record takes that break over.
        val kept = ByteArrayOutputStream()
        var carriedBreak = false
        for (position in firstDiscardedPosition until decoded.size) {
            val point = decoded[position].point
            if (point.timestampEpochMillis <= cutoffEpochMillis) {
                val retained = if (carriedBreak) {
                    point.copy(flags = point.flags or RecordingPointFlags.RESUMED)
                } else {
                    point
                }
                carriedBreak = false
                kept.write(TrackJournalCodec.encodePoint(retained))
            } else if (point.hasFlag(RecordingPointFlags.RESUMED)) {
                carriedBreak = true
            }
        }
        val cutOffset = TrackJournalCodec.HEADER_BYTE_COUNT +
            cutPhysicalIndex.toLong() * TrackJournalCodec.RECORD_BYTE_COUNT
        handle.truncate(cutOffset)
        committedByteCount = cutOffset
        hasTornTail = false
        val keptBytes = kept.toByteArray()
        if (keptBytes.isEmpty()) {
            handle.synchronize()
        } else {
            appendRecords(keptBytes, handle)
        }
    }

    /**
     * Lets go of the session in memory first, so later writes cannot undo the discard, then marks
     * it discarded on disk. Removes the track before cleaning up its waypoint copy, and removes
     * the settled metadata last so a later launch can retry incomplete cleanup.
     */
    private fun discardInternal() {
        cancelScheduledFlush()
        val handle = fileHandle
        resetOpenSession()
        handle?.close()
        markMetadataDiscarded()
        if (!deleteIfPresent(journalFile)) {
            throw TrackJournalException.Io("Failed to delete track journal file")
        }
        placesFile.clear()
        runCatching { deleteIfPresent(seenFile) }
        if (!deleteIfPresent(metadataFile)) {
            throw TrackJournalException.Io("Failed to delete journal metadata file")
        }
    }

    private fun markMetadataDiscarded() {
        val onDisk = readMetadataOrNull()?.takeUnless { it.isSettled } ?: return
        // A failed mark still lets the deletions run: each leaves the pair no more restorable.
        runCatching {
            writeMetadata(onDisk.copy(discardedAtEpochMillis = clock.now().toEpochMilli()))
        }
    }

    /**
     * Undoes a start that never committed. The staging metadata ([TrackJournalMetadata.isStarting])
     * proves the track beside it was never a recording, so it goes only once the track is gone.
     */
    private fun cleanupAbortedStart() {
        closeHandleQuietly()
        resetOpenSession()
        val trackGone = runCatching { deleteIfPresent(journalFile) }.getOrDefault(false)
        if (trackGone) runCatching { deleteIfPresent(metadataFile) }
    }

    private fun resetOpenSession() {
        sessionGeneration += 1
        fileHandle = null
        pending.clear()
        metadata = null
        lastFlushAtMonotonicMillis = null
        committedByteCount = 0L
        hasTornTail = false
        pendingBreakOnNextAppend = false
        consecutiveFlushFailures = 0
    }

    /** `true` once [file] is proven absent, deleting it first if it is there. */
    private fun deleteIfPresent(file: File): Boolean {
        if (presenceOf(file) == FilePresence.ABSENT) return true
        deleteFile(file)
        return presenceOf(file) == FilePresence.ABSENT
    }

    private fun writeMetadata(targetMetadata: TrackJournalMetadata) {
        val encoded = json.encodeToString(TrackJournalMetadata.serializer(), targetMetadata)
        writeAtomicFile(metadataFile, encoded.toByteArray(Charsets.UTF_8))
    }

    private fun closeHandle() {
        cancelScheduledFlush()
        sessionGeneration += 1
        fileHandle?.close()
        fileHandle = null
        pendingBreakOnNextAppend = false
    }

    private fun closeHandleQuietly() {
        cancelScheduledFlush()
        sessionGeneration += 1
        runCatching { fileHandle?.close() }
        fileHandle = null
        pendingBreakOnNextAppend = false
    }

    companion object {
        const val JOURNAL_FILE_NAME = "recording.otrk"
        const val METADATA_FILE_NAME = "recording.json"
        private const val SEEN_FILE_NAME = "recording.seen"
        const val BATCH_SIZE = 10
        const val MAX_FLUSH_INTERVAL_MILLIS = 5_000L
        const val MAX_FLUSH_RETRY_ATTEMPTS = 3
        const val FLUSH_RETRY_BASE_DELAY_MILLIS = MAX_FLUSH_INTERVAL_MILLIS
        private const val FLUSH_FAILURE_BUFFER_CAPACITY = 4
    }
}

private inline fun <T> runIo(block: () -> T): T = try {
    block()
} catch (journalError: TrackJournalException) {
    throw journalError
} catch (error: IOException) {
    throw TrackJournalException.Io(error.message ?: "Journal IO failed", error)
} catch (error: SecurityException) {
    throw TrackJournalException.Io(error.message ?: "Journal access denied", error)
} catch (error: SerializationException) {
    throw TrackJournalException.Io(error.message ?: "Corrupt journal metadata", error)
} catch (error: IllegalArgumentException) {
    throw TrackJournalException.Io(error.message ?: "Invalid journal data", error)
}

/**
 * A journal write that failed after its bounded retries, tied to the session and batch it could not
 * save, so a late delivery is never taken for a batch a later write saved ([TrackJournal.isUnresolved]).
 */
class TrackJournalFlushFailure internal constructor(
    val error: TrackJournalException,
    internal val sessionGeneration: Long,
    internal val savedBatchCount: Long
)
