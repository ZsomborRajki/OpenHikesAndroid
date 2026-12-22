package app.openhikes.core.common.photos

import app.openhikes.core.common.gpx.GpxExporter
import app.openhikes.core.common.gpx.GpxParseResult
import app.openhikes.core.model.GpxImportFailure
import app.openhikes.core.model.GpxImportLimits
import app.openhikes.core.model.Hike
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipInputStream

/**
 * Resource bounds enforced while reading an untrusted hike archive. They cap what is actually
 * decompressed, skipped entries included, rather than what the archive claims, so a zip bomb fails as
 * [GpxImportFailure.TOO_LARGE] after at most [maxTotalBytes].
 */
data class HikeArchiveLimits(
    val maxEntries: Int = STANDARD_MAX_ENTRIES,
    val maxGpxBytes: Int = GpxImportLimits.STANDARD_MAX_FILE_SIZE_BYTES,
    val maxPhotos: Int = STANDARD_MAX_PHOTOS,
    val maxPhotoBytes: Long = STANDARD_MAX_PHOTO_BYTES,
    val maxTotalBytes: Long = STANDARD_MAX_TOTAL_BYTES,
    val maxPlaces: Int = STANDARD_MAX_PLACES,
    val maxPointCount: Int = GpxImportLimits.STANDARD_MAX_POINT_COUNT
) {
    /** Whether [hike]'s places, photos, GPX point count, and serialized GPX fit this archive. */
    fun fits(hike: Hike): Boolean = fitsHikeMetadata(hike) &&
        GpxExporter.fitsUtf8Bytes(
            hike = hike,
            maxBytes = minOf(maxGpxBytes.toLong(), maxTotalBytes)
        )

    internal fun fitsHikeMetadata(hike: Hike): Boolean {
        if (hike.places.size > maxPlaces || hike.photos.size > maxPhotos) return false
        val totalGpxPoints = hike.route.size.toLong() +
            hike.places.size.toLong() +
            hike.photos.count { it.coordinate != null }.toLong()
        return totalGpxPoints <= maxPointCount.toLong()
    }

    fun toGpxImportLimits(): GpxImportLimits = GpxImportLimits(
        maxFileSizeBytes = maxGpxBytes,
        maxPointCount = maxPointCount,
        maxPlaces = maxPlaces,
        maxPhotos = maxPhotos,
        rejectExcessWaypoints = true
    )

    companion object {
        private const val BYTES_PER_MIB = 1024L * 1024L
        const val STANDARD_MAX_ENTRIES = 4_096
        const val STANDARD_MAX_PHOTOS = 1_000

        /** Saved places a hike archive carries; export refuses a hike with more rather than drop some. */
        const val STANDARD_MAX_PLACES = 10_000

        /** Whether [hike] fits an archive that restores it whole. */
        fun fitsArchive(hike: Hike, limits: HikeArchiveLimits = HikeArchiveLimits()): Boolean = limits.fits(hike)

        const val STANDARD_MAX_PHOTO_BYTES = 64L * BYTES_PER_MIB
        const val STANDARD_MAX_TOTAL_BYTES = 2_048L * BYTES_PER_MIB
    }
}

/**
 * What [HikeArchiveReader] found: the archive's one `.gpx`, and every file in the `Photos/` folder
 * beside it, staged on disk and keyed by its path relative to that `.gpx` (`Photos/photo-1.jpeg`),
 * which is the form a photo waypoint's `<link href>` names it by, and the bytes of the credits files
 * beside it, if any ([HikeArchiveCredits]).
 */
class HikeArchiveContents(
    val gpxFileName: String,
    val gpxBytes: ByteArray,
    val photoFiles: Map<String, File>,
    val creditsText: ByteArray? = null,
    val creditsData: ByteArray? = null
) {
    /** The staged file a waypoint's relative `<link href>` points at, or `null` if it is not in the archive. */
    fun photoFileFor(href: String): File? = photoPathFor(href)?.let(photoFiles::get)

    /** The [photoFiles] key a waypoint's relative `<link href>` names, or `null` if it is not in the archive. */
    fun photoPathFor(href: String): String? = HikeArchiveReader.relativePath(href)?.takeIf(photoFiles::containsKey)

    /** What the archive's credits say about each photo file, by its [photoFiles] key. */
    fun photoCredits(maxEntries: Int): Map<String, ArchivedPhotoCredit> =
        HikeArchiveCredits.read(data = creditsData, text = creditsText, maxEntries = maxEntries)
}

/**
 * Bounded, single-pass reader for the `<stem>.zip` hike archives [HikePhotoArchiveBuilder] (and iOS
 * `HikeArchive`) write:
 *
 *     <stem>/<stem>.gpx
 *     <stem>/Photos/photo-1.<ext>, ...
 *     <stem>/Credits.txt
 *     <stem>/Credits.json
 *
 * The `.gpx` may sit at the root or under any folder, so an archive the hiker re-zipped still reads;
 * there must be exactly one. Photos are recognized only in the `Photos/` folder beside it, because
 * that is what the waypoints' relative links resolve against. Entry names are never used as paths on
 * disk: each photo is staged under a generated name in `stagingDir`, which rules out zip-slip.
 * `__MACOSX/` resource forks, hidden files, and the files Windows leaves in folders of pictures are
 * skipped, as is everything else in the archive.
 */
object HikeArchiveReader {
    const val PHOTO_DIRECTORY_NAME = "Photos"
    private const val GPX_EXTENSION = ".gpx"
    private const val MAC_RESOURCE_FORK_DIRECTORY = "__MACOSX"
    private val WINDOWS_FOLDER_FILES = setOf("thumbs.db", "desktop.ini")

    /** Credits files an archive may hold anywhere; one this app or iOS wrote holds at most two. */
    private const val MAX_CREDITS_FILES = 8
    private const val STREAM_BUFFER_BYTES = 8 * 1024
    private val ZIP_LOCAL_FILE_HEADER = byteArrayOf(0x50, 0x4B, 0x03, 0x04)
    private val URI_SCHEME = Regex("^[A-Za-z][A-Za-z0-9+.-]*:")

    /** Whether [input] starts like a zip archive. Reads at most four bytes; the caller owns [input]. */
    fun startsLikeZip(input: InputStream): Boolean =
        input.readNBytes(ZIP_LOCAL_FILE_HEADER.size).contentEquals(ZIP_LOCAL_FILE_HEADER)

    /**
     * Reads the archive in [input], staging its photos into [stagingDir], which the caller creates
     * and deletes whatever the outcome. Fails with [GpxImportFailure.UNREADABLE] for a malformed zip
     * or one that is not a single-hike archive, and [GpxImportFailure.TOO_LARGE] once any of [limits]
     * is exceeded.
     */
    fun read(
        input: InputStream,
        stagingDir: File,
        limits: HikeArchiveLimits = HikeArchiveLimits()
    ): GpxParseResult<HikeArchiveContents> = try {
        ZipInputStream(input).use { zip -> ArchiveScan(stagingDir, limits).run(zip) }
    } catch (_: IOException) {
        GpxParseResult.Failure(GpxImportFailure.UNREADABLE)
    } catch (_: IllegalArgumentException) {
        // ZipInputStream rejects entry names that are not valid in its charset this way.
        GpxParseResult.Failure(GpxImportFailure.UNREADABLE)
    }

    /**
     * [path] as clean `/`-separated segments, or `null` for anything that could reach outside the
     * archive's own tree: a URI, an absolute path, or a `..` segment.
     */
    internal fun relativePath(path: String): String? {
        val trimmed = path.trim().replace('\\', '/')
        val segments = trimmed.split('/').filter { it.isNotEmpty() && it != "." }
        val isOutside = URI_SCHEME.containsMatchIn(trimmed) || trimmed.startsWith("/") || segments.contains("..")
        return if (isOutside || segments.isEmpty()) null else segments.joinToString("/")
    }

    private class ArchiveScan(private val stagingDir: File, private val limits: HikeArchiveLimits) {
        private val buffer = ByteArray(STREAM_BUFFER_BYTES)
        private val stagedPhotos = LinkedHashMap<String, File>()
        private val creditsFiles = LinkedHashMap<String, ByteArray>()
        private var gpxPath: String? = null
        private var gpxBytes: ByteArray? = null
        private var entryCount = 0
        private var totalBytes = 0L

        fun run(zip: ZipInputStream): GpxParseResult<HikeArchiveContents> {
            var failure: GpxImportFailure? = null
            while (failure == null) {
                val entry = zip.nextEntry ?: break
                entryCount += 1
                val path = if (entry.isDirectory) null else entryPath(entry.name)
                failure = when {
                    entryCount > limits.maxEntries -> GpxImportFailure.TOO_LARGE
                    path != null && path.endsWith(GPX_EXTENSION, ignoreCase = true) -> readGpx(zip, path)
                    path != null && isInPhotoDirectory(path) -> stagePhoto(zip, path)
                    path != null && isCreditsFile(path) -> readCredits(zip, path)
                    else -> drain(zip)
                }
            }
            return failure?.let { GpxParseResult.Failure(it) } ?: finish()
        }

        private fun readGpx(zip: ZipInputStream, path: String): GpxImportFailure? {
            if (gpxPath != null) return GpxImportFailure.UNREADABLE
            val cap = minOf(limits.maxGpxBytes.toLong(), limits.maxTotalBytes - totalBytes)
            val out = ByteArrayOutputStream()
            val copied = copyBounded(zip, out, cap)
            if (copied != null) {
                totalBytes += copied
                gpxPath = path
                gpxBytes = out.toByteArray()
            }
            return if (copied == null) GpxImportFailure.TOO_LARGE else null
        }

        private fun stagePhoto(zip: ZipInputStream, path: String): GpxImportFailure? {
            if (stagedPhotos.size >= limits.maxPhotos) return GpxImportFailure.TOO_LARGE
            val cap = minOf(limits.maxPhotoBytes, limits.maxTotalBytes - totalBytes)
            val target = File(stagingDir, "photo-${stagedPhotos.size}")
            val copied = target.outputStream().use { out -> copyBounded(zip, out, cap) }
            return if (copied == null) {
                target.delete()
                GpxImportFailure.TOO_LARGE
            } else {
                totalBytes += copied
                stagedPhotos[path] = target
                null
            }
        }

        /**
         * Keeps a credits file in memory until the `.gpx` says which folder is the hike's. Refuses
         * the archive rather than skip one, since a skipped credit would restore somebody else's
         * picture as the hiker's own, and refuses two entries at one path rather than pick one.
         */
        private fun readCredits(zip: ZipInputStream, path: String): GpxImportFailure? {
            if (path in creditsFiles) return GpxImportFailure.UNREADABLE
            val cap = minOf(HikeArchiveCredits.MAX_FILE_BYTES.toLong(), limits.maxTotalBytes - totalBytes)
            val out = ByteArrayOutputStream()
            val copied = if (creditsFiles.size < MAX_CREDITS_FILES) copyBounded(zip, out, cap) else null
            if (copied != null) {
                totalBytes += copied
                creditsFiles[path] = out.toByteArray()
            }
            return if (copied == null) GpxImportFailure.TOO_LARGE else null
        }

        /** Reads through an entry the restore has no use for, so what it decompresses still counts. */
        private fun drain(zip: ZipInputStream): GpxImportFailure? {
            val drained = copyBounded(zip, OutputStream.nullOutputStream(), limits.maxTotalBytes - totalBytes)
            if (drained != null) totalBytes += drained
            return if (drained == null) GpxImportFailure.TOO_LARGE else null
        }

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

        private fun finish(): GpxParseResult<HikeArchiveContents> {
            val path = gpxPath
            val bytes = gpxBytes
            if (path == null || bytes == null) return GpxParseResult.Failure(GpxImportFailure.UNREADABLE)
            val gpxDirectory = path.substringBeforeLast('/', missingDelimiterValue = "")
            val photoDirectory = if (gpxDirectory.isEmpty()) "" else "$gpxDirectory/"
            val besideGpx = LinkedHashMap<String, File>()
            for ((photoPath, file) in stagedPhotos) {
                val relative = photoPath.removePrefix(photoDirectory)
                if (photoPath.startsWith(photoDirectory) && relative.substringBeforeLast('/') == PHOTO_DIRECTORY_NAME) {
                    besideGpx[relative] = file
                }
            }
            val contents = HikeArchiveContents(
                gpxFileName = path.substringAfterLast('/'),
                gpxBytes = bytes,
                photoFiles = besideGpx,
                creditsText = creditsFiles[photoDirectory + HikeArchiveCredits.TEXT_FILE_NAME],
                creditsData = creditsFiles[photoDirectory + HikeArchiveCredits.DATA_FILE_NAME]
            )
            return GpxParseResult.Success(contents)
        }

        private fun entryPath(name: String): String? {
            val path = relativePath(name) ?: return null
            val segments = path.split('/')
            val isSkipped = segments.first() == MAC_RESOURCE_FORK_DIRECTORY ||
                segments.last().startsWith(".") ||
                segments.last().lowercase() in WINDOWS_FOLDER_FILES
            return if (isSkipped) null else path
        }

        private fun isCreditsFile(path: String): Boolean = path.substringAfterLast('/').let { name ->
            name == HikeArchiveCredits.TEXT_FILE_NAME || name == HikeArchiveCredits.DATA_FILE_NAME
        }

        private fun isInPhotoDirectory(path: String): Boolean {
            val segments = path.split('/')
            return segments.size >= 2 && segments[segments.size - 2] == PHOTO_DIRECTORY_NAME
        }
    }
}
