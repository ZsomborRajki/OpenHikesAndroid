package app.openhikes.core.model

import java.net.URI
import java.util.Locale

/**
 * What a saved copy of a Wikimedia Commons photo says about the file it came from: the name it is
 * asked for by, and what Commons has to say back for the picture to still be this copy's.
 *
 * A copy keeps only the page it came from ([HikePhotoLicense.sourceUrl]), the SHA-1 of the
 * revision it was saved from when that was known ([HikePhotoLicense.fileSha1]), and the credit it
 * was saved under. A file on Commons can be overwritten under the same name, so a copy that kept
 * its hash is downloaded as that revision: the current one while it still is, an earlier one by its
 * hash once the file has moved on, and none when no revision by that hash is left. A copy saved
 * before the hash was kept is downloaded only while Commons credits the file exactly as the copy
 * does, because nothing else can say the credit still fits the picture. Ported from iOS
 * `CommonsCopy` (`CommonsPhotoRefetch.swift`).
 */
data class CommonsCopy(val fileTitle: String, val fileSha1: String?, val author: String?, val licenseName: String) {
    /** Which revision of a file, as Commons describes it now, is this copy's picture. */
    sealed interface Revision {
        /** The file's current revision. */
        data object Current : Revision

        /** An earlier revision, by its SHA-1. */
        data class Earlier(val sha1: String) : Revision

        /** None that can be told to be: a copy with no hash that Commons no longer credits alike. */
        data object Unlike : Revision
    }

    /** Which revision of the file Commons now describes with [credit] is this copy's picture. */
    fun revisionOf(credit: CommonsPhotoCredit): Revision {
        val sha1 = fileSha1
        return when {
            sha1 != null && credit.license.fileSha1.equals(sha1, ignoreCase = true) -> Revision.Current
            sha1 != null -> Revision.Earlier(sha1)
            credit.author == author && credit.license.name == licenseName -> Revision.Current
            else -> Revision.Unlike
        }
    }

    companion object {
        private const val COMMONS_HOST = "commons.wikimedia.org"
        private const val FILE_PAGE_PREFIX = "/wiki/File:"

        /**
         * The copy [photo] is, or `null` for a photo that is no copy of a Commons file: the hiker's
         * own, a place-only GPX marker, or a row whose page names no file. Only a copy is ever
         * asked about, so nothing of the hiker's own reaches Wikimedia.
         */
        fun of(photo: HikePhoto): CommonsCopy? {
            val license = photo.license?.takeUnless { photo.recordsPlaceOnly }
            val title = license?.let { fileTitle(it.sourceUrl) }
            return if (license != null && title != null) {
                CommonsCopy(
                    fileTitle = title,
                    fileSha1 = license.fileSha1?.takeIf { it.isNotBlank() },
                    author = photo.importedAuthorName,
                    licenseName = license.name
                )
            } else {
                null
            }
        }

        /**
         * The file name, without its `File:` namespace, on the Commons page at [sourceUrl] (the
         * `descriptionurl` Commons answered with), or `null` for an address that is no file page.
         */
        fun fileTitle(sourceUrl: String): String? {
            val uri = runCatching { URI(sourceUrl) }.getOrNull() ?: return null
            val isCommons = uri.scheme?.lowercase(Locale.ROOT) == "https" &&
                uri.host?.lowercase(Locale.ROOT) == COMMONS_HOST
            val path = uri.path
            return if (isCommons && path != null && path.startsWith(FILE_PAGE_PREFIX)) {
                path.removePrefix(FILE_PAGE_PREFIX).takeIf { it.isNotBlank() }
            } else {
                null
            }
        }
    }
}

/** Why asking Commons again for a saved copy's picture came back with nothing to go on. */
enum class CommonsRefetchHold {
    /** No connection: nothing was sent. */
    OFFLINE,

    /** Data Saver is on: nothing was sent. */
    DATA_SAVER,

    /** Commons was busy, failed, or the download was cut short: worth asking again later. */
    UNANSWERED
}

/** What asking Commons again for one saved copy's picture came to. */
sealed interface CommonsPictureAnswer {
    /** The picture's bytes, an image. */
    class Picture(val bytes: ByteArray) : CommonsPictureAnswer

    /**
     * Commons answered, and can no longer give this copy's picture: the file is gone, is no longer
     * one this app may show, or is no longer the picture the copy's credit describes.
     */
    data object Refused : CommonsPictureAnswer

    /** Nothing came back to go on. */
    data class Unanswered(val hold: CommonsRefetchHold) : CommonsPictureAnswer
}

/**
 * Wikimedia Commons, asked for one saved copy's picture. Implementations honor the interactive
 * network policy (offline, Data Saver) and Wikimedia's request gate, and keep no memory of an
 * earlier refusal: every call is an explicit, fresh question.
 */
interface CommonsPhotoRefetchSource {
    suspend fun picture(copy: CommonsCopy): CommonsPictureAnswer
}

/** What an explicit Try Again on a saved Commons copy whose file is missing came to. */
sealed interface CommonsPhotoRefetchOutcome {
    /** The picture is back on this device under the photo's own row. */
    data object Restored : CommonsPhotoRefetchOutcome

    /** Commons answered that it can no longer give this copy's picture. */
    data object GoneFromCommons : CommonsPhotoRefetchOutcome

    /** Nothing was saved this time, for [hold]; asking again later may work. */
    data class NotNow(val hold: CommonsRefetchHold) : CommonsPhotoRefetchOutcome

    /** The photo was deleted before its picture arrived; nothing was kept. */
    data object PhotoRemoved : CommonsPhotoRefetchOutcome

    /** The photo is no copy of a Commons file, so Commons was not asked. */
    data object NotACommonsCopy : CommonsPhotoRefetchOutcome
}
