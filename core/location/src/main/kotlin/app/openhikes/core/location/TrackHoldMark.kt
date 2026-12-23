package app.openhikes.core.location

import app.openhikes.core.model.TrackJournalMetadata
import java.io.File
import java.io.FileNotFoundException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Since when a recording [isHeld] still by the hiker, or goes on; one that paused by itself may do that too. */
internal data class RecordingHold(val boundaryCount: Int, val atEpochMillis: Long, val isHeld: Boolean)

/**
 * The last pause, resume or stop that the journal's metadata file could not take ([TrackJournal]), put
 * into a part of the track file's header that nothing else uses. A full phone has no room for the new
 * copy each write of the metadata makes, but it overwrites these few bytes in place.
 *
 * It counts until the metadata have taken in as many boundaries ([TrackJournalMetadata.boundaryCount]).
 * One that cannot be read, or that belongs to another session's track, is none.
 */
internal class TrackHoldMark(private val trackFile: File) {
    fun put(hold: RecordingHold) {
        // Opened for writing, a file that is gone would come back empty.
        if (!trackFile.isFile) throw FileNotFoundException("No track file to mark")
        val bytes = ByteBuffer.allocate(BYTE_COUNT).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(hold.boundaryCount)
            .putInt(if (hold.isHeld) HELD else GOING_ON)
            .putLong(hold.atEpochMillis)
            .array()
        RandomAccessFile(trackFile, "rw").use { file ->
            file.seek(OFFSET.toLong())
            file.write(bytes)
            file.channel.force(true)
        }
    }

    /** What [onDisk] says of the session, together with the mark if that is the later word. */
    fun readInto(onDisk: TrackJournalMetadata): TrackJournalMetadata {
        if (onDisk.isSettled || !trackHeaderMatches(trackFile, onDisk)) return onDisk
        val hold = runCatching { read() }.getOrNull()
        return if (hold == null || hold.boundaryCount <= onDisk.boundaryCount) onDisk else onDisk.with(hold)
    }

    private fun TrackJournalMetadata.with(hold: RecordingHold): TrackJournalMetadata {
        val at = hold.atEpochMillis
        val marked = if (hold.isHeld) pausedFrom(at, byHiker = true) else goingOnFrom(at)
        return marked.copy(
            boundaryCount = hold.boundaryCount,
            lastUpdatedAtEpochMillis = maxOf(lastUpdatedAtEpochMillis, at)
        )
    }

    private fun read(): RecordingHold {
        val header = ByteBuffer.wrap(readTrackHeader(trackFile), OFFSET, BYTE_COUNT).order(ByteOrder.LITTLE_ENDIAN)
        return RecordingHold(
            boundaryCount = header.getInt(),
            isHeld = header.getInt() == HELD,
            atEpochMillis = header.getLong()
        )
    }

    /** A header that was never marked holds zeros here. */
    private companion object {
        const val OFFSET = 32
        const val BYTE_COUNT = 2 * Int.SIZE_BYTES + Long.SIZE_BYTES
        const val HELD = 1
        const val GOING_ON = 2
    }
}
