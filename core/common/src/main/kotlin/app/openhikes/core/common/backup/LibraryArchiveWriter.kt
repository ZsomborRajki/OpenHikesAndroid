package app.openhikes.core.common.backup

import app.openhikes.core.model.LibraryBackupFailure
import java.io.Closeable
import java.io.FilterOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Outcome of writing one hike folder inside a library backup. */
sealed interface LibraryArchiveHikeWriteResult {
    data class Written(val photoCount: Int) : LibraryArchiveHikeWriteResult

    data class Failure(val reason: LibraryBackupFailure) : LibraryArchiveHikeWriteResult
}

/** Outcome of finishing a library backup with [LibraryArchiveWriter.writeCompletion]. */
sealed interface LibraryArchiveWriteResult {
    data class Completed(val hikeCount: Int, val photoCount: Int) : LibraryArchiveWriteResult

    data class Failure(val reason: LibraryBackupFailure) : LibraryArchiveWriteResult
}

/**
 * Streams a library backup into [output] one hike at a time within [limits], keeping memory
 * bounded and ensuring a completed backup passes the same structural, byte, and count bounds as
 * [LibraryArchiveReader] and [LibraryArchiveSanitizer].
 */
class LibraryArchiveWriter(
    private val output: OutputStream,
    private val limits: LibraryArchiveLimits = LibraryArchiveLimits()
) : Closeable {
    private val zip = ZipOutputStream(output)
    private val buffer = ByteArray(STREAM_BUFFER_BYTES)
    private var entryCount = 0
    private var hikeIndex = 0
    private var photoCount = 0
    private var totalBytes = 0L
    private var hasZipEntry = false
    private var manifestWritten = false
    private var completed = false
    private var failure: LibraryBackupFailure? = null

    fun writeManifest(manifest: LibraryArchiveManifest): LibraryBackupFailure? {
        val valid = manifest.format == LibraryArchiveLayout.FORMAT_ID &&
            manifest.version == LibraryArchiveLayout.CURRENT_VERSION &&
            manifest.hikeCount >= 0
        val ready = !manifestWritten && !completed && valid
        val encoded = if (failure == null && ready) {
            LibraryArchiveCodec.encodeManifest(manifest)
        } else {
            null
        }
        val error = failure ?: when {
            encoded == null -> recordFailure(LibraryBackupFailure.WRITE_FAILED)
            else -> checkEntryFit(encoded.size.toLong(), limits.maxManifestBytes)?.let(::recordFailure)
        }
        if (error == null && encoded != null) {
            manifestWritten = true
            writeBytesEntry(LibraryArchiveLayout.MANIFEST_FILE_NAME, encoded)
        }
        return error
    }

    /**
     * Writes [hike]'s record, then each photo whose [ArchivedPhoto.file] is set and whose original
     * [openPhoto] can still open. Stops and latches a failure if any restore bound is exceeded.
     */
    fun writeHike(hike: ArchivedHike, openPhoto: (ArchivedPhoto) -> InputStream?): LibraryArchiveHikeWriteResult {
        val preflightFailure = failure ?: validateHike(hike)
        if (preflightFailure != null) {
            return LibraryArchiveHikeWriteResult.Failure(recordFailure(preflightFailure))
        }
        hikeIndex += 1
        val directory = LibraryArchiveLayout.hikeDirectory(hikeIndex)
        val written = if (writeRecordEntry(directory, hike)) {
            writePhotos(directory, hike.photos, openPhoto)
        } else {
            null
        }
        return written?.let(LibraryArchiveHikeWriteResult::Written)
            ?: LibraryArchiveHikeWriteResult.Failure(recordFailure(LibraryBackupFailure.TOO_LARGE))
    }

    /** Writes the completion record after every hike and photo fits within [limits]; call last. */
    fun writeCompletion(): LibraryArchiveWriteResult {
        val encoded = if (failure == null && manifestWritten && !completed) {
            LibraryArchiveCodec.encodeCompletion(LibraryArchiveCompletion(hikeIndex, photoCount))
        } else {
            null
        }
        val error = failure ?: when {
            encoded == null -> recordFailure(LibraryBackupFailure.WRITE_FAILED)
            else -> checkEntryFit(encoded.size.toLong(), limits.maxManifestBytes)?.let(::recordFailure)
        }
        return if (error != null || encoded == null) {
            LibraryArchiveWriteResult.Failure(error ?: LibraryBackupFailure.WRITE_FAILED)
        } else {
            completed = true
            writeBytesEntry(LibraryArchiveLayout.COMPLETION_FILE_NAME, encoded)
            LibraryArchiveWriteResult.Completed(hikeCount = hikeIndex, photoCount = photoCount)
        }
    }

    override fun close() {
        if (hasZipEntry) zip.close() else output.close()
    }

    private fun validateHike(hike: ArchivedHike): LibraryBackupFailure? = when {
        !manifestWritten || completed -> LibraryBackupFailure.WRITE_FAILED
        !LibraryArchiveSanitizer.isSafeId(hike.id) || !hasValidPhotoFiles(hike.photos) ->
            LibraryBackupFailure.WRITE_FAILED
        hikeIndex >= limits.maxHikes ||
            entryCount + 1 > limits.maxEntries ||
            !LibraryArchiveSanitizer.withinItemLimits(hike, limits) -> LibraryBackupFailure.TOO_LARGE
        else -> null
    }

    private fun hasValidPhotoFiles(photos: List<ArchivedPhoto>): Boolean {
        val seenPaths = HashSet<String>()
        return photos.all { photo ->
            val rawPath = photo.file ?: return@all true
            val normalized = if (photo.isPlaceOnly) null else LibraryArchiveReader.relativePath(rawPath)
            val segments = normalized?.split('/')
            segments != null &&
                segments.size == PHOTO_PATH_SEGMENTS &&
                segments[0] == LibraryArchiveLayout.PHOTOS_DIRECTORY_NAME &&
                !segments[1].startsWith(".") &&
                seenPaths.add(normalized)
        }
    }

    private fun checkEntryFit(byteCount: Long, entryLimit: Long): LibraryBackupFailure? = when {
        entryCount + 1 > limits.maxEntries -> LibraryBackupFailure.TOO_LARGE
        byteCount > minOf(entryLimit, limits.maxTotalBytes - totalBytes) -> LibraryBackupFailure.TOO_LARGE
        else -> null
    }

    private fun writeBytesEntry(name: String, bytes: ByteArray) {
        entryCount += 1
        totalBytes += bytes.size
        hasZipEntry = true
        zip.setLevel(Deflater.DEFAULT_COMPRESSION)
        zip.putNextEntry(ZipEntry(name))
        zip.write(bytes)
        zip.closeEntry()
    }

    private fun writeRecordEntry(directory: String, hike: ArchivedHike): Boolean {
        val recordLimit = minOf(limits.maxHikeRecordBytes, limits.maxTotalBytes - totalBytes)
        entryCount += 1
        hasZipEntry = true
        zip.setLevel(Deflater.DEFAULT_COMPRESSION)
        zip.putNextEntry(ZipEntry("$directory/${LibraryArchiveLayout.HIKE_RECORD_FILE_NAME}"))
        val bounded = BoundedOutputStream(zip, recordLimit)
        val exceeded = try {
            LibraryArchiveCodec.encodeHike(hike, bounded)
            false
        } catch (_: LimitExceededException) {
            true
        }
        zip.closeEntry()
        if (!exceeded) totalBytes += bounded.bytesWritten
        return !exceeded
    }

    private fun writePhotos(
        directory: String,
        photos: List<ArchivedPhoto>,
        openPhoto: (ArchivedPhoto) -> InputStream?
    ): Int? {
        // Photo originals are already compressed, so spend as little time deflating them as possible.
        zip.setLevel(Deflater.BEST_SPEED)
        var written = 0
        var exceeded = false
        val photoEntries = photos.mapNotNull { photo ->
            photo.file?.let(LibraryArchiveReader::relativePath)?.let { photo to it }
        }
        for ((photo, path) in photoEntries) {
            val wrote = openPhoto(photo)?.use { input ->
                if (photoCount >= limits.maxPhotos || entryCount + 1 > limits.maxEntries) {
                    false
                } else {
                    val photoLimit = minOf(limits.maxPhotoBytes, limits.maxTotalBytes - totalBytes)
                    entryCount += 1
                    photoCount += 1
                    hasZipEntry = true
                    zip.putNextEntry(ZipEntry("$directory/$path"))
                    val copied = copyBounded(input, photoLimit)
                    zip.closeEntry()
                    copied?.also { totalBytes += it } != null
                }
            }
            if (wrote == false) {
                exceeded = true
                break
            }
            if (wrote == true) written += 1
        }
        return if (exceeded) null else written
    }

    private fun recordFailure(reason: LibraryBackupFailure): LibraryBackupFailure =
        failure ?: reason.also { failure = it }

    private fun copyBounded(input: InputStream, maxBytes: Long): Long? {
        var copied = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) return copied
            if (copied + read > maxBytes) return null
            zip.write(buffer, 0, read)
            copied += read
        }
    }

    private class BoundedOutputStream(private val delegate: OutputStream, private val maxBytes: Long) :
        FilterOutputStream(delegate) {
        var bytesWritten: Long = 0L
            private set

        override fun write(b: Int) {
            if (bytesWritten + 1 > maxBytes) throw LimitExceededException()
            delegate.write(b)
            bytesWritten += 1
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            if (len <= 0) return
            if (bytesWritten + len > maxBytes) throw LimitExceededException()
            delegate.write(b, off, len)
            bytesWritten += len
        }
    }

    private class LimitExceededException : RuntimeException()

    private companion object {
        const val STREAM_BUFFER_BYTES = 64 * 1024
        const val PHOTO_PATH_SEGMENTS = 2
    }
}
