package app.openhikes.core.common.backup

import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Streams a library backup into [output] one hike at a time, so neither the library nor any
 * hike's photos are ever held in memory together. [writeCompletion] marks the backup whole once
 * every hike is in; [close] finishes the zip and closes [output].
 */
class LibraryArchiveWriter(output: OutputStream) : Closeable {
    private val zip = ZipOutputStream(output)
    private val buffer = ByteArray(STREAM_BUFFER_BYTES)
    private var hikeIndex = 0
    private var photoCount = 0

    fun writeManifest(manifest: LibraryArchiveManifest) {
        zip.setLevel(Deflater.DEFAULT_COMPRESSION)
        zip.putNextEntry(ZipEntry(LibraryArchiveLayout.MANIFEST_FILE_NAME))
        zip.write(LibraryArchiveCodec.encodeManifest(manifest))
        zip.closeEntry()
    }

    /**
     * Writes [hike]'s record, then each photo whose [ArchivedPhoto.file] is set and whose original
     * [openPhoto] can still open. Returns how many photo originals were written.
     */
    fun writeHike(hike: ArchivedHike, openPhoto: (ArchivedPhoto) -> InputStream?): Int {
        hikeIndex += 1
        val directory = LibraryArchiveLayout.hikeDirectory(hikeIndex)
        zip.setLevel(Deflater.DEFAULT_COMPRESSION)
        zip.putNextEntry(ZipEntry("$directory/${LibraryArchiveLayout.HIKE_RECORD_FILE_NAME}"))
        LibraryArchiveCodec.encodeHike(hike, zip)
        zip.closeEntry()
        // Photo originals are already compressed, so spend as little time deflating them as possible.
        zip.setLevel(Deflater.BEST_SPEED)
        var written = 0
        for (photo in hike.photos) {
            val path = photo.file ?: continue
            openPhoto(photo)?.use { input ->
                zip.putNextEntry(ZipEntry("$directory/$path"))
                copy(input)
                zip.closeEntry()
                written += 1
            }
        }
        photoCount += written
        return written
    }

    /** Writes the completion record for every hike and photo written so far; call it last. */
    fun writeCompletion() {
        zip.setLevel(Deflater.DEFAULT_COMPRESSION)
        zip.putNextEntry(ZipEntry(LibraryArchiveLayout.COMPLETION_FILE_NAME))
        zip.write(LibraryArchiveCodec.encodeCompletion(LibraryArchiveCompletion(hikeIndex, photoCount)))
        zip.closeEntry()
    }

    override fun close() {
        zip.close()
    }

    private fun copy(input: InputStream) {
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            zip.write(buffer, 0, read)
        }
    }

    private companion object {
        const val STREAM_BUFFER_BYTES = 64 * 1024
    }
}
