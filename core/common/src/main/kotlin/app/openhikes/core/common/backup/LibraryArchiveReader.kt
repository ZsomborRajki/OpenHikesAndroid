package app.openhikes.core.common.backup

import app.openhikes.core.common.archive.ArchivePath
import app.openhikes.core.model.GpxImportLimits
import app.openhikes.core.model.LibraryBackupFailure
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipInputStream

/**
 * Resource bounds for restoring an untrusted library backup. Archive bounds count bytes actually
 * decompressed (skipped entries included), not what the zip claims, so a zip bomb stops at
 * [maxTotalBytes]; record bounds cap what one hike may carry, as GPX import caps a track.
 */
data class LibraryArchiveLimits(
    val maxEntries: Int = STANDARD_MAX_ENTRIES,
    val maxHikes: Int = STANDARD_MAX_HIKES,
    val maxPhotos: Int = STANDARD_MAX_PHOTOS,
    val maxManifestBytes: Long = STANDARD_MAX_MANIFEST_BYTES,
    val maxHikeRecordBytes: Long = STANDARD_MAX_HIKE_RECORD_BYTES,
    val maxPhotoBytes: Long = STANDARD_MAX_PHOTO_BYTES,
    val maxTotalBytes: Long = STANDARD_MAX_TOTAL_BYTES,
    val maxRoutePoints: Int = GpxImportLimits.STANDARD_MAX_POINT_COUNT,
    val maxPlacesPerHike: Int = STANDARD_MAX_ITEMS_PER_HIKE,
    val maxWalksPerHike: Int = STANDARD_MAX_ITEMS_PER_HIKE,
    val maxPhotosPerHike: Int = STANDARD_MAX_ITEMS_PER_HIKE
) {
    companion object {
        private const val BYTES_PER_KIB = 1024L
        private const val BYTES_PER_MIB = 1024L * BYTES_PER_KIB
        const val STANDARD_MAX_ENTRIES = 250_000
        const val STANDARD_MAX_HIKES = 10_000
        const val STANDARD_MAX_PHOTOS = 200_000
        const val STANDARD_MAX_ITEMS_PER_HIKE = 10_000
        const val STANDARD_MAX_MANIFEST_BYTES = 64L * BYTES_PER_KIB
        const val STANDARD_MAX_HIKE_RECORD_BYTES = 64L * BYTES_PER_MIB
        const val STANDARD_MAX_PHOTO_BYTES = 64L * BYTES_PER_MIB
        const val STANDARD_MAX_TOTAL_BYTES = 64L * 1024L * BYTES_PER_MIB
    }
}

/**
 * One hike folder staged on disk: its record (`null` if the folder had none) and its photo
 * originals keyed by their path inside the folder (`photos/1.jpeg`), as [ArchivedPhoto.file] names them.
 */
class StagedArchiveHike(val recordFile: File?, val photoFiles: Map<String, File>) {
    fun photoFileFor(path: String?): File? = path?.let(ArchivePath::insideOrNull)?.let(photoFiles::get)
}

sealed interface LibraryArchiveReadResult {
    class Staged(val manifest: LibraryArchiveManifest, val hikes: List<StagedArchiveHike>) : LibraryArchiveReadResult

    data class Failure(val reason: LibraryBackupFailure) : LibraryArchiveReadResult
}

/**
 * Bounded single-pass reader staging a library backup under a caller-owned directory.
 *
 * - `library.json` may sit at the root or under any folder, so a backup the hiker unzipped and
 *   zipped again still reads; there must be exactly one, and only the `hikes/` folder beside it counts.
 * - An unknown format or a newer version stops the read as soon as the manifest is seen.
 * - Entry names are never used as paths on disk: records and photos are staged under generated
 *   names, which rules out zip-slip. `__MACOSX/` resource forks and hidden files are skipped
 *   ([ArchivePath]).
 */
object LibraryArchiveReader {
    private const val STREAM_BUFFER_BYTES = 64 * 1024
    private const val RECORD_DEPTH = 3
    private const val PHOTO_DEPTH = 4

    fun read(
        input: InputStream,
        stagingDir: File,
        limits: LibraryArchiveLimits = LibraryArchiveLimits(),
        stagingBudgetBytes: Long = Long.MAX_VALUE
    ): LibraryArchiveReadResult = try {
        ZipInputStream(input).use { zip -> ArchiveScan(stagingDir, limits, stagingBudgetBytes).run(zip) }
    } catch (_: IOException) {
        LibraryArchiveReadResult.Failure(LibraryBackupFailure.UNREADABLE)
    } catch (_: IllegalArgumentException) {
        // ZipInputStream rejects entry names that are not valid in its charset this way.
        LibraryArchiveReadResult.Failure(LibraryBackupFailure.UNREADABLE)
    }

    /** A hike folder's place in the archive: the folder holding `hikes/`, and the folder's own name. */
    private data class FolderKey(val root: String, val folder: String)

    private class MutableStagedHike {
        var recordFile: File? = null
        val photoFiles = LinkedHashMap<String, File>()
    }

    private class ArchiveScan(
        private val stagingDir: File,
        private val limits: LibraryArchiveLimits,
        private val stagingBudgetBytes: Long
    ) {
        private val buffer = ByteArray(STREAM_BUFFER_BYTES)
        private val folders = LinkedHashMap<FolderKey, MutableStagedHike>()
        private var manifestRoot: String? = null
        private var manifest: LibraryArchiveManifest? = null
        private var completionRoot: String? = null
        private var completion: LibraryArchiveCompletion? = null
        private var entryCount = 0
        private var recordCount = 0
        private var photoCount = 0
        private var totalBytes = 0L
        private var stagedBytes = 0L

        fun run(zip: ZipInputStream): LibraryArchiveReadResult {
            var failure: LibraryBackupFailure? = null
            while (failure == null) {
                val entry = zip.nextEntry ?: break
                entryCount += 1
                failure = if (entryCount > limits.maxEntries) {
                    LibraryBackupFailure.TOO_LARGE
                } else {
                    val segments = if (entry.isDirectory) null else ArchivePath.ofEntryOrNull(entry.name)?.split('/')
                    readEntry(zip, segments)
                }
            }
            return failure?.let { LibraryArchiveReadResult.Failure(it) } ?: finish()
        }

        private fun readEntry(zip: ZipInputStream, segments: List<String>?): LibraryBackupFailure? = when {
            segments == null -> drain(zip)
            segments.last() == LibraryArchiveLayout.MANIFEST_FILE_NAME -> readManifest(zip, segments)
            segments.last() == LibraryArchiveLayout.COMPLETION_FILE_NAME -> readCompletion(zip, segments)
            isRecord(segments) -> stageRecord(zip, folderKey(segments, RECORD_DEPTH))
            isPhoto(
                segments
            ) -> stagePhoto(zip, folderKey(segments, PHOTO_DEPTH), segments.takeLast(2).joinToString("/"))
            else -> drain(zip)
        }

        /** `…/hikes/<folder>/hike.json` */
        private fun isRecord(segments: List<String>): Boolean = segments.size >= RECORD_DEPTH &&
            segments.last() == LibraryArchiveLayout.HIKE_RECORD_FILE_NAME &&
            segments[segments.size - RECORD_DEPTH] == LibraryArchiveLayout.HIKES_DIRECTORY_NAME

        /** `…/hikes/<folder>/photos/<file>` */
        private fun isPhoto(segments: List<String>): Boolean = segments.size >= PHOTO_DEPTH &&
            segments[segments.size - 2] == LibraryArchiveLayout.PHOTOS_DIRECTORY_NAME &&
            segments[segments.size - PHOTO_DEPTH] == LibraryArchiveLayout.HIKES_DIRECTORY_NAME

        private fun folderKey(segments: List<String>, depth: Int): FolderKey = FolderKey(
            root = segments.subList(0, segments.size - depth).joinToString("/"),
            folder = segments[segments.size - depth + 1]
        )

        private fun readManifest(zip: ZipInputStream, segments: List<String>): LibraryBackupFailure? {
            if (manifestRoot != null) return LibraryBackupFailure.NOT_A_BACKUP
            val out = ByteArrayOutputStream()
            val failure = copyBounded(zip, out, limits.maxManifestBytes)
            return if (failure != null) {
                failure
            } else {
                val decoded = LibraryArchiveCodec.decodeManifest(out.toByteArray())
                manifestRoot = segments.dropLast(1).joinToString("/")
                manifest = decoded
                when {
                    decoded == null || decoded.format != LibraryArchiveLayout.FORMAT_ID || decoded.version < 1 ->
                        LibraryBackupFailure.NOT_A_BACKUP
                    decoded.version > LibraryArchiveLayout.CURRENT_VERSION -> LibraryBackupFailure.NEWER_VERSION
                    else -> null
                }
            }
        }

        private fun readCompletion(zip: ZipInputStream, segments: List<String>): LibraryBackupFailure? {
            if (completionRoot != null) return LibraryBackupFailure.NOT_A_BACKUP
            val out = ByteArrayOutputStream()
            val failure = copyBounded(zip, out, limits.maxManifestBytes)
            if (failure == null) {
                completionRoot = segments.dropLast(1).joinToString("/")
                completion = LibraryArchiveCodec.decodeCompletion(out.toByteArray())
            }
            return failure
        }

        private fun stageRecord(zip: ZipInputStream, key: FolderKey): LibraryBackupFailure? {
            val folder = folderFor(key)
            return when {
                folder == null -> LibraryBackupFailure.TOO_LARGE
                folder.recordFile != null -> drain(zip)
                else -> {
                    recordCount += 1
                    val target = File(stagingDir, "hike-$recordCount.json")
                    stage(zip, target, limits.maxHikeRecordBytes) { folder.recordFile = target }
                }
            }
        }

        private fun stagePhoto(zip: ZipInputStream, key: FolderKey, path: String): LibraryBackupFailure? {
            val folder = folderFor(key)
            return when {
                folder == null || photoCount >= limits.maxPhotos -> LibraryBackupFailure.TOO_LARGE
                path in folder.photoFiles -> drain(zip)
                else -> {
                    photoCount += 1
                    val target = File(stagingDir, "photo-$photoCount")
                    stage(zip, target, limits.maxPhotoBytes) { folder.photoFiles[path] = target }
                }
            }
        }

        /** The folder for [key], or `null` once a new one would pass [LibraryArchiveLimits.maxHikes]. */
        private fun folderFor(key: FolderKey): MutableStagedHike? = folders[key]
            ?: if (folders.size >= limits.maxHikes) null else MutableStagedHike().also { folders[key] = it }

        /** Copies the current entry into [target] and calls [onStaged], or fails once it passes [maxBytes]. */
        private inline fun stage(
            zip: ZipInputStream,
            target: File,
            maxBytes: Long,
            onStaged: () -> Unit
        ): LibraryBackupFailure? {
            val failure = target.outputStream().use { out -> copyBounded(zip, out, maxBytes, stageOnDisk = true) }
            if (failure == null) onStaged() else target.delete()
            return failure
        }

        /** Reads through an entry the restore has no use for, so what it decompresses still counts. */
        private fun drain(zip: ZipInputStream): LibraryBackupFailure? =
            copyBounded(zip, OutputStream.nullOutputStream(), Long.MAX_VALUE)

        /**
         * All decompressed bytes count toward the archive limit. Only files written to disk
         * consume staging space. Once that runs out, check the rest of the current record or
         * photo against the fixed limits without writing any more bytes.
         */
        private fun copyBounded(
            zip: ZipInputStream,
            out: OutputStream,
            maxBytes: Long,
            stageOnDisk: Boolean = false
        ): LibraryBackupFailure? {
            val archiveLimit = minOf(maxBytes, limits.maxTotalBytes - totalBytes)
            val allowance = if (stageOnDisk) stagingBudgetBytes - stagedBytes else Long.MAX_VALUE
            var consumed = 0L
            while (true) {
                val read = zip.read(buffer)
                if (read < 0) break
                consumed += read
                if (consumed > archiveLimit) return LibraryBackupFailure.TOO_LARGE
                if (consumed <= allowance) out.write(buffer, 0, read)
            }
            totalBytes += consumed
            return if (consumed > allowance) {
                LibraryBackupFailure.INSUFFICIENT_SPACE
            } else {
                if (stageOnDisk) stagedBytes += consumed
                null
            }
        }

        private fun finish(): LibraryArchiveReadResult {
            val root = manifestRoot
            val found = manifest
            if (root == null ||
                found == null
            ) {
                return LibraryArchiveReadResult.Failure(LibraryBackupFailure.NOT_A_BACKUP)
            }
            val hikes = folders.filterKeys { it.root == root }.values.map { folder ->
                StagedArchiveHike(recordFile = folder.recordFile, photoFiles = folder.photoFiles)
            }
            // Without its completion record, or short of what that record counts, the backup lost
            // its end: restoring the hikes that arrived would report a whole library restored.
            val whole = completion?.takeIf { completionRoot == root }?.let { done ->
                hikes.count { it.recordFile != null } >= done.hikeCount &&
                    hikes.sumOf { it.photoFiles.size } >= done.photoCount
            } == true
            return if (whole) {
                LibraryArchiveReadResult.Staged(manifest = found, hikes = hikes)
            } else {
                LibraryArchiveReadResult.Failure(LibraryBackupFailure.UNREADABLE)
            }
        }
    }
}
