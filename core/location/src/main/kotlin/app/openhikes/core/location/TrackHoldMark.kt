package app.openhikes.core.location

import app.openhikes.core.model.RecordingPauseInterval
import app.openhikes.core.model.TrackJournalMetadata
import app.openhikes.core.model.withPauseOpenAt
import java.io.File
import java.io.FileNotFoundException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Since when a recording stands still because the hiker said so, or with [isHeld] `false` goes on again. */
internal data class RecordingHold(val atEpochMillis: Long, val isHeld: Boolean)

/**
 * The last pause, resume or stop that the journal's metadata file could not take ([TrackJournal]),
 * put into a part of the track file's header that nothing else uses. A full phone has no room for the
 * new copy each write of the metadata makes, but it overwrites these few bytes in place.
 *
 * A mark that cannot be read, or that belongs to another session's track, is none.
 */
internal class TrackHoldMark(private val trackFile: File) {
    fun put(hold: RecordingHold) {
        // Opened for writing, a file that is gone would come back empty.
        if (!trackFile.isFile) throw FileNotFoundException("No track file to mark")
        val bytes = ByteBuffer.allocate(BYTE_COUNT).order(ByteOrder.LITTLE_ENDIAN)
            .putLong(hold.atEpochMillis)
            .putInt(if (hold.isHeld) HELD else GOING_ON)
            .array()
        RandomAccessFile(trackFile, "rw").use { file ->
            file.seek(OFFSET.toLong())
            file.write(bytes)
            file.channel.force(true)
        }
    }

    /** What [onDisk] says of the session, together with the mark if that was put later. */
    fun readInto(onDisk: TrackJournalMetadata): TrackJournalMetadata {
        if (onDisk.isSettled || !trackHeaderMatches(trackFile, onDisk)) return onDisk
        val hold = runCatching { read() }.getOrNull()
        return if (hold == null || !onDisk.isOlderThan(hold)) onDisk else onDisk.with(hold)
    }

    private fun read(): RecordingHold? {
        val header = ByteBuffer.wrap(readTrackHeader(trackFile)).order(ByteOrder.LITTLE_ENDIAN)
        val said = header.getInt(OFFSET + Long.SIZE_BYTES)
        return RecordingHold(atEpochMillis = header.getLong(OFFSET), isHeld = said == HELD)
            .takeIf { said == HELD || said == GOING_ON }
    }

    private fun TrackJournalMetadata.isOlderThan(hold: RecordingHold): Boolean {
        val lastPause = pausedIntervals.lastOrNull()
        return listOfNotNull(lastPause?.startedAtEpochMillis, lastPause?.endedAtEpochMillis, endedAtEpochMillis)
            .all { it < hold.atEpochMillis }
    }

    private fun TrackJournalMetadata.with(hold: RecordingHold): TrackJournalMetadata = if (hold.isHeld) {
        copy(
            pausedIntervals = pausedIntervals.withPauseOpenAt(hold.atEpochMillis, byHiker = true),
            endedAtEpochMillis = null,
            customName = null
        )
    } else {
        goingOnFrom(hold.atEpochMillis)
    }

    /** The mark is its time, then what it says; a header written with none holds zeros here. */
    private companion object {
        const val OFFSET = 32
        const val BYTE_COUNT = Long.SIZE_BYTES + Int.SIZE_BYTES
        const val HELD = 1
        const val GOING_ON = 2
    }
}

/** These metadata with the recording going on from [atEpochMillis], from a pause or after a stop. */
internal fun TrackJournalMetadata.goingOnFrom(atEpochMillis: Long): TrackJournalMetadata = copy(
    pausedIntervals = pausedIntervals.withPauseClosedAt(atEpochMillis),
    endedAtEpochMillis = null,
    customName = null
)

internal fun List<RecordingPauseInterval>.withPauseClosedAt(atEpochMillis: Long): List<RecordingPauseInterval> {
    val open = lastOrNull()?.takeIf { it.isOpen } ?: return this
    return dropLast(1) + open.copy(endedAtEpochMillis = atEpochMillis)
}
