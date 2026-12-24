package app.openhikes.core.location

import app.openhikes.core.model.RecordingPoint
import app.openhikes.core.model.TrackJournalMetadata
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption

/** Whether a journal file is there, proven not to be, or cannot be told. */
internal enum class FilePresence { PRESENT, ABSENT, UNKNOWN }

/**
 * Whether [file] is there, proven not to be, or cannot be told: [File.exists] answers `false`
 * for the last two alike, so it never decides that a journal file is gone.
 */
internal fun presenceOf(file: File): FilePresence = try {
    val path = file.toPath()
    when {
        Files.exists(path, LinkOption.NOFOLLOW_LINKS) -> FilePresence.PRESENT
        Files.notExists(path, LinkOption.NOFOLLOW_LINKS) -> FilePresence.ABSENT
        // Nothing can be inside a regular file: a path under one is proven absent.
        generateSequence(path.parent) { it.parent }.any { Files.isRegularFile(it) } -> FilePresence.ABSENT
        else -> FilePresence.UNKNOWN
    }
} catch (_: SecurityException) {
    FilePresence.UNKNOWN
} catch (_: InvalidPathException) {
    FilePresence.UNKNOWN
}

/** Whether the track in [journalFile] starts with [owner]'s header; an unreadable one does not. */
internal fun trackHeaderMatches(journalFile: File, owner: TrackJournalMetadata): Boolean =
    runCatching { trackHeaderMatches(readTrackHeader(journalFile), owner) }.getOrDefault(false)

internal fun trackHeaderMatches(header: ByteArray, owner: TrackJournalMetadata): Boolean = runCatching {
    TrackJournalCodec.headerMatchesMetadata(
        TrackJournalCodec.decodeHeader(header),
        owner.sessionId,
        owner.startedAtEpochMillis
    )
}.getOrDefault(false)

internal fun readTrackHeader(journalFile: File): ByteArray = FileInputStream(journalFile).use { stream ->
    stream.readNBytes(TrackJournalCodec.HEADER_BYTE_COUNT)
}

internal fun decodeValidatedPoints(journalFile: File, loadedMeta: TrackJournalMetadata): List<RecordingPoint> {
    val journalBytes = journalFile.readBytes()
    val header = TrackJournalCodec.decodeHeader(journalBytes)
    if (!TrackJournalCodec.headerMatchesMetadata(
            header,
            loadedMeta.sessionId,
            loadedMeta.startedAtEpochMillis
        )
    ) {
        throw TrackJournalException.InvalidHeader("Journal header does not match metadata")
    }
    return TrackJournalCodec.decodeRecords(journalBytes)
}

internal fun writeAtomicFile(target: File, content: ByteArray) {
    val tempFile = File(target.parentFile, "${target.name}.tmp")
    FileOutputStream(tempFile).use { stream ->
        stream.write(content)
        stream.flush()
        stream.fd.sync()
    }
    try {
        Files.move(
            tempFile.toPath(),
            target.toPath(),
            StandardCopyOption.REPLACE_EXISTING,
            StandardCopyOption.ATOMIC_MOVE
        )
    } catch (_: Throwable) {
        Files.move(tempFile.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }
}
