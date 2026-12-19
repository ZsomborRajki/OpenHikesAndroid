package app.openhikes.core.common.photos

import app.openhikes.core.common.gpx.GpxExporter
import app.openhikes.core.model.ExportedHikeArchive
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.OrderedHikePhotos
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.time.ZoneId
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Thrown when exporting a single-hike archive that would exceed [HikeArchiveLimits] and therefore
 * could not be restored as a complete hike.
 */
class HikeArchiveTooLargeException(message: String) : IOException(message)

/**
 * Availability of a hike's photo originals for a single-hike archive. Intentional GPX place-only
 * markers (`recordsPlaceOnly`) are excluded: they have no file on disk and are never missing.
 */
data class HikeArchivePhotoAvailability(val includedPhotoIds: Set<String>, val missingPhotoIds: Set<String>) {
    val includedCount: Int
        get() = includedPhotoIds.size

    val missingCount: Int
        get() = missingPhotoIds.size

    val expectedCount: Int
        get() = includedCount + missingCount

    val hasIncludedPhotos: Boolean
        get() = includedPhotoIds.isNotEmpty()

    val isComplete: Boolean
        get() = hasIncludedPhotos && missingPhotoIds.isEmpty()

    val isPartial: Boolean
        get() = hasIncludedPhotos && missingPhotoIds.isNotEmpty()
}

/**
 * Thrown when a single-hike photo archive has no available photo originals on disk (so writing it
 * would yield a GPX-only ZIP) or when originals are missing and the caller did not approve a
 * partial archive covering that set.
 */
class HikeArchivePhotosUnavailableException(
    val availability: HikeArchivePhotoAvailability,
    message: String = "Archive photo originals are unavailable"
) : IOException(message)

/**
 * Validated archive layout ready to stream its GPX, photo originals, and credits into a ZIP.
 */
class PreparedHikeArchive internal constructor(
    val fileName: String,
    val availability: HikeArchivePhotoAvailability,
    private val stem: String,
    private val gpxBytes: ByteArray,
    private val includedPhotos: List<Pair<HikePhoto, String>>,
    private val credits: ArchiveCreditFiles,
    private val limits: HikeArchiveLimits
) {
    val entryCount: Int
        get() = 1 + includedPhotos.size + credits.entryCount

    fun writeTo(output: OutputStream, openPhotoStream: (HikePhoto) -> InputStream?) {
        val buffer = ByteArray(STREAM_BUFFER_BYTES)
        var remainingPhotoBudget = limits.maxTotalBytes - gpxBytes.size.toLong() - credits.byteCount
        ZipOutputStream(output).use { zip ->
            writeEntry(zip, "$stem/$stem.gpx", gpxBytes)
            for ((photo, entryPath) in includedPhotos) {
                val entryMax = minOf(limits.maxPhotoBytes, remainingPhotoBudget)
                // An original gone between preparing and writing is refused like one missing at
                // preparation, never left out of the ZIP in silence.
                val stream = openPhotoStream(photo)
                    ?: throw HikeArchivePhotosUnavailableException(
                        availability = availability.copy(
                            includedPhotoIds = availability.includedPhotoIds - photo.id,
                            missingPhotoIds = availability.missingPhotoIds + photo.id
                        ),
                        message = "Photo original ${photo.id} went missing while the archive was written"
                    )
                val copied = stream.use { input ->
                    writeBoundedStreamEntry(zip, entryPath, input, buffer, entryMax)
                }
                remainingPhotoBudget -= copied
            }
            if (credits.text.isNotEmpty()) {
                writeEntry(zip, "$stem/${HikeArchiveCredits.TEXT_FILE_NAME}", credits.text)
            }
            if (credits.data.isNotEmpty()) {
                writeEntry(zip, "$stem/${HikeArchiveCredits.DATA_FILE_NAME}", credits.data)
            }
        }
    }

    private fun writeBoundedStreamEntry(
        zip: ZipOutputStream,
        path: String,
        input: InputStream,
        buffer: ByteArray,
        maxBytes: Long
    ): Long {
        zip.putNextEntry(ZipEntry(path))
        var copied = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            if (read > 0) {
                if (read.toLong() > maxBytes - copied) {
                    throw HikeArchiveTooLargeException("Archive photo exceeds size limit")
                }
                zip.write(buffer, 0, read)
                copied += read
            }
        }
        zip.closeEntry()
        return copied
    }

    private fun writeEntry(zip: ZipOutputStream, path: String, bytes: ByteArray) {
        zip.putNextEntry(ZipEntry(path))
        zip.write(bytes)
        zip.closeEntry()
    }

    private companion object {
        const val STREAM_BUFFER_BYTES = 8 * 1024
    }
}

/**
 * Pure-JVM builder for `<stem>.zip` hike archives aligned with iOS `HikeArchive`:
 * - `<stem>/<stem>.gpx` (linking `<link href="Photos/photo-N.<ext>"/>` only for anchored photos
 *   whose bytes exist on device)
 * - `<stem>/Photos/photo-1.<ext>`, ... (including unanchored photos whose bytes exist)
 * - `<stem>/Credits.txt` and `<stem>/Credits.json` (whenever any exported photo carries an open
 *   license): the first for people, the second for a restore to read back; see [HikeArchiveCredits]
 */
object HikePhotoArchiveBuilder {
    fun fileName(hike: Hike, zoneId: ZoneId = ZoneId.systemDefault()): String = "${archiveStem(hike, zoneId)}.zip"

    fun archiveStem(hike: Hike, zoneId: ZoneId = ZoneId.systemDefault()): String =
        GpxExporter.fileName(hike, zoneId).removeSuffix(".gpx")

    fun inspect(hike: Hike, hasPhoto: (HikePhoto) -> Boolean): HikeArchivePhotoAvailability {
        val included = LinkedHashSet<String>()
        val missing = LinkedHashSet<String>()
        for (photo in OrderedHikePhotos.from(hike.photos).photos) {
            if (!photo.recordsPlaceOnly) {
                if (hasPhoto(photo)) included.add(photo.id) else missing.add(photo.id)
            }
        }
        return HikeArchivePhotoAvailability(includedPhotoIds = included, missingPhotoIds = missing)
    }

    fun build(
        hike: Hike,
        readPhotoBytes: (HikePhoto) -> ByteArray?,
        zoneId: ZoneId = ZoneId.systemDefault(),
        limits: HikeArchiveLimits = HikeArchiveLimits(),
        allowedMissingPhotoIds: Set<String> = emptySet()
    ): ExportedHikeArchive {
        val stem = archiveStem(hike, zoneId)
        val out = ByteArrayOutputStream()
        writeTo(
            hike = hike,
            stem = stem,
            readPhotoBytes = readPhotoBytes,
            output = out,
            limits = limits,
            allowedMissingPhotoIds = allowedMissingPhotoIds
        )
        return ExportedHikeArchive(fileName = "$stem.zip", zipBytes = out.toByteArray())
    }

    fun writeTo(
        hike: Hike,
        stem: String,
        readPhotoBytes: (HikePhoto) -> ByteArray?,
        output: OutputStream,
        limits: HikeArchiveLimits = HikeArchiveLimits(),
        allowedMissingPhotoIds: Set<String> = emptySet()
    ) {
        val cachedBytes = LinkedHashMap<String, ByteArray>()
        var cachedTotal = 0L
        writeStreaming(
            hike = hike,
            stem = stem,
            hasPhoto = { photo ->
                val bytes = readPhotoBytes(photo)
                if (bytes != null) {
                    val size = bytes.size.toLong()
                    if (size > limits.maxPhotoBytes || size > limits.maxTotalBytes - cachedTotal) {
                        throw HikeArchiveTooLargeException("Photo ${photo.id} exceeds archive size limit")
                    }
                    cachedTotal += size
                    cachedBytes[photo.id] = bytes
                    true
                } else {
                    false
                }
            },
            photoByteCount = { photo -> cachedBytes[photo.id]?.size?.toLong() },
            openPhotoStream = { photo -> cachedBytes.remove(photo.id)?.let(::ByteArrayInputStream) },
            output = output,
            limits = limits,
            allowedMissingPhotoIds = allowedMissingPhotoIds
        )
    }

    /**
     * Validates that [hike] and its included photos fit [limits] and have available originals
     * without retaining GPX bytes in memory, returning the bounded `.zip` file name.
     */
    fun validate(
        hike: Hike,
        stem: String = archiveStem(hike),
        hasPhoto: (HikePhoto) -> Boolean,
        photoByteCount: (HikePhoto) -> Long? = { null },
        limits: HikeArchiveLimits = HikeArchiveLimits(),
        allowedMissingPhotoIds: Set<String> = emptySet(),
        requiredPhotoIds: Set<String> = emptySet()
    ): String {
        val layout = prepareLayout(hike, stem, hasPhoto, limits)
        val maxGpxAllowed = minOf(limits.maxGpxBytes.toLong(), limits.maxTotalBytes - layout.credits.byteCount)
        val gpxBytesCount = GpxExporter.countUtf8Bytes(
            hike = hike,
            photoArchivePaths = layout.photoLinksById,
            maxBytes = maxGpxAllowed
        ) ?: throw HikeArchiveTooLargeException("GPX exceeds archive size limit")
        val photoBudget = limits.maxTotalBytes - gpxBytesCount - layout.credits.byteCount
        checkPhotoSizes(layout.includedPhotos, photoByteCount, limits, photoBudget)
        checkAvailability(layout.availability, allowedMissingPhotoIds, requiredPhotoIds)
        return "$stem.zip"
    }

    /**
     * Validates [hike] against [limits] and photo availability, preparing [PreparedHikeArchive]
     * for bounded streaming.
     */
    fun prepareArchive(
        hike: Hike,
        stem: String = archiveStem(hike),
        hasPhoto: (HikePhoto) -> Boolean,
        photoByteCount: (HikePhoto) -> Long? = { null },
        limits: HikeArchiveLimits = HikeArchiveLimits(),
        allowedMissingPhotoIds: Set<String> = emptySet(),
        requiredPhotoIds: Set<String> = emptySet()
    ): PreparedHikeArchive {
        val layout = prepareLayout(hike, stem, hasPhoto, limits)
        val maxGpxAllowed = minOf(limits.maxGpxBytes.toLong(), limits.maxTotalBytes - layout.credits.byteCount)
        val gpxBytes = GpxExporter.exportUtf8Bounded(
            hike = hike,
            photoArchivePaths = layout.photoLinksById,
            maxBytes = maxGpxAllowed
        ) ?: throw HikeArchiveTooLargeException("GPX exceeds archive size limit")
        val photoBudget = limits.maxTotalBytes - gpxBytes.size.toLong() - layout.credits.byteCount
        checkPhotoSizes(layout.includedPhotos, photoByteCount, limits, photoBudget)
        val availability = checkAvailability(layout.availability, allowedMissingPhotoIds, requiredPhotoIds)
        return PreparedHikeArchive(
            fileName = "$stem.zip",
            availability = availability,
            stem = stem,
            gpxBytes = gpxBytes,
            includedPhotos = layout.includedPhotos,
            credits = layout.credits,
            limits = limits
        )
    }

    /**
     * Streams the hike GPX, each available photo original (one stream at a time), and any Commons
     * attribution credits directly into [output] within [limits].
     */
    fun writeStreaming(
        hike: Hike,
        stem: String,
        hasPhoto: (HikePhoto) -> Boolean,
        openPhotoStream: (HikePhoto) -> InputStream?,
        output: OutputStream,
        photoByteCount: (HikePhoto) -> Long? = { null },
        limits: HikeArchiveLimits = HikeArchiveLimits(),
        allowedMissingPhotoIds: Set<String> = emptySet()
    ) {
        val prepared = prepareArchive(
            hike = hike,
            stem = stem,
            hasPhoto = hasPhoto,
            photoByteCount = photoByteCount,
            limits = limits,
            allowedMissingPhotoIds = allowedMissingPhotoIds
        )
        prepared.writeTo(output = output, openPhotoStream = openPhotoStream)
    }

    private fun prepareLayout(
        hike: Hike,
        stem: String,
        hasPhoto: (HikePhoto) -> Boolean,
        limits: HikeArchiveLimits
    ): PreparedLayout {
        requireArchive(limits.fitsHikeMetadata(hike)) {
            "Too many places, photos, or track points for one archive"
        }
        val orderedPhotos = OrderedHikePhotos.from(hike.photos).photos
        val photoLinksById = LinkedHashMap<String, String>()
        val includedPhotos = ArrayList<Pair<HikePhoto, String>>()
        val includedPhotoIds = LinkedHashSet<String>()
        val missingPhotoIds = LinkedHashSet<String>()
        val creditLines = ArrayList<String>()
        val creditedPhotos = ArrayList<Pair<HikePhoto, String>>()

        var exportedIndex = 0
        for (photo in orderedPhotos) {
            if (!photo.recordsPlaceOnly) {
                if (hasPhoto(photo)) {
                    exportedIndex += 1
                    requireArchive(exportedIndex <= limits.maxPhotos) { "Too many photos for one archive" }
                    val relativePath = "Photos/photo-$exportedIndex.${photo.pathExtension}"
                    includedPhotos.add(photo to "$stem/$relativePath")
                    includedPhotoIds.add(photo.id)
                    photoLinksById[photo.id] = relativePath
                    HikeArchiveCredits.textLine(relativePath, photo)?.let { line ->
                        creditLines.add(line)
                        creditedPhotos.add(photo to relativePath)
                    }
                } else {
                    missingPhotoIds.add(photo.id)
                }
            }
        }

        val credits = ArchiveCreditFiles(
            text = if (creditLines.isNotEmpty()) {
                creditLines.joinToString(separator = "\n", postfix = "\n").toByteArray(Charsets.UTF_8)
            } else {
                ByteArray(0)
            },
            data = HikeArchiveCredits.encodeData(creditedPhotos)
        )
        val entryCount = 1 + includedPhotos.size + credits.entryCount
        requireArchive(entryCount <= limits.maxEntries) { "Too many entries for one archive" }
        requireArchive(
            credits.text.size <= HikeArchiveCredits.MAX_FILE_BYTES &&
                credits.data.size <= HikeArchiveCredits.MAX_FILE_BYTES &&
                credits.byteCount <= limits.maxTotalBytes
        ) { "Credits exceed archive size limit" }
        return PreparedLayout(
            stem = stem,
            availability = HikeArchivePhotoAvailability(
                includedPhotoIds = includedPhotoIds,
                missingPhotoIds = missingPhotoIds
            ),
            includedPhotos = includedPhotos,
            photoLinksById = photoLinksById,
            credits = credits
        )
    }

    private fun checkPhotoSizes(
        includedPhotos: List<Pair<HikePhoto, String>>,
        photoByteCount: (HikePhoto) -> Long?,
        limits: HikeArchiveLimits,
        photoBudget: Long
    ) {
        requireArchive(photoBudget >= 0L) { "Archive exceeds total size limit" }
        var knownTotal = 0L
        for ((photo, _) in includedPhotos) {
            val size = photoByteCount(photo) ?: continue
            if (size < 0L) throw IOException("Invalid photo size for ${photo.id}")
            requireArchive(size <= limits.maxPhotoBytes && size <= photoBudget - knownTotal) {
                "Archive exceeds photo or total size limit"
            }
            knownTotal += size
        }
    }

    private inline fun requireArchive(condition: Boolean, message: () -> String) {
        if (!condition) throw HikeArchiveTooLargeException(message())
    }

    private class PreparedLayout(
        val stem: String,
        val availability: HikeArchivePhotoAvailability,
        val includedPhotos: List<Pair<HikePhoto, String>>,
        val photoLinksById: Map<String, String>,
        val credits: ArchiveCreditFiles
    )
}

/** The archive's `Credits.txt` and `Credits.json`, each empty when no exported photo is credited. */
internal class ArchiveCreditFiles(val text: ByteArray, val data: ByteArray) {
    val byteCount: Long
        get() = text.size.toLong() + data.size.toLong()

    val entryCount: Int
        get() = (if (text.isNotEmpty()) 1 else 0) + (if (data.isNotEmpty()) 1 else 0)
}

/**
 * Refuses an archive with no photo original at all, or one leaving out an original the caller did
 * not approve in [allowedMissingPhotoIds]. Each of [requiredPhotoIds], the originals the hiker was
 * told the archive would carry, must still be in it: one whose photo row has gone since counts as
 * missing too.
 */
private fun checkAvailability(
    availability: HikeArchivePhotoAvailability,
    allowedMissingPhotoIds: Set<String>,
    requiredPhotoIds: Set<String>
): HikeArchivePhotoAvailability {
    val vanished = requiredPhotoIds - availability.includedPhotoIds - availability.missingPhotoIds
    val checked = if (vanished.isEmpty()) {
        availability
    } else {
        availability.copy(missingPhotoIds = availability.missingPhotoIds + vanished)
    }
    if (!checked.hasIncludedPhotos) {
        throw HikeArchivePhotosUnavailableException(
            availability = checked,
            message = "No photo originals are available for this archive"
        )
    }
    val unapprovedMissing = checked.missingPhotoIds - allowedMissingPhotoIds
    if (unapprovedMissing.isNotEmpty()) {
        throw HikeArchivePhotosUnavailableException(
            availability = checked,
            message = "${unapprovedMissing.size} photo original(s) are unavailable for this archive"
        )
    }
    return checked
}
