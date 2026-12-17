package app.openhikes.core.common.photos

import app.openhikes.core.common.BoundedText
import app.openhikes.core.common.TextBound
import app.openhikes.core.common.places.CommonsText
import app.openhikes.core.model.CommonsPhotoCredit
import app.openhikes.core.model.HikePhoto
import java.net.URI

/**
 * The words around a credit's parts, in the language the share goes out in. The author, the
 * license name and the links are never translated: they go in as they are.
 */
interface PhotoCreditWording {
    /** `Photo by <author> · <license>`. */
    fun byAuthorUnderLicense(author: String, license: String): String

    /** `Photo by <author>`, for a credit that names no license. */
    fun byAuthor(author: String): String

    /** `Photo · <license>`, for a credit that names no author. */
    fun underLicense(license: String): String
}

/**
 * The credit a Wikimedia Commons copy goes out with when the hiker shares it, built in this one
 * place for every way a picture leaves the app: the message beside the picture in both share
 * actions (a saved hike's gallery and Community), the message sent alone when only the link can
 * go, and the copyright the shared copy carries in its own metadata.
 *
 * Every license Commons accepts asks for the same three things wherever the picture is passed on:
 * who took it, the license (with its link when there is one), and where it came from. So the
 * notice is the credit in words ([line], as the viewers draw it), then the photo's Commons page,
 * then the license's link when Commons gives one, each on its own line (the order iOS uses). The
 * links go unlabeled: they are followed, not read, and need no translation.
 *
 * Its parts are cleaned the way a restored hike archive cleans them
 * ([HikeArchiveCredits.credit]), so a hike saved, exported and imported again shares the same
 * words: markup and entities a Commons author field may still hold are read as text, a line
 * break or other control character becomes a space, a bidirectional embedding, override or
 * isolate is dropped, and the author and license name are cut to [TextBound.CREDIT] on whole
 * graphemes. An author or license name written right to left is then isolated (U+2068…U+2069) so
 * it can't reorder the words or the license around it. A part that is missing is left out rather
 * than guessed: there is no "unknown author". The links are kept only where a restore keeps them:
 * the page only when it is a file page on Commons over `https`, and the license's link only when
 * it is on creativecommons.org, so a link a backup or an old copy carries from anywhere else is
 * never passed on as the photo's source or license.
 *
 * A hiker's own photo has no license and so no notice at all ([of]): it goes out without any
 * Commons text.
 */
data class PhotoCreditNotice(
    /** The credit in words, or `null` when the credit names neither an author nor a license. */
    val line: String?,
    /** The author as cleaned, without isolation, or `null`. */
    val author: String?,
    /** The license's name as cleaned, without isolation, or `null`. */
    val licenseName: String?,
    /** The photo's page on Wikimedia Commons, or `null`. */
    val sourceUrl: String?,
    /** The license's own page, or `null` when Commons links none. */
    val licenseUrl: String?
) {
    /** The whole notice: [line], [sourceUrl], then [licenseUrl], each present one on a line. */
    val text: String
        get() = listOfNotNull(line, sourceUrl, licenseUrl).joinToString(LINE_BREAK)

    /**
     * The notice for metadata fields that hold only printable ASCII on one line (EXIF's
     * copyright): [line] when it is ASCII, else the license name when that is, then the two links
     * in their ASCII form, apart by spaces. Never a text with its other letters, or its line
     * breaks, turned into question marks.
     */
    val asciiText: String
        get() = listOfNotNull(
            line?.takeIf(::isPrintableAscii) ?: licenseName?.takeIf(::isPrintableAscii),
            sourceUrl?.let(::asciiUrl),
            licenseUrl?.let(::asciiUrl)
        ).joinToString(" ")

    /** [author] when it is ASCII, for EXIF's artist field, or `null`. */
    val asciiAuthor: String?
        get() = author?.takeIf(::isPrintableAscii)

    companion object {
        /** The notice for a saved photo, or `null` for one with no license, such as the hiker's own. */
        fun of(photo: HikePhoto, wording: PhotoCreditWording): PhotoCreditNotice? = photo.license?.let { license ->
            of(
                author = photo.importedAuthorName,
                licenseName = license.name,
                licenseUrl = license.url,
                sourceUrl = license.sourceUrl,
                wording = wording
            )
        }

        /** The notice for a Community photo's Commons credit, or `null` when it holds nothing. */
        fun of(credit: CommonsPhotoCredit, wording: PhotoCreditWording): PhotoCreditNotice? = of(
            author = credit.author,
            licenseName = credit.license.name,
            licenseUrl = credit.license.url,
            sourceUrl = credit.license.sourceUrl,
            wording = wording
        )

        /** The notice from its parts as saved, or `null` when none of them is usable. */
        fun of(
            author: String?,
            licenseName: String?,
            licenseUrl: String?,
            sourceUrl: String?,
            wording: PhotoCreditWording
        ): PhotoCreditNotice? {
            val cleanAuthor = cleanPart(author)
            val cleanLicense = cleanPart(licenseName)
            val source = cleanLink(sourceUrl)?.takeIf(::isCommonsFilePage)
            val licenseLink = cleanLink(licenseUrl)?.takeIf(::isLicenseLink)
            val line = when {
                cleanAuthor != null && cleanLicense != null ->
                    wording.byAuthorUnderLicense(isolated(cleanAuthor), isolated(cleanLicense))
                cleanAuthor != null -> wording.byAuthor(isolated(cleanAuthor))
                cleanLicense != null -> wording.underLicense(isolated(cleanLicense))
                else -> null
            }
            return if (line == null && source == null && licenseLink == null) {
                null
            } else {
                PhotoCreditNotice(
                    line = line,
                    author = cleanAuthor,
                    licenseName = cleanLicense,
                    sourceUrl = source,
                    licenseUrl = licenseLink
                )
            }
        }

        private fun cleanPart(raw: String?): String? = raw
            ?.let(CommonsText::plain)
            ?.let(::displayableCredit)

        private fun cleanLink(raw: String?): String? = raw
            ?.takeIf { it.length <= MAX_URL_CHARACTERS }
            ?.let(CommonsText::link)
            ?.takeIf { link -> link.none(Char::isWhitespace) && runCatching { URI(link) }.isSuccess }

        /** [part] wrapped in a first-strong isolate when it holds right-to-left letters. */
        private fun isolated(part: String): String = if (part.any(::isRightToLeft)) {
            "$FIRST_STRONG_ISOLATE$part$POP_DIRECTIONAL_ISOLATE"
        } else {
            part
        }

        private fun isRightToLeft(char: Char): Boolean = when (Character.getDirectionality(char)) {
            Character.DIRECTIONALITY_RIGHT_TO_LEFT,
            Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC -> true
            else -> false
        }

        private fun isPrintableAscii(text: String): Boolean = text.all { it in PRINTABLE_ASCII }

        private fun asciiUrl(url: String): String? =
            runCatching { URI(url).toASCIIString() }.getOrNull()?.takeIf(::isPrintableAscii)

        private const val LINE_BREAK = "\n"
        private const val MAX_URL_CHARACTERS = 2_048
        private const val FIRST_STRONG_ISOLATE = '⁨'
        private const val POP_DIRECTIONAL_ISOLATE = '⁩'
        private val PRINTABLE_ASCII = ' '..'~'
    }
}

/**
 * [raw] as one bounded line a viewer can show: a control character (a line break that would
 * split a `Credits.txt` line on the next share, say) becomes a space, and a bidirectional
 * embedding, override or isolate is dropped, so an author cannot reorder the license shown after
 * it. Shared by the share credit and the archive restore so both read a credit the same way.
 */
internal fun displayableCredit(raw: String?): String? = raw?.let { text ->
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
