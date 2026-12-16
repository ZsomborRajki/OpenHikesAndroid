package app.openhikes.core.common.backup

import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Counts of photo originals written and expected originals omitted while streaming one hike. */
data class WrittenArchiveHike(val photoCount: Int, val omittedPhotoCount: Int)

/**
 * Streams a library backup into [output] one hike at a time, so neither the library nor any
 * hike's photos are ever held in memory together. [writeCompletion] marks the backup whole once
 * every hike is in; [close] finishes the zip and closes [output].
 */
class LibraryArchiveWriter(output: OutputStream) : Closeable {
    private val zip = ZipOutputStream(output)
    private val buffer = ByteArray(STREAM_BUFFER_BYTES)
    private var hikeIndex = 0
    private var photoEntryCount = 0

    private enum class PhotoEntry { WHOLE, TRUNCATED, NOT_WRITTEN }

    fun writeManifest(manifest: LibraryArchiveManifest) {
        zip.setLevel(Deflater.DEFAULT_COMPRESSION)
        zip.putNextEntry(ZipEntry(LibraryArchiveLayout.MANIFEST_FILE_NAME))
        zip.write(LibraryArchiveCodec.encodeManifest(manifest))
        zip.closeEntry()
    }

    /**
     * Writes each photo original [openPhoto] can still open and read, then writes [hike]'s record
     * with `file` cleared on any omitted photo so the archive never carries a dangling reference.
     *
     * A zip entry can't be taken back once started, so an original that stops reading midway stays
     * in the archive as a truncated entry no record names: the restore stages and ignores it, and the
     * completion record still counts it so its total matches the photo entries really in the file.
     * Only reading the original is forgiven; a failure writing [output] still ends the backup.
     */
    fun writeHike(hike: ArchivedHike, openPhoto: (ArchivedPhoto) -> InputStream?): WrittenArchiveHike {
        hikeIndex += 1
        val directory = LibraryArchiveLayout.hikeDirectory(hikeIndex)
        // Photo originals are already compressed, so spend as little time deflating them as possible.
        zip.setLevel(Deflater.BEST_SPEED)
        var written = 0
        var omitted = 0
        val writtenPaths = HashSet<String>()
        val updatedPhotos = hike.photos.map { photo ->
            when {
                photo.isPlaceOnly -> if (photo.file == null) photo else photo.copy(file = null)
                photo.file == null -> photo
                else -> {
                    val safePath = LibraryArchiveReader.relativePath(photo.file)
                        ?.takeIf(writtenPaths::add)
                    val entry = safePath?.let { writePhotoEntry(directory, it, photo, openPhoto) }
                    if (entry == PhotoEntry.WHOLE || entry == PhotoEntry.TRUNCATED) photoEntryCount += 1
                    if (entry == PhotoEntry.WHOLE) {
                        written += 1
                        if (safePath == photo.file) photo else photo.copy(file = safePath)
                    } else {
                        omitted += 1
                        photo.copy(file = null)
                    }
                }
            }
        }
        zip.setLevel(Deflater.DEFAULT_COMPRESSION)
        zip.putNextEntry(ZipEntry("$directory/${LibraryArchiveLayout.HIKE_RECORD_FILE_NAME}"))
        LibraryArchiveCodec.encodeHike(hike.copy(photos = updatedPhotos), zip)
        zip.closeEntry()
        return WrittenArchiveHike(photoCount = written, omittedPhotoCount = omitted)
    }

    /** Writes the completion record for every hike and photo entry written so far; call it last. */
    fun writeCompletion() {
        zip.setLevel(Deflater.DEFAULT_COMPRESSION)
        zip.putNextEntry(ZipEntry(LibraryArchiveLayout.COMPLETION_FILE_NAME))
        zip.write(LibraryArchiveCodec.encodeCompletion(LibraryArchiveCompletion(hikeIndex, photoEntryCount)))
        zip.closeEntry()
    }

    override fun close() {
        zip.close()
    }

    private fun writePhotoEntry(
        directory: String,
        safePath: String,
        photo: ArchivedPhoto,
        openPhoto: (ArchivedPhoto) -> InputStream?
    ): PhotoEntry {
        val stream = openSafely(photo, openPhoto) ?: return PhotoEntry.NOT_WRITTEN
        return stream.use { input ->
            val firstRead = readOrNull(input)?.takeIf { it >= 0 } ?: return@use PhotoEntry.NOT_WRITTEN
            zip.putNextEntry(ZipEntry("$directory/$safePath"))
            var read: Int? = firstRead
            while (read != null && read >= 0) {
                zip.write(buffer, 0, read)
                read = readOrNull(input)
            }
            zip.closeEntry()
            if (read == null) PhotoEntry.TRUNCATED else PhotoEntry.WHOLE
        }
    }

    private fun openSafely(photo: ArchivedPhoto, openPhoto: (ArchivedPhoto) -> InputStream?): InputStream? = try {
        openPhoto(photo)
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    }

    /** The next chunk read into [buffer], `-1` at its end, or `null` if the original can't be read. */
    private fun readOrNull(input: InputStream): Int? = try {
        input.read(buffer)
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    }

    private companion object {
        const val STREAM_BUFFER_BYTES = 64 * 1024
    }
}
