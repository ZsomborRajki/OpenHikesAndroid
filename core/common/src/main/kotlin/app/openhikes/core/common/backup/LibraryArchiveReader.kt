package app.openhikes.core.common.backup

import app.openhikes.core.model.GpxImportLimits
import app.openhikes.core.model.LibraryBackupFailure
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipException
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
    fun photoFileFor(path: String?): File? = path?.let(LibraryArchiveReader::relativePath)?.let(photoFiles::get)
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
 *   names, which rules out zip-slip. `__MACOSX/` resource forks and hidden files are skipped.
 */
object LibraryArchiveReader {
    private const val STREAM_BUFFER_BYTES = 64 * 1024
    private const val MAX_OWN_RECORD_BYTES = LibraryArchiveLimits.STANDARD_MAX_MANIFEST_BYTES.toInt()
    private const val MAC_RESOURCE_FORK_DIRECTORY = "__MACOSX"
    private const val RECORD_DEPTH = 3
    private const val PHOTO_DEPTH = 4
    private val URI_SCHEME = Regex("^[A-Za-z][A-Za-z0-9+.-]*:")

    fun read(
        input: InputStream,
        stagingDir: File,
        limits: LibraryArchiveLimits = LibraryArchiveLimits()
    ): LibraryArchiveReadResult = try {
        ZipInputStream(input).use { zip -> ArchiveScan(stagingDir, limits).run(zip) }
    } catch (_: IOException) {
        LibraryArchiveReadResult.Failure(LibraryBackupFailure.UNREADABLE)
    } catch (_: IllegalArgumentException) {
        // ZipInputStream rejects entry names that are not valid in its charset this way.
        LibraryArchiveReadResult.Failure(LibraryBackupFailure.UNREADABLE)
    }

    /**
     * The manifest of the backup [input] holds, or `null` when it is not one written to its end:
     * the completion record, always the last entry, is missing. Stages nothing, and throws
     * [IOException] only when [input] itself cannot be read.
     */
    fun readWholeManifest(input: InputStream): LibraryArchiveManifest? = try {
        ZipInputStream(input).use { zip ->
            var manifest: LibraryArchiveManifest? = null
            var completion: LibraryArchiveCompletion? = null
            while (completion == null) {
                val entry = zip.nextEntry ?: break
                when (entry.name) {
                    LibraryArchiveLayout.MANIFEST_FILE_NAME ->
                        manifest = LibraryArchiveCodec.decodeManifest(zip.readNBytes(MAX_OWN_RECORD_BYTES))
                    LibraryArchiveLayout.COMPLETION_FILE_NAME ->
                        completion = LibraryArchiveCodec.decodeCompletion(zip.readNBytes(MAX_OWN_RECORD_BYTES))
                }
            }
            manifest.takeIf { completion != null }
        }
    } catch (_: EOFException) {
        null
    } catch (_: ZipException) {
        null
    } catch (_: IllegalArgumentException) {
        // An entry name that is not valid in the zip's charset.
        null
    }

    /**
     * [path] as clean `/`-separated segments, or `null` for anything that could reach outside the
     * archive's own tree: a URI, an absolute path, or a `..` segment.
     */
    fun relativePath(path: String): String? {
        val trimmed = path.trim().replace('\\', '/')
        val segments = trimmed.split('/').filter { it.isNotEmpty() && it != "." }
        val isOutside = URI_SCHEME.containsMatchIn(trimmed) || trimmed.startsWith("/") || segments.contains("..")
        return if (isOutside || segments.isEmpty()) null else segments.joinToString("/")
    }

    /** [name]'s segments, or `null` for a path leaving the archive, a resource fork, or a hidden file. */
    private fun entrySegments(name: String): List<String>? {
        val segments = relativePath(name)?.split('/') ?: return null
        val isSkipped = segments.first() == MAC_RESOURCE_FORK_DIRECTORY || segments.last().startsWith(".")
        return if (isSkipped) null else segments
    }

    /** A hike folder's place in the archive: the folder holding `hikes/`, and the folder's own name. */
    private data class FolderKey(val root: String, val folder: String)

    private class MutableStagedHike {
        var recordFile: File? = null
        val photoFiles = LinkedHashMap<String, File>()
    }

    private class ArchiveScan(private val stagingDir: File, private val limits: LibraryArchiveLimits) {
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

        fun run(zip: ZipInputStream): LibraryArchiveReadResult {
            var failure: LibraryBackupFailure? = null
            while (failure == null) {
                val entry = zip.nextEntry ?: break
                entryCount += 1
                failure = if (entryCount > limits.maxEntries) {
                    LibraryBackupFailure.TOO_LARGE
                } else {
                    val segments = if (entry.isDirectory) null else entrySegments(entry.name)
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
            val copied = copyBounded(zip, out, minOf(limits.maxManifestBytes, remainingBytes()))
            return if (copied == null) {
                LibraryBackupFailure.TOO_LARGE
            } else {
                totalBytes += copied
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
            val out = ByteArrayOutputStream()
            val copied = if (completionRoot == null) {
                copyBounded(zip, out, minOf(limits.maxManifestBytes, remainingBytes()))
            } else {
                null
            }
            if (copied != null) {
                totalBytes += copied
                completionRoot = segments.dropLast(1).joinToString("/")
                completion = LibraryArchiveCodec.decodeCompletion(out.toByteArray())
            }
            return when {
                copied != null -> null
                completionRoot != null -> LibraryBackupFailure.NOT_A_BACKUP
                else -> LibraryBackupFailure.TOO_LARGE
            }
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
            val copied = target.outputStream().use { out -> copyBounded(zip, out, minOf(maxBytes, remainingBytes())) }
            return if (copied == null) {
                target.delete()
                LibraryBackupFailure.TOO_LARGE
            } else {
                totalBytes += copied
                onStaged()
                null
            }
        }

        /** Reads through an entry the restore has no use for, so what it decompresses still counts. */
        private fun drain(zip: ZipInputStream): LibraryBackupFailure? {
            val drained = copyBounded(zip, OutputStream.nullOutputStream(), remainingBytes())
            if (drained != null) totalBytes += drained
            return if (drained == null) LibraryBackupFailure.TOO_LARGE else null
        }

        private fun remainingBytes(): Long = limits.maxTotalBytes - totalBytes

        /** Copies the current entry into [out], or returns `null` as soon as it passes [maxBytes]. */
        private fun copyBounded(zip: ZipInputStream, out: OutputStream, maxBytes: Long): Long? {
            var copied = 0L
            while (true) {
                val read = zip.read(buffer)
                if (read < 0) return copied
                copied += read
                if (copied > maxBytes) return null
                out.write(buffer, 0, read)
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
