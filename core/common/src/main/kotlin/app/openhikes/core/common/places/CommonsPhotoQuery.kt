package app.openhikes.core.common.places

import app.openhikes.core.common.BoundedText
import app.openhikes.core.common.TextBound
import app.openhikes.core.model.CommonsPhotoCandidate
import app.openhikes.core.model.CommonsPhotoCredit
import app.openhikes.core.model.CommonsPhotoFile
import app.openhikes.core.model.CommonsPhotoLicense
import app.openhikes.core.model.GeoCoordinate
import java.net.URI
import java.net.URLEncoder
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject

/**
 * Batched `prop=imageinfo` response preserving every answered page ID (including rejected pages)
 * so callers can negatively cache unusable Commons files without re-fetching them.
 */
data class CommonsImageInfoResult(val files: List<CommonsPhotoFile>, val answeredPageIds: Set<Int>)

/**
 * What Commons answered about one file asked for by name ([CommonsPhotoQuery.imageInfoUrl]).
 * [CommonsPhotoQuery.decodeNamedFile] returns `null` when the answer says nothing usable this time.
 */
sealed interface CommonsNamedFileAnswer {
    /** A file this app may show, with its thumbnail and its credit as Commons gives it now. */
    data class File(val file: CommonsPhotoFile) : CommonsNamedFileAnswer

    /** Commons answered, and it is not one: deleted, never there, or no longer shown here. */
    data object Refused : CommonsNamedFileAnswer
}

/** What Commons answered about one revision of a file ([CommonsPhotoQuery.revisionsUrl]). */
sealed interface CommonsRevisionAnswer {
    /** Where that revision's thumbnail is. */
    data class Thumbnail(val url: String) : CommonsRevisionAnswer

    /** The file, or that revision of it, is gone. */
    data object Refused : CommonsRevisionAnswer

    /** Nothing usable came back this time. */
    data object Unanswered : CommonsRevisionAnswer
}

/**
 * Parses Wikimedia Commons `DateTimeOriginal` metadata values (EXIF colons, ISO-8601, `<time>`
 * tags, date-only strings) with upload `timestamp` fallback.
 *
 * A camera writes its own local time and no zone. Such a reading is taken in the phone's zone, the
 * one the screens show it in, so the date shown is the one the file gives.
 */
object CommonsDate {
    private const val EARLIEST_PHOTOGRAPH_YEAR = 1826
    private const val MAX_YEAR = 9999
    private const val MAX_MONTH = 12
    private const val MAX_HOUR = 23
    private const val MAX_MINUTE = 59
    private const val MAX_SECOND = 59
    private val TIME_TAG_DATETIME = Regex("""datetime\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val DATE_TIME_PATTERN = Regex(
        """(\d{4})[-:](\d{2})[-:](\d{2})(?:[T\s]+(\d{2}):(\d{2})(?::(\d{2}))?)?"""
    )

    /** [zone] is the zone a reading that names none is in: the phone's. */
    fun parseEpochMillis(dateTimeOriginal: String?, uploadTimestamp: String?, zone: ZoneId): Long =
        parseOriginal(dateTimeOriginal, zone) ?: parseIsoInstant(uploadTimestamp) ?: 0L

    fun parseOriginal(raw: String?, zone: ZoneId): Long? = candidates(raw).firstNotNullOfOrNull { candidate ->
        parseIsoInstant(candidate) ?: parseDateTimeMatch(candidate)?.let { epochMillis(it, zone) }
    }

    /** The time [parseOriginal] reads in the zone it is given, or `null` when [raw] names its own or gives none. */
    fun parseWithoutZone(raw: String?): LocalDateTime? = candidates(raw)
        .firstOrNull { parseIsoInstant(it) != null || parseDateTimeMatch(it) != null }
        ?.takeIf { parseIsoInstant(it) == null }
        ?.let(::parseDateTimeMatch)

    /** When [written], a time that names no zone, was in [zone]. */
    fun epochMillis(written: LocalDateTime, zone: ZoneId): Long = written.atZone(zone).toInstant().toEpochMilli()

    private fun candidates(raw: String?): List<String> = if (raw.isNullOrBlank()) {
        emptyList()
    } else {
        listOfNotNull(TIME_TAG_DATETIME.find(raw)?.groupValues?.getOrNull(1), CommonsText.plain(raw))
    }

    private fun parseIsoInstant(raw: String?): Long? {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() }
        val instant = trimmed?.let {
            runCatching { Instant.parse(it) }.getOrNull()
                ?: runCatching { OffsetDateTime.parse(it).toInstant() }.getOrNull()
        }
        val year = instant?.atZone(ZoneOffset.UTC)?.year
        return if (instant != null && year != null && year in EARLIEST_PHOTOGRAPH_YEAR..MAX_YEAR) {
            instant.toEpochMilli()
        } else {
            null
        }
    }

    private fun parseDateTimeMatch(raw: String): LocalDateTime? {
        val match = DATE_TIME_PATTERN.find(raw)
        val year = match?.groupValues?.get(1)?.toIntOrNull()
        val month = match?.groupValues?.get(2)?.toIntOrNull()
        val day = match?.groupValues?.get(3)?.toIntOrNull()
        val hour = match?.groupValues?.get(4)?.toIntOrNull() ?: 0
        val minute = match?.groupValues?.get(5)?.toIntOrNull() ?: 0
        val second = match?.groupValues?.get(6)?.toIntOrNull() ?: 0
        val valid = year != null &&
            month != null &&
            day != null &&
            year in EARLIEST_PHOTOGRAPH_YEAR..MAX_YEAR &&
            month in 1..MAX_MONTH &&
            hour in 0..MAX_HOUR &&
            minute in 0..MAX_MINUTE &&
            second in 0..MAX_SECOND
        val date = if (valid) runCatching { LocalDate.of(year, month, day) }.getOrNull() else null
        return date?.let { LocalDateTime.of(it, LocalTime.of(hour, minute, second)) }
    }
}

/**
 * Failure decoding or querying Wikimedia Commons.
 */
class CommonsApiException(val code: String, val isBusy: Boolean) : Exception("Commons API error: $code")

/**
 * License allowlist matching iOS OpenHikes: only Creative Commons attribution, CC0, and Public
 * Domain licenses without `-NC` or `-ND` clauses are displayed.
 */
object CommonsLicense {
    private val acceptedPrefixes = listOf("CC BY", "CC0", "Public domain")
    private val refusedClauses = listOf("-NC", "-ND")

    fun accepted(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        val allowed = acceptedPrefixes.any { trimmed.startsWith(it) } &&
            refusedClauses.none { trimmed.contains(it) }
        return if (allowed) trimmed else null
    }
}

/**
 * Strips MediaWiki HTML tags/entities and user-page namespace prefixes from Commons extmetadata.
 */
object CommonsText {
    private val userPrefixes = listOf("User:", "Benutzer:")
    private val tagRegex = Regex("<[^>]*>")
    private val numericEntityRegex = Regex("&#(x?)([0-9A-Fa-f]+);")
    private val whitespaceRegex = Regex("\\s+")
    private val namedEntities = listOf(
        "&apos;" to "'",
        "&gt;" to ">",
        "&lt;" to "<",
        "&nbsp;" to " ",
        "&quot;" to "\"",
        "&amp;" to "&"
    )

    fun author(html: String?): String? {
        if (html == null) return null
        var text = plain(html)
        for (prefix in userPrefixes) {
            if (text.startsWith(prefix)) {
                text = text.removePrefix(prefix)
            }
        }
        return BoundedText.bounded(text, TextBound.CREDIT)
    }

    fun link(raw: String?): String? {
        val trimmed = raw?.let(::plain)?.takeIf { it.isNotEmpty() }
        val absolute = trimmed?.let { if (it.startsWith("//")) "https:$it" else it }
        val scheme = absolute?.let { runCatching { URI(it) }.getOrNull()?.scheme?.lowercase(Locale.ROOT) }
        return if (scheme == "https" || scheme == "http") absolute else null
    }

    fun plain(html: String): String {
        val untagged = tagRegex.replace(html, " ")
        var decoded = numericEntityRegex.replace(untagged) { match ->
            val radix = if (match.groupValues[1].isEmpty()) DECIMAL_RADIX else HEX_RADIX
            val codePoint = match.groupValues[2].toIntOrNull(radix)
            if (codePoint != null && Character.isValidCodePoint(codePoint)) {
                String(Character.toChars(codePoint))
            } else {
                ""
            }
        }
        for ((entity, replacement) in namedEntities) {
            decoded = decoded.replace(entity, replacement)
        }
        return whitespaceRegex.replace(decoded.trim(), " ")
    }

    private const val DECIMAL_RADIX = 10
    private const val HEX_RADIX = 16
}

/**
 * Pure-JVM Wikimedia Commons `imageinfo` URL builder, metadata validator, and image magic check.
 */
@Suppress("TooManyFunctions")
object CommonsPhotoQuery {
    const val ENDPOINT = "https://commons.wikimedia.org/w/api.php"
    const val THUMBNAIL_WIDTH = 960
    const val MINIMUM_WIDTH = 640
    const val PHOTOGRAPH_MIME = "image/jpeg"
    const val GEOSEARCH_LIMIT = 500
    const val IMAGEINFO_BATCH_LIMIT = 50
    const val MINIMUM_GEOSEARCH_RADIUS_METERS = 10
    const val MAXIMUM_GEOSEARCH_RADIUS_METERS = 10_000

    val IMAGE_HOSTS: Set<String> = setOf("thumb.wikimedia.org", "upload.wikimedia.org")

    private val busyCodes: Set<String> = setOf("cirrussearch-too-busy-error", "maxlag", "ratelimited")
    private val json = Json { ignoreUnknownKeys = true }
    private const val EXTMETADATA_FILTER = "Artist|DateTimeOriginal|LicenseShortName|LicenseUrl|Restrictions"

    fun geosearchUrl(center: GeoCoordinate, radiusMeters: Double): String {
        val radius = radiusMeters.roundToInt().coerceIn(
            MINIMUM_GEOSEARCH_RADIUS_METERS,
            MAXIMUM_GEOSEARCH_RADIUS_METERS
        )
        val coord = String.format(Locale.US, "%.6f%%7C%.6f", center.latitude, center.longitude)
        return "$ENDPOINT?action=query&format=json&formatversion=2" +
            "&list=geosearch" +
            "&gscoord=$coord" +
            "&gsradius=$radius" +
            "&gsnamespace=6" +
            "&gsprimary=primary" +
            "&gslimit=$GEOSEARCH_LIMIT"
    }

    fun imageInfoUrl(fileTitle: String): String {
        val prefixed = "File:$fileTitle"
        val encodedTitle = URLEncoder.encode(prefixed, Charsets.UTF_8.name())
            .replace("+", "%20")
        return "$ENDPOINT?action=query&format=json&formatversion=2" +
            "&titles=$encodedTitle" +
            "&prop=imageinfo" +
            "&iiprop=url%7Cmime%7Csize%7Ctimestamp%7Csha1%7Cextmetadata" +
            "&iiurlwidth=$THUMBNAIL_WIDTH" +
            "&iiextmetadatafilter=${URLEncoder.encode(EXTMETADATA_FILTER, Charsets.UTF_8.name())}"
    }

    /**
     * Every revision of the file named [fileTitle] (newest first, up to [IMAGEINFO_BATCH_LIMIT]),
     * each with its SHA-1 and its thumbnail at [THUMBNAIL_WIDTH]: where a saved copy pinned to a
     * revision the file has since moved past finds its own picture.
     */
    fun revisionsUrl(fileTitle: String): String {
        val encodedTitle = URLEncoder.encode("File:$fileTitle", Charsets.UTF_8.name())
            .replace("+", "%20")
        return "$ENDPOINT?action=query&format=json&formatversion=2" +
            "&titles=$encodedTitle" +
            "&prop=imageinfo" +
            "&iiprop=url%7Csha1" +
            "&iiurlwidth=$THUMBNAIL_WIDTH" +
            "&iilimit=$IMAGEINFO_BATCH_LIMIT"
    }

    fun imageInfoUrl(pageIds: List<Int>): String? {
        val valid = pageIds.filter { it > 0 }.distinct().take(IMAGEINFO_BATCH_LIMIT)
        if (valid.isEmpty()) return null
        val joined = valid.joinToString(separator = "%7C")
        return "$ENDPOINT?action=query&format=json&formatversion=2" +
            "&pageids=$joined" +
            "&prop=imageinfo" +
            "&iiprop=url%7Cmime%7Csize%7Ctimestamp%7Csha1%7Cextmetadata" +
            "&iiurlwidth=$THUMBNAIL_WIDTH" +
            "&iiextmetadatafilter=${URLEncoder.encode(EXTMETADATA_FILTER, Charsets.UTF_8.name())}"
    }

    fun decodeGeosearchCandidates(bytes: ByteArray): List<CommonsPhotoCandidate> {
        val root = parseCheckedRoot(bytes)
        val query = root["query"] as? JsonObject
        val results = query?.get("geosearch") as? JsonArray ?: return emptyList()
        return results.mapNotNull(::parseGeosearchCandidate)
    }

    /** [zone] is the zone a capture time with none of its own is read in; see [CommonsDate]. */
    fun decodeImageInfo(bytes: ByteArray, zone: ZoneId = ZoneId.systemDefault()): CommonsImageInfoResult {
        val root = parseCheckedRoot(bytes)
        val query = root["query"] as? JsonObject
        val pages = query?.get("pages") as? JsonArray ?: return CommonsImageInfoResult(emptyList(), emptySet())
        val answered = HashSet<Int>(pages.size)
        val files = ArrayList<CommonsPhotoFile>()
        for (element in pages) {
            val page = element as? JsonObject
            val pageId = page?.get("pageid")?.asIntOrNull()
            if (pageId != null) {
                val isMissing = (page["missing"] as? JsonPrimitive)?.contentOrNull == "true"
                val imageInfo = (page["imageinfo"] as? JsonArray)?.firstOrNull() as? JsonObject
                val hasThumbError = imageInfo?.get("thumberror")?.asStringOrNull() != null
                if (isMissing || (imageInfo != null && !hasThumbError)) {
                    answered.add(pageId)
                }
                if (imageInfo != null && !hasThumbError) {
                    parsePhotoFile(pageId, imageInfo, zone)?.let(files::add)
                }
            }
        }
        return CommonsImageInfoResult(files = files, answeredPageIds = answered)
    }

    /**
     * What an answer to [imageInfoUrl] for one file name says about it, or `null` when it says
     * nothing usable this time (no page, or a thumbnail Commons failed to make just now).
     * [zone] is as in [decodeImageInfo].
     */
    fun decodeNamedFile(bytes: ByteArray, zone: ZoneId = ZoneId.systemDefault()): CommonsNamedFileAnswer? {
        val root = parseCheckedRoot(bytes)
        val page = ((root["query"] as? JsonObject)?.get("pages") as? JsonArray)?.firstOrNull() as? JsonObject
            ?: return null
        val pageId = page["pageid"]?.asIntOrNull()
        val imageInfo = (page["imageinfo"] as? JsonArray)?.firstOrNull() as? JsonObject
        return when {
            pageId != null && imageInfo != null && imageInfo["thumberror"]?.asStringOrNull() != null -> null
            pageId != null && imageInfo != null ->
                parsePhotoFile(pageId, imageInfo, zone)?.let(CommonsNamedFileAnswer::File)
                    ?: CommonsNamedFileAnswer.Refused
            page.isFlagged("missing") || page.isFlagged("invalid") -> CommonsNamedFileAnswer.Refused
            else -> null
        }
    }

    /** The thumbnail of the revision whose SHA-1 is [sha1], in an answer to [revisionsUrl]. */
    fun decodeRevisionThumbnail(sha1: String, bytes: ByteArray): CommonsRevisionAnswer {
        val root = parseCheckedRoot(bytes)
        val page = ((root["query"] as? JsonObject)?.get("pages") as? JsonArray)?.firstOrNull() as? JsonObject
        val revisions = (page?.get("imageinfo") as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
        val revision = revisions.firstOrNull { it["sha1"]?.asStringOrNull().equals(sha1, ignoreCase = true) }
        val thumbnail = revision?.get("thumburl")?.asStringOrNull()
        return when {
            page == null -> CommonsRevisionAnswer.Unanswered
            page.isFlagged("missing") || page.isFlagged("invalid") -> CommonsRevisionAnswer.Refused
            revisions.isEmpty() -> CommonsRevisionAnswer.Unanswered
            revision == null -> CommonsRevisionAnswer.Refused
            revision["thumberror"]?.asStringOrNull() != null -> CommonsRevisionAnswer.Unanswered
            thumbnail != null && isAllowedImageUrl(thumbnail) -> CommonsRevisionAnswer.Thumbnail(thumbnail)
            else -> CommonsRevisionAnswer.Refused
        }
    }

    /** Whether [raw] is an HTTPS address on one of [IMAGE_HOSTS], the only hosts a picture is taken from. */
    fun isAllowedImageUrl(raw: String): Boolean {
        val uri = runCatching { URI(raw) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        val host = uri.host?.lowercase(Locale.ROOT)
        return scheme == "https" && host != null && host in IMAGE_HOSTS
    }

    fun isValidImageBytes(bytes: ByteArray): Boolean {
        val isJpeg = bytes.size >= JPEG_MIN_BYTES &&
            bytes[0] == JPEG_MAGIC_0 &&
            bytes[1] == JPEG_MAGIC_1 &&
            bytes[2] == JPEG_MAGIC_2
        val isPng = bytes.size >= PNG_MIN_BYTES &&
            bytes[0] == PNG_MAGIC_0 &&
            bytes[1] == PNG_MAGIC_1 &&
            bytes[2] == PNG_MAGIC_2 &&
            bytes[3] == PNG_MAGIC_3
        return isJpeg || isPng
    }

    private fun parseCheckedRoot(bytes: ByteArray): JsonObject {
        val root = json.parseToJsonElement(bytes.decodeToString()).jsonObject
        val errorCode = (root["error"] as? JsonObject)?.get("code")?.asStringOrNull()
        if (errorCode != null) {
            throw CommonsApiException(code = errorCode, isBusy = errorCode in busyCodes)
        }
        return root
    }

    private fun parseGeosearchCandidate(element: JsonElement): CommonsPhotoCandidate? {
        val obj = element as? JsonObject
        val pageId = obj?.get("pageid")?.asIntOrNull()?.takeIf { it > 0 }
        val lat = obj?.get("lat")?.asDoubleOrNull()
        val lon = obj?.get("lon")?.asDoubleOrNull()
        val valid = pageId != null &&
            lat != null &&
            lon != null &&
            GeoCoordinate.isOnGlobe(lat, lon)
        return if (valid) {
            CommonsPhotoCandidate(
                pageId = pageId,
                coordinate = GeoCoordinate(latitude = lat, longitude = lon),
                title = obj["title"]?.asStringOrNull()
            )
        } else {
            null
        }
    }

    private fun parsePhotoFile(pageId: Int, info: JsonObject, zone: ZoneId): CommonsPhotoFile? {
        val mime = info["mime"]?.asStringOrNull()
        val width = info["width"]?.asIntOrNull() ?: 0
        val ext = info["extmetadata"] as? JsonObject
        val restrictions = ext.metadataValue("Restrictions")
        val thumbUrl = info["thumburl"]?.asStringOrNull()?.takeIf(::isAllowedImageUrl)
        val sourceUrl = info["descriptionurl"]?.asStringOrNull()?.takeIf(::isHttpsUrl)
        val licenseName = CommonsLicense.accepted(ext.metadataValue("LicenseShortName"))
        val valid = mime == PHOTOGRAPH_MIME &&
            width >= MINIMUM_WIDTH &&
            restrictions.isNullOrEmpty() &&
            thumbUrl != null &&
            sourceUrl != null &&
            licenseName != null
        return if (valid) {
            val original = ext.metadataValue("DateTimeOriginal")
            val capturedAt = CommonsDate.parseEpochMillis(
                dateTimeOriginal = original,
                uploadTimestamp = info["timestamp"]?.asStringOrNull(),
                zone = zone
            )
            CommonsPhotoFile(
                pageId = pageId,
                thumbnailUrl = thumbUrl,
                capturedAtEpochMillis = capturedAt,
                credit = CommonsPhotoCredit(
                    author = CommonsText.author(ext.metadataValue("Artist")),
                    license = CommonsPhotoLicense(
                        name = licenseName,
                        url = CommonsText.link(ext.metadataValue("LicenseUrl")),
                        sourceUrl = sourceUrl,
                        fileSha1 = info["sha1"]?.asStringOrNull()
                    )
                ),
                writtenCaptureTime = CommonsDate.parseWithoutZone(original)
            )
        } else {
            null
        }
    }

    private const val JPEG_MIN_BYTES = 3
    private const val JPEG_MAGIC_0 = 0xFF.toByte()
    private const val JPEG_MAGIC_1 = 0xD8.toByte()
    private const val JPEG_MAGIC_2 = 0xFF.toByte()
    private const val PNG_MIN_BYTES = 8
    private const val PNG_MAGIC_0 = 0x89.toByte()
    private const val PNG_MAGIC_1 = 0x50.toByte()
    private const val PNG_MAGIC_2 = 0x4E.toByte()
    private const val PNG_MAGIC_3 = 0x47.toByte()
}

private fun JsonObject.isFlagged(key: String): Boolean = (this[key] as? JsonPrimitive)?.contentOrNull == "true"

private fun JsonObject?.metadataValue(key: String): String? =
    (this?.get(key) as? JsonObject)?.get("value")?.asStringOrNull()

private fun isHttpsUrl(raw: String): Boolean {
    val uri = runCatching { URI(raw) }.getOrNull() ?: return false
    return uri.scheme?.lowercase(Locale.ROOT) == "https" && !uri.host.isNullOrEmpty()
}

private fun JsonElement.asStringOrNull(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

private fun JsonElement.asIntOrNull(): Int? = (this as? JsonPrimitive)?.intOrNull

private fun JsonElement.asDoubleOrNull(): Double? = (this as? JsonPrimitive)?.doubleOrNull
