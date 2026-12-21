package app.openhikes.core.network

import app.openhikes.core.common.places.CommonsNamedFileAnswer
import app.openhikes.core.common.places.CommonsPhotoQuery
import app.openhikes.core.common.places.CommonsRevisionAnswer
import app.openhikes.core.model.CommonsCopy
import app.openhikes.core.model.CommonsPhotoRefetchSource
import app.openhikes.core.model.CommonsPictureAnswer
import app.openhikes.core.model.CommonsRefetchHold
import app.openhikes.core.model.TileNetworkDecision
import app.openhikes.core.model.TileNetworkDenialReason
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import okhttp3.HttpUrl
import okhttp3.Response
import okhttp3.ResponseBody

/**
 * Asks Wikimedia Commons again for one saved copy's picture, for an explicit Try Again in the
 * photo viewer. Ported from iOS `CommonsPhotoRefetch`, without its per-launch memory of refusals:
 * here every call is a hiker's tap, and a tap is a fresh question.
 *
 * The file is asked for by the name its saved page gives ([CommonsCopy.fileTitle]), through the
 * shared [CommonsRequestGate], and only while [TileNetworkPolicy] allows interactive requests:
 * offline and under Data Saver nothing is sent, and the answer says which held it back. The
 * thumbnail comes from Wikimedia's image servers and is returned as bytes, never written to disk
 * here, so a download cut short leaves nothing behind.
 */
@Singleton
class HttpCommonsPhotoRefetch @Inject constructor(private val wikimedia: WikimediaRequests) :
    CommonsPhotoRefetchSource {
    override suspend fun picture(copy: CommonsCopy): CommonsPictureAnswer {
        heldBack()?.let { return CommonsPictureAnswer.Unanswered(it) }
        val named = commonsAnswer(CommonsPhotoQuery.imageInfoUrl(copy.fileTitle), CommonsPhotoQuery::decodeNamedFile)
        return when (named) {
            null -> unanswered()
            CommonsNamedFileAnswer.Refused -> CommonsPictureAnswer.Refused
            is CommonsNamedFileAnswer.File -> when (val revision = copy.revisionOf(named.file.credit)) {
                CommonsCopy.Revision.Current -> download(named.file.thumbnailUrl)
                CommonsCopy.Revision.Unlike -> CommonsPictureAnswer.Refused
                is CommonsCopy.Revision.Earlier -> earlierRevision(copy.fileTitle, revision.sha1)
            }
        }
    }

    private suspend fun earlierRevision(fileTitle: String, sha1: String): CommonsPictureAnswer {
        val answer = commonsAnswer(CommonsPhotoQuery.revisionsUrl(fileTitle)) { bytes ->
            CommonsPhotoQuery.decodeRevisionThumbnail(sha1, bytes)
        }
        return when (answer) {
            is CommonsRevisionAnswer.Thumbnail -> download(answer.url)
            CommonsRevisionAnswer.Refused -> CommonsPictureAnswer.Refused
            CommonsRevisionAnswer.Unanswered, null -> unanswered()
        }
    }

    private suspend fun <T> commonsAnswer(url: String, decode: (ByteArray) -> T?): T? =
        wikimedia.commonsApi(url) { response ->
            response.boundedBytes(API_HOSTS, MAX_API_BYTES)?.let { bytes ->
                try {
                    decode(bytes)
                } catch (_: IllegalArgumentException) {
                    null
                }
            }
        }

    private suspend fun download(url: String): CommonsPictureAnswer {
        if (!HttpCommonsPhotoSource.isAllowedImageUrl(url)) return CommonsPictureAnswer.Refused
        val bytes = wikimedia.commonsImage(url) { response ->
            response.boundedBytes(CommonsPhotoQuery.IMAGE_HOSTS, MAX_IMAGE_BYTES)
        }
        return if (bytes != null && CommonsPhotoQuery.isValidImageBytes(bytes)) {
            CommonsPictureAnswer.Picture(bytes)
        } else {
            unanswered()
        }
    }

    /** Read a limited reply, keeping the final destination on Wikimedia after any redirect. */
    private fun Response.boundedBytes(allowedHosts: Set<String>, maxBytes: Long): ByteArray? =
        if (code == HTTP_OK && (priorResponse == null || request.url.isAllowed(allowedHosts))) {
            body.boundedBytes(maxBytes)
        } else {
            null
        }

    /** What holds a request back now, if anything: offline, Data Saver, or Wikimedia's cooldown. */
    private fun heldBack(): CommonsRefetchHold? = when (val decision = wikimedia.networkDecision()) {
        TileNetworkDecision.Allowed -> if (wikimedia.isCommonsCoolingDown()) CommonsRefetchHold.UNANSWERED else null
        is TileNetworkDecision.Denied -> when (decision.reason) {
            TileNetworkDenialReason.OFFLINE -> CommonsRefetchHold.OFFLINE
            TileNetworkDenialReason.LOW_DATA_MODE -> CommonsRefetchHold.DATA_SAVER
            else -> CommonsRefetchHold.UNANSWERED
        }
    }

    /** Nothing to go on: held back by the network policy when that is why, otherwise a failure. */
    private fun unanswered(): CommonsPictureAnswer.Unanswered =
        CommonsPictureAnswer.Unanswered(heldBack() ?: CommonsRefetchHold.UNANSWERED)

    private companion object {
        const val HTTP_OK = 200

        /** Where an Action API answer may come from, after any redirect. */
        val API_HOSTS: Set<String> = setOf("commons.wikimedia.org")

        /** Far above any Action API answer about one file and its revisions. */
        const val MAX_API_BYTES = 2L * 1024 * 1024

        /** Far above any 960 px thumbnail; a larger body is no thumbnail and is never kept. */
        const val MAX_IMAGE_BYTES = 16L * 1024 * 1024
    }
}

private fun HttpUrl.isAllowed(hosts: Set<String>): Boolean = isHttps && host.lowercase(Locale.ROOT) in hosts

/** The whole body, or `null` when it is longer than [maxBytes]; at most `maxBytes + 1` are read. */
private fun ResponseBody.boundedBytes(maxBytes: Long): ByteArray? {
    if (contentLength() > maxBytes) return null
    val source = source()
    return if (source.request(maxBytes + 1)) null else source.buffer.readByteArray()
}
