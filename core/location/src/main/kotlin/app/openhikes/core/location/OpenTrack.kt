package app.openhikes.core.location

import app.openhikes.core.model.RecordingPoint
import app.openhikes.core.model.RecordingPointFlags
import java.io.Closeable
import java.io.File
import java.io.IOException

/**
 * The track file of the session under way, and the points on their way into it. [TrackJournal] says
 * when to write; nothing here is let go of by a write or a read that fails: it waits for the next.
 */
internal class OpenTrack(private val file: File, private val handle: TrackJournalHandle) : Closeable {
    /** How much of the file is the session's. With [hasTornTail] the rest goes at the next write. */
    var byteCount: Long = 0L
        private set
    private var hasTornTail: Boolean = false
    private val waiting = ArrayList<RecordingPoint>()
    private var waitingCut: WaitingCut? = null

    /** How many of [waiting] were taken before the resume that the rest is held back for ([holdFromHere]). */
    private var countBeforeResume: Int? = null

    /** The next point begins a segment, for one before it was lost. */
    var breaksBeforeNext: Boolean = false

    val waitingCount: Int get() = waiting.size

    val hasUnwritten: Boolean get() = waiting.isNotEmpty() || hasTornTail || waitingCut != null

    fun seekToEnd(): Long = handle.seekToEnd().also { byteCount = it }

    /** Cuts the file to [newByteCount] at once. */
    fun truncate(newByteCount: Long) {
        handle.truncate(newByteCount)
        byteCount = newByteCount
    }

    fun add(point: RecordingPoint) {
        waiting += if (breaksBeforeNext) point.copy(flags = point.flags or RecordingPointFlags.RESUMED) else point
        breaksBeforeNext = false
    }

    /** Holds back every point added from now on, until [release]. */
    fun holdFromHere() {
        if (countBeforeResume == null) countBeforeResume = waiting.size
    }

    fun release() {
        countBeforeResume = null
    }

    /**
     * Takes back every point so far after [cutoffEpochMillis]: from memory at once if the file can be
     * read, which says where they begin, else with the next write or read. Should another cut wait
     * already, only this one is made; the retries run out long before a hiker stands still for a second.
     */
    fun cutAfter(cutoffEpochMillis: Long) {
        waitingCut = WaitingCut(cutoffEpochMillis, waiting.size)
    }

    /** Writes and syncs what waits and is not held back; `false` with nothing to write. */
    fun write(): Boolean {
        makeWaitingCut()
        val count = countBeforeResume ?: waiting.size
        if (count == 0 && !hasTornTail) return false
        append(TrackJournalCodec.encodePoints(waiting.subList(0, count)))
        waiting.subList(0, count).clear()
        if (countBeforeResume != null) countBeforeResume = 0
        return true
    }

    /** Every point of the session, written or waiting. */
    fun points(): List<RecordingPoint> {
        makeWaitingCut()
        return TrackJournalCodec.decodeRecords(bytesWith(waiting))
    }

    override fun close() = handle.close()

    private fun append(bytes: ByteArray) {
        if (hasTornTail) handle.truncate(byteCount)
        // Until the disk has all of it: a failed write is rolled back at once if it can be, and before the next.
        hasTornTail = true
        try {
            handle.write(bytes)
            handle.synchronize()
        } catch (error: IOException) {
            runCatching { handle.truncate(byteCount) }
            throw error
        } catch (error: SecurityException) {
            runCatching { handle.truncate(byteCount) }
            throw error
        }
        hasTornTail = false
        byteCount += bytes.size
    }

    /** The track as the file will be once [points] are written too. */
    private fun bytesWith(points: List<RecordingPoint>): ByteArray {
        val written = file.readBytes()
        if (written.size < byteCount) throw IOException("The track file lost what was written to it")
        return written.copyOf(byteCount.toInt()) + TrackJournalCodec.encodePoints(points)
    }

    private fun makeWaitingCut() {
        val cut = waitingCut ?: return
        val taken = waiting.subList(0, cut.waitingCount)
        val found = TrackJournalCodec.decodeIndexedRecords(bytesWith(taken)).cutAfter(cut.cutoffEpochMillis)
        waitingCut = null
        if (found == null) return
        val writtenCount = TrackJournalCodec.pointCount(byteCount)
        if (found.physicalIndex < writtenCount) {
            byteCount = TrackJournalCodec.HEADER_BYTE_COUNT +
                found.physicalIndex.toLong() * TrackJournalCodec.RECORD_BYTE_COUNT
            hasTornTail = true
        }
        val leftCount = (found.physicalIndex - writtenCount).coerceAtLeast(0)
        taken.subList(leftCount, taken.size).clear()
        waiting.addAll(leftCount, found.retained)
        countBeforeResume = countBeforeResume?.let { count ->
            // A resume after the cut stays behind what it leaves; before it, all that it leaves is held back.
            if (count < cut.waitingCount) {
                count.coerceAtMost(leftCount)
            } else {
                count - cut.waitingCount + leftCount + found.retained.size
            }
        }
    }

    /** [waitingCount] of the points that waited when it was asked for; those added since are not its. */
    private class WaitingCut(val cutoffEpochMillis: Long, val waitingCount: Int)
}
