package app.openhikes.core.location

import java.io.File

/** Stands in the way of the journal's files in [dir], as a full phone or a failing storage does. */
internal class JournalOutage(dir: File) {
    private val metadataCopy = File(dir, "${TrackJournal.METADATA_FILE_NAME}.tmp")
    private val track = File(dir, TrackJournal.JOURNAL_FILE_NAME)
    private val trackAside = File(dir, "track.aside")

    /**
     * A full phone: the metadata is written beside itself first, and there is no room for that. The
     * few bytes of a point still fit the track file.
     */
    fun blockMetadata() {
        check(metadataCopy.mkdirs())
    }

    /** The track file can no longer be opened; whoever has it open still writes to it. */
    fun blockTrack() {
        check(track.renameTo(trackAside))
        check(track.mkdirs())
    }

    fun end() {
        metadataCopy.deleteRecursively()
        if (trackAside.exists()) {
            track.deleteRecursively()
            check(trackAside.renameTo(track))
        }
    }
}
