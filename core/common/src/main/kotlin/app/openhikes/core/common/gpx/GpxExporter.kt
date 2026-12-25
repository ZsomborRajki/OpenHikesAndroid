package app.openhikes.core.common.gpx

import app.openhikes.core.model.ExportedGpx
import app.openhikes.core.model.GpxImportLimits
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.TrailPoint
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.text.BreakIterator
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Serializes a [Hike] into GPX 1.1 XML preserving `<trkseg>` pause boundaries, places,
 * XML 1.0 character safety, and grapheme/byte-safe export filenames.
 */
object GpxExporter {
    private const val FALLBACK_FILE_STEM = "Hike"
    private const val MAX_FILE_STEM_CHARS = 64
    private const val MAX_FILENAME_UTF8_BYTES = 255
    private const val CHARS_PER_POINT_ESTIMATE = 96
    private const val PREAMBLE_BYTES_ESTIMATE = 512
    private const val RESERVED_FILENAME_CHARS = "/\\:?%*|\"<>"

    private val FILE_DATE_FORMATTER: DateTimeFormatter = DateTimeFormatter.ISO_LOCAL_DATE

    fun export(hike: Hike, zoneId: ZoneId = ZoneId.systemDefault()): ExportedGpx = ExportedGpx(
        fileName = fileName(hike, zoneId),
        xml = exportXml(hike)
    )

    fun exportXml(hike: Hike, photoArchivePaths: Map<String, String> = emptyMap()): String {
        val sb = StringBuilder(PREAMBLE_BYTES_ESTIMATE + hike.route.size * CHARS_PER_POINT_ESTIMATE)
        GpxXmlWriter.appendGpx(sb, hike, photoArchivePaths)
        return sb.toString()
    }

    /** Streams the complete plain GPX to [output] and measures exactly what the reader will see. */
    fun writePlainGpx(hike: Hike, output: OutputStream, checkActive: () -> Unit = {}): GpxExportSize {
        val countedOutput = GpxCountingOutput(output, checkActive)
        val pointCount = OutputStreamWriter(countedOutput, Charsets.UTF_8).use { writer ->
            GpxXmlWriter.appendGpx(writer, hike, emptyMap())
        }
        return GpxExportSize(countedOutput.byteCount, pointCount)
    }

    internal fun countUtf8Bytes(
        hike: Hike,
        photoArchivePaths: Map<String, String> = emptyMap(),
        maxBytes: Long
    ): Long? {
        if (maxBytes < 0L) return null
        val out = BoundedUtf8Buffer(maxBytes = maxBytes, collectBytes = false)
        return if (writeGpxUtf8(out, hike, photoArchivePaths)) out.byteCount else null
    }

    internal fun fitsUtf8Bytes(
        hike: Hike,
        maxBytes: Long,
        photoArchivePaths: Map<String, String> = emptyMap()
    ): Boolean = countUtf8Bytes(hike, photoArchivePaths, maxBytes) != null

    internal fun exportUtf8Bounded(
        hike: Hike,
        photoArchivePaths: Map<String, String> = emptyMap(),
        maxBytes: Long
    ): ByteArray? {
        if (maxBytes < 0L) return null
        val out = BoundedUtf8Buffer(maxBytes = maxBytes, collectBytes = true)
        return if (writeGpxUtf8(out, hike, photoArchivePaths)) out.toByteArray() else null
    }

    private fun writeGpxUtf8(out: BoundedUtf8Buffer, hike: Hike, photoArchivePaths: Map<String, String>): Boolean =
        try {
            OutputStreamWriter(out, Charsets.UTF_8).use { writer ->
                GpxXmlWriter.appendGpx(writer, hike, photoArchivePaths)
            }
            true
        } catch (_: LimitExceededSignal) {
            false
        }

    fun fileName(hike: Hike, zoneId: ZoneId = ZoneId.systemDefault()): String {
        val dateText = Instant.ofEpochMilli(hike.dateEpochMillis).atZone(zoneId).toLocalDate()
            .format(FILE_DATE_FORMATTER)
        val suffix = "-$dateText.gpx"
        val availableBytes = MAX_FILENAME_UTF8_BYTES - suffix.toByteArray(Charsets.UTF_8).size
        return fileStem(hike.displayTitle, availableBytes) + suffix
    }

    /**
     * Sanitized, grapheme- and byte-bounded filename for a walk's exported JPEG share card
     * (e.g. `Thumsee Loop-2026-06-12.jpeg`).
     */
    fun shareCardFileName(
        hikeTitle: String,
        walkedAtEpochMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): String {
        val dateText = Instant.ofEpochMilli(walkedAtEpochMillis).atZone(zoneId).toLocalDate()
            .format(FILE_DATE_FORMATTER)
        val suffix = "-$dateText.jpeg"
        val availableBytes = MAX_FILENAME_UTF8_BYTES - suffix.toByteArray(Charsets.UTF_8).size
        return fileStem(hikeTitle, availableBytes) + suffix
    }

    private fun fileStem(name: String, availableUtf8Bytes: Int): String {
        val sanitized = buildString(name.length) {
            var offset = 0
            while (offset < name.length) {
                val cp = name.codePointAt(offset)
                offset += Character.charCount(cp)
                val isReserved = cp in 0..Char.MAX_VALUE.code &&
                    (RESERVED_FILENAME_CHARS.indexOf(cp.toChar()) >= 0 || Character.isISOControl(cp))
                if (isReserved) append('-') else appendCodePoint(cp)
            }
        }
        val trimmed = sanitized.trim { it.isWhitespace() || it == '.' }
        if (trimmed.isEmpty()) return FALLBACK_FILE_STEM

        val iterator = BreakIterator.getCharacterInstance(Locale.ROOT)
        iterator.setText(trimmed)
        var clusterCount = 0
        var utf8Bytes = 0
        var cutEnd = 0
        var start = iterator.first()
        var end = iterator.next()
        while (end != BreakIterator.DONE) {
            val cluster = trimmed.substring(start, end)
            val clusterBytes = cluster.toByteArray(Charsets.UTF_8).size
            if (clusterCount >= MAX_FILE_STEM_CHARS || utf8Bytes + clusterBytes > availableUtf8Bytes) {
                break
            }
            clusterCount += 1
            utf8Bytes += clusterBytes
            cutEnd = end
            start = end
            end = iterator.next()
        }
        val bounded = trimmed.substring(0, cutEnd).trim { it.isWhitespace() || it == '.' }
        return bounded.ifEmpty { FALLBACK_FILE_STEM }
    }

    private class LimitExceededSignal : RuntimeException()

    private class BoundedUtf8Buffer(private val maxBytes: Long, collectBytes: Boolean) : OutputStream() {
        var byteCount: Long = 0L
            private set
        private val buffer = if (collectBytes) ByteArrayOutputStream() else null

        override fun write(b: Int) {
            if (byteCount >= maxBytes) throw LimitExceededSignal()
            byteCount += 1L
            buffer?.write(b)
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            if (len <= 0) return
            if (len.toLong() > maxBytes - byteCount) throw LimitExceededSignal()
            byteCount += len.toLong()
            buffer?.write(b, off, len)
        }

        fun toByteArray(): ByteArray = buffer?.toByteArray() ?: ByteArray(0)
    }
}

/** Measures encoded bytes and every point element, including the reader's waypoints. */
data class GpxExportSize(val utf8Bytes: Long, val pointCount: Long) {
    fun exceedsImportLimits(limits: GpxImportLimits = GpxImportLimits()): Boolean =
        utf8Bytes > limits.maxFileSizeBytes || pointCount > limits.maxPointCount
}

/** The caller owns the stream. Closing the encoder flushes its bytes before measuring them. */
private class GpxCountingOutput(private val output: OutputStream, private val checkActive: () -> Unit) :
    OutputStream() {
    var byteCount: Long = 0L
        private set

    override fun write(value: Int) {
        checkActive()
        output.write(value)
        byteCount++
    }

    override fun write(bytes: ByteArray, offset: Int, length: Int) {
        checkActive()
        output.write(bytes, offset, length)
        byteCount += length
    }
}

private object GpxXmlWriter {
    private const val GPX_NAMESPACE = "http://www.topografix.com/GPX/1/1"
    private const val XSI_NAMESPACE = "http://www.w3.org/2001/XMLSchema-instance"
    private const val SCHEMA_LOCATION =
        "http://www.topografix.com/GPX/1/1 http://www.topografix.com/GPX/1/1/gpx.xsd"

    fun appendGpx(sb: Appendable, hike: Hike, photoArchivePaths: Map<String, String>): Long {
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        sb.append("<gpx version=\"1.1\" creator=\"OpenHikes\"")
        sb.append(" xmlns=\"$GPX_NAMESPACE\"")
        sb.append(" xmlns:xsi=\"$XSI_NAMESPACE\"")
        sb.append(" xsi:schemaLocation=\"$SCHEMA_LOCATION\">\n")
        appendMetadata(sb, hike)
        appendPlaces(sb, hike.places)
        val photoMarkerCount = appendPhotos(sb, hike.orderedPhotos, photoArchivePaths)
        appendTrack(sb, hike)
        sb.append("</gpx>\n")
        return hike.route.size.toLong() + hike.places.size + photoMarkerCount
    }

    private fun appendMetadata(sb: Appendable, hike: Hike) {
        sb.append("  <metadata>\n")
        sb.append("    <name>").appendEscaped(hike.displayTitle).append("</name>\n")
        hike.trackDescription?.let { desc ->
            sb.append("    <desc>").appendEscaped(desc).append("</desc>\n")
        }
        hike.author?.let { author ->
            sb.append("    <author>\n")
            sb.append("      <name>").appendEscaped(author).append("</name>\n")
            sb.append("    </author>\n")
        }
        val dateIso = DateTimeFormatter.ISO_INSTANT.format(Instant.ofEpochMilli(hike.dateEpochMillis))
        sb.append("    <time>$dateIso</time>\n")
        hike.keywords?.let { keywords ->
            sb.append("    <keywords>").appendEscaped(keywords).append("</keywords>\n")
        }
        sb.append("  </metadata>\n")
    }

    private fun appendPlaces(sb: Appendable, places: List<TrailPoint>) {
        for (place in places) {
            val lat = String.format(Locale.US, "%.7f", place.coordinate.latitude)
            val lon = GpxCoordinateFormat.longitude(place.coordinate.longitude)
            sb.append("  <wpt lat=\"$lat\" lon=\"$lon\">\n")
            place.elevationMeters?.takeIf { it.isFinite() }?.let { ele ->
                sb.append("    <ele>${String.format(Locale.US, "%.2f", ele)}</ele>\n")
            }
            val placeName = GpxWaypointKind.writtenPlaceName(place.name, place.symbol)
            sb.append("    <name>").appendEscaped(placeName).append("</name>\n")
            if (place.note.isNotBlank()) {
                sb.append("    <desc>").appendEscaped(place.note).append("</desc>\n")
            }
            place.osm?.let { osm ->
                sb.append("    <link href=\"").appendEscaped(osm.url).append("\"/>\n")
            }
            place.symbol?.takeIf { it.isNotBlank() }?.let { sym ->
                sb.append("    <sym>").appendEscaped(sym).append("</sym>\n")
            }
            sb.append("  </wpt>\n")
        }
    }

    private fun appendPhotos(sb: Appendable, photos: List<HikePhoto>, photoArchivePaths: Map<String, String>): Int {
        var markerCount = 0
        for (photo in photos) {
            val coordinate = photo.coordinate ?: continue
            markerCount++
            val lat = String.format(Locale.US, "%.7f", coordinate.latitude)
            val lon = GpxCoordinateFormat.longitude(coordinate.longitude)
            val iso = DateTimeFormatter.ISO_INSTANT.format(Instant.ofEpochMilli(photo.capturedAtEpochMillis))
            sb.append("  <wpt lat=\"$lat\" lon=\"$lon\">\n")
            sb.append("    <time>$iso</time>\n")
            sb.append("    <name>Photo</name>\n")
            val author = photo.importedAuthorName?.trim()?.takeIf { it.isNotEmpty() }
            val licenseName = photo.license?.name?.trim()?.takeIf { it.isNotEmpty() }
            val credit = when {
                author != null && licenseName != null -> "Photo by $author · $licenseName"
                author != null -> "Photo by $author"
                licenseName != null -> "Photo · $licenseName"
                else -> null
            }
            credit?.let { sb.append("    <desc>").appendEscaped(it).append("</desc>\n") }
            photoArchivePaths[photo.id]?.let { relativePath ->
                sb.append("    <link href=\"").appendEscaped(relativePath).append("\"/>\n")
            }
            photo.license?.sourceUrl?.takeIf { it.isNotBlank() }?.let { sourceUrl ->
                sb.append("    <link href=\"").appendEscaped(sourceUrl).append("\"/>\n")
            }
            sb.append("    <sym>Photo</sym>\n")
            sb.append("  </wpt>\n")
        }
        return markerCount
    }

    private fun appendTrack(sb: Appendable, hike: Hike) {
        sb.append("  <trk>\n")
        sb.append("    <name>").appendEscaped(hike.displayTitle).append("</name>\n")
        hike.trackDescription?.let { desc ->
            sb.append("    <desc>").appendEscaped(desc).append("</desc>\n")
        }
        sb.append("    <trkseg>\n")
        hike.route.forEachIndexed { index, point ->
            if (index > 0 && point.isPauseBoundary) {
                sb.append("    </trkseg>\n")
                sb.append("    <trkseg>\n")
            }
            appendPoint(sb, point)
        }
        sb.append("    </trkseg>\n")
        sb.append("  </trk>\n")
    }

    private fun appendPoint(sb: Appendable, point: RouteCoordinate) {
        val lat = String.format(Locale.US, "%.7f", point.latitude)
        val lon = GpxCoordinateFormat.longitude(point.longitude)
        val attrs = "lat=\"$lat\" lon=\"$lon\""
        val elevation = point.elevationMeters?.takeIf { it.isFinite() }
        val timestamp = point.timestampEpochMillis
        if (elevation == null && timestamp == null) {
            sb.append("      <trkpt $attrs/>\n")
            return
        }
        sb.append("      <trkpt $attrs>\n")
        if (elevation != null) {
            sb.append("        <ele>${String.format(Locale.US, "%.2f", elevation)}</ele>\n")
        }
        if (timestamp != null) {
            val iso = DateTimeFormatter.ISO_INSTANT.format(Instant.ofEpochMilli(timestamp))
            sb.append("        <time>$iso</time>\n")
        }
        sb.append("      </trkpt>\n")
    }
}

private fun Appendable.appendEscaped(text: String): Appendable {
    var start = 0
    var offset = 0
    while (offset < text.length) {
        val codePoint = text.codePointAt(offset)
        val next = offset + Character.charCount(codePoint)
        val replacement = when (codePoint) {
            '&'.code -> "&amp;"
            '<'.code -> "&lt;"
            '>'.code -> "&gt;"
            '"'.code -> "&quot;"
            '\''.code -> "&apos;"
            else -> if (isValidXmlScalar(codePoint)) null else ""
        }
        if (replacement != null) {
            append(text, start, offset)
            append(replacement)
            start = next
        } else if (next - start >= XML_TEXT_CHUNK_SIZE) {
            append(text, start, next)
            start = next
        }
        offset = next
    }
    return append(text, start, offset)
}

private const val XML_TEXT_CHUNK_SIZE = 4_096
private const val FIRST_PRINTABLE_XML_SCALAR = 0x20
private const val MAX_BMP_XML_SCALAR = 0xD7FF
private const val MIN_BMP_AFTER_SURROGATES_SCALAR = 0xE000
private const val MAX_VALID_BMP_XML_SCALAR = 0xFFFD
private const val MIN_SUPPLEMENTARY_XML_SCALAR = 0x10000
private const val MAX_UNICODE_XML_SCALAR = 0x10FFFF

private fun isValidXmlScalar(codePoint: Int): Boolean = codePoint == '\t'.code ||
    codePoint == '\n'.code ||
    codePoint == '\r'.code ||
    codePoint in FIRST_PRINTABLE_XML_SCALAR..MAX_BMP_XML_SCALAR ||
    codePoint in MIN_BMP_AFTER_SURROGATES_SCALAR..MAX_VALID_BMP_XML_SCALAR ||
    codePoint in MIN_SUPPLEMENTARY_XML_SCALAR..MAX_UNICODE_XML_SCALAR
