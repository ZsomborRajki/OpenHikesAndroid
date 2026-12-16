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
 * Validated archive layout ready to stream its GPX, photo originals, and credits into a ZIP.
 */
class PreparedHikeArchive internal constructor(
    val fileName: String,
    private val stem: String,
    private val gpxBytes: ByteArray,
    private val includedPhotos: List<Pair<HikePhoto, String>>,
    private val creditsBytes: ByteArray,
    private val limits: HikeArchiveLimits
) {
    val entryCount: Int
        get() = 1 + includedPhotos.size + if (creditsBytes.isNotEmpty()) 1 else 0

    fun writeTo(output: OutputStream, openPhotoStream: (HikePhoto) -> InputStream?) {
        val buffer = ByteArray(STREAM_BUFFER_BYTES)
        var remainingPhotoBudget = limits.maxTotalBytes - gpxBytes.size.toLong() - creditsBytes.size.toLong()
        ZipOutputStream(output).use { zip ->
            writeEntry(zip, "$stem/$stem.gpx", gpxBytes)
            for ((photo, entryPath) in includedPhotos) {
                val entryMax = minOf(limits.maxPhotoBytes, remainingPhotoBudget)
                val stream = openPhotoStream(photo)
                    ?: throw IOException("Missing photo stream for ${photo.id}")
                val copied = stream.use { input ->
                    writeBoundedStreamEntry(zip, entryPath, input, buffer, entryMax)
                }
                remainingPhotoBudget -= copied
            }
            if (creditsBytes.isNotEmpty()) {
                writeEntry(zip, "$stem/Credits.txt", creditsBytes)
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
 * - `<stem>/Credits.txt` (emitted whenever any exported photo carries an open license)
 */
object HikePhotoArchiveBuilder {
    fun fileName(hike: Hike, zoneId: ZoneId = ZoneId.systemDefault()): String = "${archiveStem(hike, zoneId)}.zip"

    fun archiveStem(hike: Hike, zoneId: ZoneId = ZoneId.systemDefault()): String =
        GpxExporter.fileName(hike, zoneId).removeSuffix(".gpx")

    fun build(
        hike: Hike,
        readPhotoBytes: (HikePhoto) -> ByteArray?,
        zoneId: ZoneId = ZoneId.systemDefault(),
        limits: HikeArchiveLimits = HikeArchiveLimits()
    ): ExportedHikeArchive {
        val stem = archiveStem(hike, zoneId)
        val out = ByteArrayOutputStream()
        writeTo(hike = hike, stem = stem, readPhotoBytes = readPhotoBytes, output = out, limits = limits)
        return ExportedHikeArchive(fileName = "$stem.zip", zipBytes = out.toByteArray())
    }

    fun writeTo(
        hike: Hike,
        stem: String,
        readPhotoBytes: (HikePhoto) -> ByteArray?,
        output: OutputStream,
        limits: HikeArchiveLimits = HikeArchiveLimits()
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
            limits = limits
        )
    }

    /**
     * Validates that [hike] and its included photos fit [limits] without retaining GPX bytes in
     * memory, returning the bounded `.zip` file name.
     */
    fun validate(
        hike: Hike,
        stem: String = archiveStem(hike),
        hasPhoto: (HikePhoto) -> Boolean,
        photoByteCount: (HikePhoto) -> Long? = { null },
        limits: HikeArchiveLimits = HikeArchiveLimits()
    ): String {
        val layout = prepareLayout(hike, stem, hasPhoto, limits)
        val maxGpxAllowed = minOf(limits.maxGpxBytes.toLong(), limits.maxTotalBytes - layout.creditsBytes.size.toLong())
        val gpxBytesCount = GpxExporter.countUtf8Bytes(
            hike = hike,
            photoArchivePaths = layout.photoLinksById,
            maxBytes = maxGpxAllowed
        ) ?: throw HikeArchiveTooLargeException("GPX exceeds archive size limit")
        val photoBudget = limits.maxTotalBytes - gpxBytesCount - layout.creditsBytes.size.toLong()
        checkPhotoSizes(layout.includedPhotos, photoByteCount, limits, photoBudget)
        return "$stem.zip"
    }

    /**
     * Validates [hike] against [limits] and prepares [PreparedHikeArchive] for bounded streaming.
     */
    fun prepareArchive(
        hike: Hike,
        stem: String = archiveStem(hike),
        hasPhoto: (HikePhoto) -> Boolean,
        photoByteCount: (HikePhoto) -> Long? = { null },
        limits: HikeArchiveLimits = HikeArchiveLimits()
    ): PreparedHikeArchive {
        val layout = prepareLayout(hike, stem, hasPhoto, limits)
        val maxGpxAllowed = minOf(limits.maxGpxBytes.toLong(), limits.maxTotalBytes - layout.creditsBytes.size.toLong())
        val gpxBytes = GpxExporter.exportUtf8Bounded(
            hike = hike,
            photoArchivePaths = layout.photoLinksById,
            maxBytes = maxGpxAllowed
        ) ?: throw HikeArchiveTooLargeException("GPX exceeds archive size limit")
        val photoBudget = limits.maxTotalBytes - gpxBytes.size.toLong() - layout.creditsBytes.size.toLong()
        checkPhotoSizes(layout.includedPhotos, photoByteCount, limits, photoBudget)
        return PreparedHikeArchive(
            fileName = "$stem.zip",
            stem = stem,
            gpxBytes = gpxBytes,
            includedPhotos = layout.includedPhotos,
            creditsBytes = layout.creditsBytes,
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
        limits: HikeArchiveLimits = HikeArchiveLimits()
    ) {
        val prepared = prepareArchive(
            hike = hike,
            stem = stem,
            hasPhoto = hasPhoto,
            photoByteCount = photoByteCount,
            limits = limits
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
        val creditLines = ArrayList<String>()

        var exportedIndex = 0
        for (photo in orderedPhotos) {
            if (!photo.recordsPlaceOnly && hasPhoto(photo)) {
                exportedIndex += 1
                requireArchive(exportedIndex <= limits.maxPhotos) { "Too many photos for one archive" }
                val relativePath = "Photos/photo-$exportedIndex.${photo.pathExtension}"
                includedPhotos.add(photo to "$stem/$relativePath")
                photoLinksById[photo.id] = relativePath
                photo.license?.let { license ->
                    val author = photo.importedAuthorName?.takeIf { it.isNotBlank() } ?: "Unknown author"
                    val licenseDetail = license.url?.let { "${license.name} ($it)" } ?: license.name
                    creditLines.add("$relativePath — Photo by $author · $licenseDetail · ${license.sourceUrl}")
                }
            }
        }

        val entryCount = 1 + includedPhotos.size + if (creditLines.isNotEmpty()) 1 else 0
        requireArchive(entryCount <= limits.maxEntries) { "Too many entries for one archive" }
        val creditsBytes = if (creditLines.isNotEmpty()) {
            creditLines.joinToString(separator = "\n", postfix = "\n").toByteArray(Charsets.UTF_8)
        } else {
            ByteArray(0)
        }
        requireArchive(creditsBytes.size.toLong() <= limits.maxTotalBytes) { "Credits exceed archive size limit" }
        return PreparedLayout(
            stem = stem,
            includedPhotos = includedPhotos,
            photoLinksById = photoLinksById,
            creditsBytes = creditsBytes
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
        val includedPhotos: List<Pair<HikePhoto, String>>,
        val photoLinksById: Map<String, String>,
        val creditsBytes: ByteArray
    )
}
