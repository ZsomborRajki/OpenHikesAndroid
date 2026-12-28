package app.openhikes.core.common.gpx

import app.openhikes.core.common.photos.isCommonsFilePage
import app.openhikes.core.model.HikePhoto

/** The human-readable description of a photo waypoint, also read when an archive lacks credits. */
internal object GpxPhotoCredit {
    private const val AUTHOR = "Photo by "
    private const val AUTHOR_ONLY = "Photographer: "
    private const val LICENSE_ONLY = "Photo · "
    private const val SEPARATOR = " · "
    private const val LABEL = "License:"
    private const val LICENSE_MARKER = "$SEPARATOR$LABEL "
    private const val JURISDICTION =
        "International|Unported|Generic|IGO|Scotland|(?:UK: )?England (?:&|and) Wales|[A-Z]{2}"

    // This recognizes labels, including ones restore must reject. It grants no permissions.
    private val legacyLicense = Regex(
        """CC BY(?:-NC)?(?:-SA|-ND)?(?: (?:[1-4]\.0|2\.[15])(?: (?:$JURISDICTION))?)?""" +
            """|GFDL(?:[ -]v?1\.[0-3](?:\+| only| or (?:any )?later(?: version)?|-only|-or-later)?)?""" +
            """|CC0(?: 1\.0(?: Universal)?)?|Public domain|All rights reserved""",
        RegexOption.IGNORE_CASE
    )

    fun write(photo: HikePhoto): String? {
        val author = photo.importedAuthorName?.trim()?.takeIf { it.isNotEmpty() }
        val license = photo.license?.name?.trim()?.takeIf { it.isNotEmpty() }
        return when {
            author != null && license != null -> licensedByline(author, license)
            author != null -> {
                // A byline ending in a literal license label would otherwise read as a licensed photo.
                val ambiguous = LICENSE_MARKER in author || hasLicense(author, photo.license?.sourceUrl)
                if (ambiguous) "$AUTHOR_ONLY$author" else "$AUTHOR$author"
            }
            license != null -> "$LICENSE_ONLY$license"
            else -> null
        }
    }

    // A library backup can retain any license name even after losing its source URL.
    // Label it explicitly if the old wording would make it part of the author's name.
    private fun licensedByline(author: String, license: String): String =
        if (legacyLicense.matches(license) && LICENSE_MARKER !in author) {
            "$AUTHOR$author$SEPARATOR$license"
        } else {
            // Double the colon in a literal label so the final marker always belongs to us.
            val escaped = license.replace(LABEL, "$LABEL:")
            "$AUTHOR$author$LICENSE_MARKER$escaped"
        }

    fun read(raw: RawGpxPoint): Pair<String?, String?> {
        val note = raw.note.orEmpty().trim()
        return when {
            note.startsWith(AUTHOR_ONLY) -> note.removePrefix(AUTHOR_ONLY) to null
            note.startsWith(LICENSE_ONLY) -> null to note.removePrefix(LICENSE_ONLY)
            note.startsWith(AUTHOR) -> {
                val byline = note.removePrefix(AUTHOR)
                when {
                    LICENSE_MARKER in byline -> {
                        val license = byline.substringAfterLast(LICENSE_MARKER).replace("$LABEL:", LABEL)
                        byline.substringBeforeLast(LICENSE_MARKER) to license
                    }
                    hasLicense(byline, raw.firstHttpsLinkHref) ->
                        byline.substringBeforeLast(SEPARATOR) to byline.substringAfterLast(SEPARATOR)
                    else -> byline to null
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
