package app.openhikes.core.ui.photo

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.HikePhotoLicense
import app.openhikes.core.model.OsmContactLinks
import app.openhikes.core.ui.R

/** Words of a [PhotoCaption] that open [url]. */
@Immutable
data class PhotoCaptionLink(val words: String, val url: String)

/**
 * What the foot of a full-screen photo says: where it comes from, and under that whose it is or
 * which hike it belongs to.
 *
 * For a photo from Wikimedia Commons both are owed: its license asks for the author, the license
 * with a link to it, and a link to where the photo came from, wherever it is shown. So the
 * headline names Wikimedia Commons with [sourceLink], and the license is a link of its own
 * ([licenseLink]), never behind a menu. A license with no page, the public domain, is named in
 * [detail] instead.
 */
@Immutable
data class PhotoCaption(
    val headline: String,
    val sourceLink: PhotoCaptionLink? = null,
    val detail: String? = null,
    val licenseLink: PhotoCaptionLink? = null
) {
    /**
     * The line that says whose the photo is or when it was taken, which a screen reader says along
     * with its place in the gallery: a Commons photo's author and license rather than where it
     * comes from, which every one of them shares.
     */
    val spokenCredit: String
        get() = if (sourceLink != null) detail ?: headline else headline

    companion object {
        /** A photo from Wikimedia Commons, whichever gallery it is in. */
        fun commons(author: String?, license: HikePhotoLicense, words: PhotoCaptionWords): PhotoCaption {
            val named = author?.trim()?.takeIf(String::isNotEmpty)
            val headline = words.fromCommons()
            // A backup restored by an earlier release may have supplied either link.
            val sourceUrl = OsmContactLinks.webPage(license.sourceUrl)
            val licenseUrl = license.url?.let(OsmContactLinks::webPage)
            val credit = when {
                licenseUrl != null -> named?.let(words::photoBy)
                named != null -> words.photoByWithLicense(named, license.name)
                else -> words.photoWithLicense(license.name)
            }
            return PhotoCaption(
                headline = if (sourceUrl == null) credit ?: headline else headline,
                sourceLink = sourceUrl?.let { url ->
                    PhotoCaptionLink(words = word(words.commonsName(), headline), url = url)
                },
                detail = credit?.takeIf { sourceUrl != null },
                licenseLink = licenseUrl?.let { url -> PhotoCaptionLink(words = license.name, url = url) }
            )
        }

        /**
         * One of the photos of the hike titled [hikeTitle]. Somebody else's is named, since saving
         * a shared trail is where its photos stop sitting under the name of whoever took them; the
         * hiker's own goes by when it was taken.
         */
        fun hikePhoto(
            photo: HikePhoto,
            hikeTitle: String,
            words: PhotoCaptionWords,
            capturedAt: (Long) -> String
        ): PhotoCaption {
            photo.license?.let { license -> return commons(photo.importedAuthorName, license, words) }
            val title = hikeTitle.takeIf(String::isNotBlank)
            val author = photo.importedAuthorName?.trim()?.takeIf(String::isNotEmpty)
            return if (author != null) {
                PhotoCaption(headline = words.photoBy(author), detail = title)
            } else {
                PhotoCaption(headline = capturedAt(photo.capturedAtEpochMillis), detail = title)
            }
        }

        /**
         * [name] as [line] spells it, to the end of the word it finishes in: some languages put an
         * ending on it, and Croatian's *Wikimedia Commonsa* is one link rather than a link and a
         * letter. A line that leaves [name] out is a link as a whole.
         */
        fun word(name: String, line: String): String {
            val start = line.indexOf(name)
            if (start < 0) return line
            val afterName = start + name.length
            val end = (afterName until line.length).firstOrNull { line[it].isWhitespace() } ?: line.length
            return line.substring(start, end)
        }
    }
}

/**
 * The words a [PhotoCaption] is made of, from string resources, through this seam so captions are
 * testable without Android.
 */
interface PhotoCaptionWords {
    /** “From Wikimedia Commons”. */
    fun fromCommons(): String

    /** “Wikimedia Commons”, as [fromCommons] names it. */
    fun commonsName(): String

    /** “Photo by {author}”. */
    fun photoBy(author: String): String

    /** “Photo by {author} · {license}”. */
    fun photoByWithLicense(author: String, license: String): String

    /** “Photo · {license}”. */
    fun photoWithLicense(license: String): String
}

/** [PhotoCaptionWords] read from this module's string resources. */
class ResourcePhotoCaptionWords(private val context: Context) : PhotoCaptionWords {
    override fun fromCommons(): String = context.getString(R.string.photo_caption_from_commons)

    override fun commonsName(): String = context.getString(R.string.photo_caption_commons_name)

    override fun photoBy(author: String): String = context.getString(R.string.photo_caption_by, author)

    override fun photoByWithLicense(author: String, license: String): String =
        context.getString(R.string.photo_caption_by_license, author, license)

    override fun photoWithLicense(license: String): String =
        context.getString(R.string.photo_caption_license_only, license)
}

/** Caption words in the current configuration's language. */
@Composable
fun rememberPhotoCaptionWords(): PhotoCaptionWords {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    return remember(context, configuration) { ResourcePhotoCaptionWords(context) }
}
