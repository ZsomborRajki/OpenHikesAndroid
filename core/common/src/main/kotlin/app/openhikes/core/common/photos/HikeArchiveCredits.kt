package app.openhikes.core.common.photos

import app.openhikes.core.common.BoundedText
import app.openhikes.core.common.TextBound
import app.openhikes.core.common.places.CommonsLicense
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.HikePhotoLicense
import java.net.URI
import java.util.Locale
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** What a hike archive says about who owns one of its photo files. */
sealed interface ArchivedPhotoCredit {
    /** A Wikimedia Commons copy, with the credit its license asks to travel with it. */
    data class Credited(val author: String?, val license: HikePhotoLicense) : ArchivedPhotoCredit

    /**
     * The archive says the file is somebody else's, but its credit is missing a part, names a license
     * this app does not keep, or links somewhere it should not. Such a file is never restored as the
     * hiker's own picture.
     */
    data object Unusable : ArchivedPhotoCredit
}

/**
 * The credits a hike archive carries for its Wikimedia Commons copies, beside its `.gpx`:
 *
 * - `Credits.json`, written by Android only, is what a restore reads: each credited file's relative
 *   path with its author, license name and link, Commons file page, and file SHA-1, as data.
 * - `Credits.txt` is for people who open the folder. A restore reads it only when `Credits.json` is
 *   absent or unreadable, which is every archive iOS writes and every Android archive from before
 *   `Credits.json`. It comes in two layouts: Android's one line per photo
 *   (`Photos/photo-1.jpeg — Photo by <author> · <license> (<link>) · <page>`), and iOS's block per
 *   photo (the path, the credit line in the device's language, the page, then the license link if any).
 *
 * Whatever the source, a credit restores only with a license name [CommonsLicense] accepts and an
 * `https://commons.wikimedia.org/wiki/File:` page; a license link is kept only on `creativecommons.org`.
 * A credit is matched to a file by its exact relative path, never by order, and two credits for one
 * file make it [ArchivedPhotoCredit.Unusable] rather than picking one.
 */
object HikeArchiveCredits {
    const val TEXT_FILE_NAME = "Credits.txt"
    const val DATA_FILE_NAME = "Credits.json"

    /** The most either credits file may hold, on export and on restore. */
    const val MAX_FILE_BYTES: Int = 8 * 1024 * 1024

    private const val FORMAT_VERSION = 1
    private val SHA1 = Regex("^[0-9a-fA-F]{40}$")
    private const val SEPARATOR = " · "
    private const val TEXT_PATH_SEPARATOR = " — "
    private const val ANDROID_AUTHOR_PREFIX = "Photo by "

    /** What Android's `Credits.txt` writes when Commons names no author. */
    const val UNKNOWN_AUTHOR = "Unknown author"

    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
    }

    /** `Credits.json` for [photos] (each with its relative path in the archive), or empty for none. */
    fun encodeData(photos: List<Pair<HikePhoto, String>>): ByteArray {
        val entries = photos.mapNotNull { (photo, path) ->
            photo.license?.let { license ->
                CreditEntry(
                    file = path,
                    author = photo.importedAuthorName?.takeIf { it.isNotBlank() },
                    license = LicenseEntry(
                        name = license.name,
                        url = license.url,
                        source = license.sourceUrl,
                        sha1 = license.fileSha1
                    )
                )
            }
        }
        return if (entries.isEmpty()) {
            ByteArray(0)
        } else {
            json.encodeToString(CreditsDocument.serializer(), CreditsDocument(FORMAT_VERSION, entries))
                .toByteArray(Charsets.UTF_8)
        }
    }

    /** `Credits.txt`'s line for one credited photo at [path]. */
    fun textLine(path: String, photo: HikePhoto): String? = photo.license?.let { license ->
        val author = photo.importedAuthorName?.takeIf { it.isNotBlank() } ?: UNKNOWN_AUTHOR
        val licenseDetail = license.url?.let { "${license.name} ($it)" } ?: license.name
        "$path$TEXT_PATH_SEPARATOR$ANDROID_AUTHOR_PREFIX$author$SEPARATOR$licenseDetail$SEPARATOR${license.sourceUrl}"
    }

    /**
     * The credit for each credited photo, keyed by its clean relative path (`Photos/photo-1.jpeg`).
     * [data] wins over [text]; a path missing from the result is a photo the archive does not credit.
     * Beyond [maxEntries] credits the archive cannot be one this app wrote, and nothing is trusted.
     */
    fun read(data: ByteArray?, text: ByteArray?, maxEntries: Int): Map<String, ArchivedPhotoCredit> {
        val fromData = data?.takeIf { it.size <= MAX_FILE_BYTES }?.let { decodeData(it, maxEntries) }
        val fromText = { text?.takeIf { it.size <= MAX_FILE_BYTES }?.let { decodeText(it, maxEntries) } }
        return (fromData ?: fromText()).orEmpty()
    }

    /**
     * A credit from its parts as an archive stated them: [ArchivedPhotoCredit.Unusable] unless
     * [licenseName] and [sourceUrl] are ones this app keeps. A license link elsewhere is dropped.
     */
    fun credit(
        author: String?,
        licenseName: String?,
        licenseUrl: String?,
        sourceUrl: String?,
        fileSha1: String? = null
    ): ArchivedPhotoCredit {
        val name = displayable(licenseName)?.let(CommonsLicense::accepted)
        val source = sourceUrl?.trim()?.takeIf(::isCommonsFilePage)
        return if (name != null && source != null) {
            ArchivedPhotoCredit.Credited(
                author = displayable(author),
                license = HikePhotoLicense(
                    name = name,
                    url = licenseUrl?.trim()?.takeIf(::isLicenseLink),
                    sourceUrl = source,
                    fileSha1 = fileSha1?.trim()?.takeIf(SHA1::matches)?.lowercase(Locale.ROOT)
                )
            )
        } else {
            ArchivedPhotoCredit.Unusable
        }
    }

    private fun decodeData(bytes: ByteArray, maxEntries: Int): Map<String, ArchivedPhotoCredit>? =
        parseDocument(bytes)?.takeIf { it.version == FORMAT_VERSION && it.photos.size <= maxEntries }?.let { valid ->
            val credits = CreditCollector()
            for (entry in valid.photos) {
                val license = entry.license
                credits.add(entry.file, credit(entry.author, license.name, license.url, license.source, license.sha1))
            }
            credits.result
        }

    /** The `Credits.json` document in [bytes], or `null` when it is not one. */
    private fun parseDocument(bytes: ByteArray): CreditsDocument? =
        runCatching { json.decodeFromString(CreditsDocument.serializer(), bytes.toString(Charsets.UTF_8)) }
            .getOrNull()

    private fun decodeText(bytes: ByteArray, maxEntries: Int): Map<String, ArchivedPhotoCredit> {
        val lines = bytes.toString(Charsets.UTF_8).split('\n').map { it.removeSuffix("\r") }
        val credits = CreditCollector()
        var index = 0
        while (index < lines.size && credits.count <= maxEntries) {
            val line = lines[index]
            index += 1
            if (line.isBlank()) continue
            if (line.contains(TEXT_PATH_SEPARATOR)) {
                val credit = androidLine(line.substringAfter(TEXT_PATH_SEPARATOR))
                credits.add(line.substringBefore(TEXT_PATH_SEPARATOR), credit)
            } else {
                val block = ArrayList<String>()
                while (index < lines.size && lines[index].isNotBlank()) {
                    block.add(lines[index].trim())
                    index += 1
                }
                credits.add(line, iosBlock(block))
            }
        }
        return if (credits.count > maxEntries) emptyMap() else credits.result
    }

    /** `Photo by <author> · <license>[ (<link>)] · <page>`, the line Android has always written. */
    private fun androidLine(credit: String): ArchivedPhotoCredit {
        val body = credit.trim().takeIf { it.startsWith(ANDROID_AUTHOR_PREFIX) }?.removePrefix(ANDROID_AUTHOR_PREFIX)
        val head = body?.substringBeforeLast(SEPARATOR, missingDelimiterValue = "")?.takeIf { it.contains(SEPARATOR) }
        return if (body != null && head != null) {
            val detail = head.substringAfterLast(SEPARATOR)
            val link = detail.takeIf { it.endsWith(")") }
                ?.substringAfterLast(" (", missingDelimiterValue = "")
                ?.removeSuffix(")")
                ?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
            credit(
                author = head.substringBeforeLast(SEPARATOR).takeUnless { it == UNKNOWN_AUTHOR },
                licenseName = if (link != null) detail.substringBeforeLast(" (") else detail,
                licenseUrl = link,
                sourceUrl = body.substringAfterLast(SEPARATOR)
            )
        } else {
            ArchivedPhotoCredit.Unusable
        }
    }

    /** iOS's block after the path: the credit line, the Commons page, then the license link if any. */
    private fun iosBlock(block: List<String>): ArchivedPhotoCredit {
        val line = block.firstOrNull()?.takeIf { block.size in 2..3 && it.contains(SEPARATOR) }
        return if (line != null) {
            credit(
                author = iosAuthor(line.substringBeforeLast(SEPARATOR)),
                licenseName = line.substringAfterLast(SEPARATOR),
                licenseUrl = block.getOrNull(2),
                sourceUrl = block[1]
            )
        } else {
            ArchivedPhotoCredit.Unusable
        }
    }

    /** Credits keyed by clean relative path, where a second credit for one path spoils both. */
    private class CreditCollector {
        private val credits = LinkedHashMap<String, ArchivedPhotoCredit>()
        var count = 0
            private set

        val result: Map<String, ArchivedPhotoCredit>
            get() = credits

        fun add(path: String, credit: ArchivedPhotoCredit) {
            count += 1
            val key = HikeArchiveReader.relativePath(path) ?: return
            credits[key] = if (key in credits) ArchivedPhotoCredit.Unusable else credit
        }
    }

    @Serializable
    private data class CreditsDocument(val version: Int, val photos: List<CreditEntry>)

    @Serializable
    private data class CreditEntry(val file: String, val author: String? = null, val license: LicenseEntry)

    @Serializable
    private data class LicenseEntry(
        val name: String,
        val url: String? = null,
        val source: String,
        val sha1: String? = null
    )
}

/**
 * [raw] as one bounded line the viewer can show: a control character (a line break that would
 * split a `Credits.txt` line on the next share, say) becomes a space, and a bidirectional
 * embedding, override or isolate is dropped, so an author cannot reorder the license shown after it.
 */
private fun displayable(raw: String?): String? = raw?.let { text ->
    buildString(text.length) {
        text.codePoints().forEach { codePoint ->
            when {
                Character.isISOControl(codePoint) -> append(' ')
                codePoint in BIDI_EMBEDDINGS || codePoint in BIDI_ISOLATES -> Unit
                else -> appendCodePoint(codePoint)
            }
        }
    }
}?.let { BoundedText.bounded(it, TextBound.CREDIT) }

private val BIDI_EMBEDDINGS = 0x202A..0x202E
private val BIDI_ISOLATES = 0x2066..0x2069

/** The author an iOS credit line names; `null` when it names none or is in wording iOS never wrote. */
private fun iosAuthor(head: String): String? = if (head in IOS_NO_AUTHOR_WORDS) {
    null
} else {
    IOS_AUTHOR_PREFIXES.firstOrNull(head::startsWith)?.let(head::removePrefix)
}

private fun isCommonsFilePage(raw: String): Boolean {
    val uri = parseUrl(raw)
    val path = uri?.rawPath.orEmpty()
    return uri != null &&
        uri.scheme.equals("https", ignoreCase = true) &&
        uri.host.equals(COMMONS_HOST, ignoreCase = true) &&
        path.startsWith(COMMONS_FILE_PAGE_PREFIX) &&
        path.length > COMMONS_FILE_PAGE_PREFIX.length
}

private fun isLicenseLink(raw: String): Boolean {
    val uri = parseUrl(raw)
    val scheme = uri?.scheme?.lowercase(Locale.ROOT)
    return uri != null &&
        (scheme == "https" || scheme == "http") &&
        uri.host?.lowercase(Locale.ROOT) in LICENSE_HOSTS
}

/** [raw] as an absolute URL with no user info or port, or `null`. */
private fun parseUrl(raw: String): URI? = raw.takeIf { it.length <= MAX_URL_CHARACTERS }
    ?.let { runCatching { URI(it) }.getOrNull() }
    ?.takeIf { it.isAbsolute && it.rawUserInfo == null && it.port == -1 }

private const val MAX_URL_CHARACTERS = 2_048
private const val COMMONS_HOST = "commons.wikimedia.org"
private const val COMMONS_FILE_PAGE_PREFIX = "/wiki/File:"
private val LICENSE_HOSTS = setOf("creativecommons.org", "www.creativecommons.org")

/**
 * How iOS words a credit line that names an author, in each language it ships (the
 * `Photo by %1$@ · %2$@` entry of its string catalog), up to the author.
 */
private val IOS_AUTHOR_PREFIXES = listOf(
    "Photo by ", "Autor fotky: ", "Foto von ", "Φωτογραφία: ", "Foto: ", "Photo par ", "Fotó: ",
    "Foto van ", "Autor zdjęcia: ", "Fotografia: ", "Poză de ", "Автор фото: ", "Bild av ", "Fotoğraf: "
)

/** How iOS words a credit line that names no author (`Photo · %@`), before the separator. */
private val IOS_NO_AUTHOR_WORDS = setOf(
    "Photo", "Fotka", "Foto", "Φωτογραφία", "Fotografija", "Fotó", "Zdjęcie", "Fotografia", "Poză", "Фото",
    "Bild", "Fotoğraf"
)
