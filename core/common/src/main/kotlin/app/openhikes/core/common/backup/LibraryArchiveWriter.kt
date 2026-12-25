package app.openhikes.core.common.backup

import app.openhikes.core.common.archive.ArchivePath
import app.openhikes.core.model.LibraryBackupFailure
import java.io.Closeable
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Outcome of writing one hike folder inside a library backup. */
sealed interface LibraryArchiveHikeWriteResult {
    /** [photoCount] originals were written; [omittedPhotoCount] expected originals could not be read. */
    data class Written(val photoCount: Int, val omittedPhotoCount: Int) : LibraryArchiveHikeWriteResult

    data class Failure(val reason: LibraryBackupFailure) : LibraryArchiveHikeWriteResult
}

/** Outcome of finishing a library backup with [LibraryArchiveWriter.writeCompletion]. */
sealed interface LibraryArchiveWriteResult {
    data class Completed(val hikeCount: Int, val photoEntryCount: Int) : LibraryArchiveWriteResult

    data class Failure(val reason: LibraryBackupFailure) : LibraryArchiveWriteResult
}

/**
 * Streams a library backup into its output one hike at a time within [limits], so neither the
 * library nor any hike's photos are ever held in memory together, and a backup that completes
 * passes every structural, byte, and count bound [LibraryArchiveReader] and
 * [LibraryArchiveSanitizer] enforce on restore. The first bound a backup passes latches a
 * [LibraryBackupFailure.TOO_LARGE] failure and [writeCompletion] then refuses to mark it whole.
 *
 * [measuring] runs the same accounting without writing anything, sizing each original by what
 * the caller reports, so a library that cannot fit is refused before its destination is touched.
 */
class LibraryArchiveWriter private constructor(
    private val zip: ZipOutputStream?,
    private val output: OutputStream?,
    private val limits: LibraryArchiveLimits
) : Closeable {
    constructor(output: OutputStream, limits: LibraryArchiveLimits = LibraryArchiveLimits()) :
        this(ZipOutputStream(output), output, limits)

    private val buffer = ByteArray(STREAM_BUFFER_BYTES)
    private var entryCount = 0
    private var hikeIndex = 0
    private var photoEntryCount = 0

    /** Bytes of every entry so far before compression, which a finished file only just passes. */
    var totalBytes = 0L
        private set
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
     * Writes each photo original [openPhoto] can still open and read, then writes [hike]'s record
     * with `file` cleared on any omitted photo so the archive never carries a dangling reference.
     *
     * A zip entry can't be taken back once started, so an original that stops reading midway stays
     * in the archive as a truncated entry no record names: the restore stages and ignores it, and the
     * completion record still counts it so its total matches the photo entries really in the file.
     * Only reading the original is forgiven; a failure writing the output still ends the backup, and
     * an original or record that passes a restore bound fails the whole backup as too large.
     */
    fun writeHike(hike: ArchivedHike, openPhoto: (ArchivedPhoto) -> InputStream?): LibraryArchiveHikeWriteResult =
        writeHikeEntries(hike) { directory, path, photo -> writePhotoEntry(directory, path, photo, openPhoto) }

    /**
     * Accounts for [hike] as [writeHike] would on a [measuring] writer, taking each original's
     * size from [photoByteCount] (`null` when it is missing) instead of reading it.
     */
    fun measureHike(hike: ArchivedHike, photoByteCount: (ArchivedPhoto) -> Long?): LibraryArchiveHikeWriteResult {
        check(zip == null) { "Only a measuring writer measures" }
        return writeHikeEntries(hike) { _, _, photo -> measurePhotoEntry(photoByteCount(photo)) }
    }

    /** Writes the completion record once every hike and photo fits within [limits]; call it last. */
    fun writeCompletion(): LibraryArchiveWriteResult {
        val encoded = if (failure == null && manifestWritten && !completed) {
            LibraryArchiveCodec.encodeCompletion(LibraryArchiveCompletion(hikeIndex, photoEntryCount))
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
            LibraryArchiveWriteResult.Completed(hikeCount = hikeIndex, photoEntryCount = photoEntryCount)
        }
    }

    override fun close() {
        if (hasZipEntry) zip?.close() else output?.close()
    }

    private inline fun writeHikeEntries(
        hike: ArchivedHike,
        photoEntry: (directory: String, path: String, photo: ArchivedPhoto) -> PhotoEntry
    ): LibraryArchiveHikeWriteResult {
        val refused = failure ?: validateHike(hike)
        if (refused != null) return LibraryArchiveHikeWriteResult.Failure(recordFailure(refused))
        hikeIndex += 1
        val directory = LibraryArchiveLayout.hikeDirectory(hikeIndex)
        // Photo originals are already compressed, so spend as little time deflating them as possible.
        zip?.setLevel(Deflater.BEST_SPEED)
        val folder = HikeFolderPhotos(hike.photos.size)
        var tooLarge = false
        for (photo in hike.photos) {
            val file = photo.file
            if (photo.isPlaceOnly || file == null) {
                folder.keepWithoutOriginal(photo)
            } else {
                val path = folder.claimPath(file)
                val entry = path?.let { photoEntry(directory, it, photo) } ?: PhotoEntry.NOT_WRITTEN
                tooLarge = entry == PhotoEntry.TOO_LARGE
                if (tooLarge) break
                folder.add(photo, path.takeIf { entry == PhotoEntry.WHOLE })
            }
        }
        return if (!tooLarge && writeRecordEntry(directory, hike.copy(photos = folder.photos))) {
            LibraryArchiveHikeWriteResult.Written(photoCount = folder.written, omittedPhotoCount = folder.omitted)
        } else {
            LibraryArchiveHikeWriteResult.Failure(recordFailure(LibraryBackupFailure.TOO_LARGE))
        }
    }

    private fun validateHike(hike: ArchivedHike): LibraryBackupFailure? = when {
        !manifestWritten || completed || !LibraryArchiveSanitizer.isSafeId(hike.id) -> LibraryBackupFailure.WRITE_FAILED
        hikeIndex >= limits.maxHikes || !LibraryArchiveSanitizer.withinItemLimits(hike, limits) ->
            LibraryBackupFailure.TOO_LARGE
        else -> null
    }

    private fun checkEntryFit(byteCount: Long, entryLimit: Long): LibraryBackupFailure? = when {
        entryCount + 1 > limits.maxEntries -> LibraryBackupFailure.TOO_LARGE
        byteCount > minOf(entryLimit, remainingBytes()) -> LibraryBackupFailure.TOO_LARGE
        else -> null
    }

    private fun remainingBytes(): Long = limits.maxTotalBytes - totalBytes

    /** Room for one more photo entry: `null` once restore would refuse another photo or entry. */
    private fun photoAllowance(): Long? =
        if (photoEntryCount >= limits.maxPhotos || entryCount + 1 > limits.maxEntries) {
            null
        } else {
            minOf(limits.maxPhotoBytes, remainingBytes())
        }

    private fun writeBytesEntry(name: String, bytes: ByteArray) {
        entryCount += 1
        totalBytes += bytes.size
        val zip = zip ?: return
        hasZipEntry = true
        zip.setLevel(Deflater.DEFAULT_COMPRESSION)
        zip.putNextEntry(ZipEntry(name))
        zip.write(bytes)
        zip.closeEntry()
    }

    /** Streams [hike]'s record within the record and total bounds; `false` once it passes either. */
    private fun writeRecordEntry(directory: String, hike: ArchivedHike): Boolean {
        if (entryCount + 1 > limits.maxEntries) return false
        val recordLimit = minOf(limits.maxHikeRecordBytes, remainingBytes())
        entryCount += 1
        val target = zip?.also { zip ->
            hasZipEntry = true
            zip.setLevel(Deflater.DEFAULT_COMPRESSION)
            zip.putNextEntry(ZipEntry("$directory/${LibraryArchiveLayout.HIKE_RECORD_FILE_NAME}"))
        } ?: OutputStream.nullOutputStream()
        val bounded = BoundedOutputStream(target, recordLimit)
        val exceeded = try {
            LibraryArchiveCodec.encodeHike(hike, bounded)
            false
        } catch (_: LimitExceededException) {
            true
        }
        zip?.closeEntry()
        totalBytes += bounded.bytesWritten
        return !exceeded
    }

    private fun writePhotoEntry(
        directory: String,
        safePath: String,
        photo: ArchivedPhoto,
        openPhoto: (ArchivedPhoto) -> InputStream?
    ): PhotoEntry {
        val zip = checkNotNull(zip)
        val stream = openSafely(photo, openPhoto) ?: return PhotoEntry.NOT_WRITTEN
        return stream.use { input ->
            val firstRead = readOrNull(input, buffer)?.takeIf { it >= 0 } ?: return@use PhotoEntry.NOT_WRITTEN
            val allowance = photoAllowance() ?: return@use PhotoEntry.TOO_LARGE
            entryCount += 1
            photoEntryCount += 1
            hasZipEntry = true
            zip.putNextEntry(ZipEntry("$directory/$safePath"))
            var copied = 0L
            var read: Int? = firstRead
            while (read != null && read >= 0 && copied + read <= allowance) {
                zip.write(buffer, 0, read)
                copied += read
                read = readOrNull(input, buffer)
            }
            zip.closeEntry()
            totalBytes += copied
            when {
                read == null -> PhotoEntry.TRUNCATED
                read >= 0 -> PhotoEntry.TOO_LARGE
                else -> PhotoEntry.WHOLE
            }
        }
    }

    /** As [writePhotoEntry] would treat an original of [byteCount] bytes, without reading it. */
    private fun measurePhotoEntry(byteCount: Long?): PhotoEntry {
        val allowance = photoAllowance()
        return when {
            byteCount == null || byteCount <= 0L -> PhotoEntry.NOT_WRITTEN
            allowance == null || byteCount > allowance -> PhotoEntry.TOO_LARGE
            else -> {
                entryCount += 1
                photoEntryCount += 1
                totalBytes += byteCount
                PhotoEntry.WHOLE
            }
        }
    }

    private fun recordFailure(reason: LibraryBackupFailure): LibraryBackupFailure =
        failure ?: reason.also { failure = it }

    /** Passes writes through until [maxBytes] would be exceeded, holding nothing in memory. */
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

    companion object {
        private const val STREAM_BUFFER_BYTES = 64 * 1024

        /** A writer that writes nothing and only accounts for what a backup would hold. */
        fun measuring(limits: LibraryArchiveLimits = LibraryArchiveLimits()): LibraryArchiveWriter =
            LibraryArchiveWriter(zip = null, output = null, limits = limits)
    }
}

private const val PHOTO_PATH_SEGMENTS = 2

private enum class PhotoEntry { WHOLE, TRUNCATED, NOT_WRITTEN, TOO_LARGE }

/** One hike folder's photos as its record will name them, with its originals counted. */
private class HikeFolderPhotos(capacity: Int) {
    val photos = ArrayList<ArchivedPhoto>(capacity)
    private val claimedPaths = HashSet<String>()
    var written = 0
        private set
    var omitted = 0
        private set

    /** [file]'s path inside the folder, or `null` for one the restore would skip or a repeat. */
    fun claimPath(file: String): String? = archivedPhotoPath(file)?.takeIf(claimedPaths::add)

    /** A photo with no original to carry; a place marker never names a file. */
    fun keepWithoutOriginal(photo: ArchivedPhoto) {
        photos += if (photo.isPlaceOnly && photo.file != null) photo.copy(file = null) else photo
    }

    /** [photo] naming [writtenPath], or with `file` cleared when its original was left out. */
    fun add(photo: ArchivedPhoto, writtenPath: String?) {
        if (writtenPath != null) written += 1 else omitted += 1
        photos += if (writtenPath == photo.file) photo else photo.copy(file = writtenPath)
    }
}

/**
 * [file] as the `photos/<name>` path [LibraryArchiveReader] stages and [StagedArchiveHike]
 * resolves, or `null` for a path the restore would skip, so its photo is omitted instead.
 */
private fun archivedPhotoPath(file: String): String? = ArchivePath.insideOrNull(file)?.takeIf { path ->
    val segments = path.split('/')
    segments.size == PHOTO_PATH_SEGMENTS &&
        segments[0] == LibraryArchiveLayout.PHOTOS_DIRECTORY_NAME &&
        !segments[1].startsWith(".")
}

private fun openSafely(photo: ArchivedPhoto, openPhoto: (ArchivedPhoto) -> InputStream?): InputStream? = try {
    openPhoto(photo)
} catch (_: IOException) {
    null
} catch (_: SecurityException) {
    null
}

/** The next chunk read into [buffer], `-1` at its end, or `null` if the original can't be read. */
private fun readOrNull(input: InputStream, buffer: ByteArray): Int? = try {
    input.read(buffer)
} catch (_: IOException) {
    null
} catch (_: SecurityException) {
    null
}
