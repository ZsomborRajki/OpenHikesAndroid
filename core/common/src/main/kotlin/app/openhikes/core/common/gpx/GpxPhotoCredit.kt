package app.openhikes.core.common.gpx

import app.openhikes.core.common.photos.isCommonsFilePage
import app.openhikes.core.model.HikePhoto

/** The human-readable description of a photo waypoint, also read when an archive lacks credits. */
internal object GpxPhotoCredit {
    private const val AUTHOR = "Photo by "
    private const val AUTHOR_ONLY = "Photographer: "
    private const val LICENSE_ONLY = "Photo · "
    private const val SEPARATOR = " · "

    // This recognizes labels, including ones restore must reject. It grants no permissions.
    private val legacyLicense = Regex(
        """CC BY(?:-NC)?(?:-SA|-ND)?(?: (?:[1-4]\.0|2\.5)(?: International| Unported| [A-Z]{2})?)?""" +
            """|CC0(?: 1\.0(?: Universal)?)?|Public domain|All rights reserved""",
        RegexOption.IGNORE_CASE
    )

    fun write(photo: HikePhoto): String? {
        val author = photo.importedAuthorName?.trim()?.takeIf { it.isNotEmpty() }
        val license = photo.license?.name?.trim()?.takeIf { it.isNotEmpty() }
        return when {
            author != null && license != null -> "$AUTHOR$author$SEPARATOR$license"
            author != null -> {
                // A byline ending in a literal license label would otherwise read as a licensed photo.
                if (hasLicense(author, photo.license?.sourceUrl)) "$AUTHOR_ONLY$author" else "$AUTHOR$author"
            }
            license != null -> "$LICENSE_ONLY$license"
            else -> null
        }
    }

    fun read(raw: RawGpxPoint): Pair<String?, String?> {
        val note = raw.note.orEmpty().trim()
        return when {
            note.startsWith(AUTHOR_ONLY) -> note.removePrefix(AUTHOR_ONLY) to null
            note.startsWith(LICENSE_ONLY) -> null to note.removePrefix(LICENSE_ONLY)
            note.startsWith(AUTHOR) -> {
                val byline = note.removePrefix(AUTHOR)
                if (hasLicense(byline, raw.firstHttpsLinkHref)) {
                    byline.substringBeforeLast(SEPARATOR) to byline.substringAfterLast(SEPARATOR)
                } else {
                    byline to null
                }
            }
            else -> null to null
        }
    }

    /** Older exports name a license after the last dot, sometimes without its Commons page. */
    private fun hasLicense(byline: String, source: String?): Boolean {
        val suffix = byline.substringAfterLast(SEPARATOR, "").trim()
        return suffix.isNotEmpty() && (legacyLicense.matches(suffix) || source?.let(::isCommonsFilePage) == true)
    }
}
