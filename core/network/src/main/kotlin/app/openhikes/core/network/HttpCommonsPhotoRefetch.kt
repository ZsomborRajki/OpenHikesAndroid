package app.openhikes.core.network

import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.places.CommonsApiException
import app.openhikes.core.common.places.CommonsNamedFileAnswer
import app.openhikes.core.common.places.CommonsPhotoQuery
import app.openhikes.core.common.places.CommonsRevisionAnswer
import app.openhikes.core.model.CommonsCopy
import app.openhikes.core.model.CommonsPhotoRefetchSource
import app.openhikes.core.model.CommonsPictureAnswer
import app.openhikes.core.model.CommonsRefetchHold
import app.openhikes.core.model.RetryAfterParser
import app.openhikes.core.model.TileNetworkDecision
import app.openhikes.core.model.TileNetworkDenialReason
import app.openhikes.core.model.TileNetworkPurpose
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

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
class HttpCommonsPhotoRefetch @Inject constructor(
    @TileOkHttpClient private val httpClient: OkHttpClient,
    private val tileNetworkPolicy: TileNetworkPolicy,
    private val gate: CommonsRequestGate,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) : CommonsPhotoRefetchSource {
    override suspend fun picture(copy: CommonsCopy): CommonsPictureAnswer {
        heldBack()?.let { return CommonsPictureAnswer.Unanswered(it) }
        val named = apiBytes(CommonsPhotoQuery.imageInfoUrl(copy.fileTitle))?.let(::decodeNamed)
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
        val bytes = apiBytes(CommonsPhotoQuery.revisionsUrl(fileTitle)) ?: return unanswered()
        val answer = try {
            CommonsPhotoQuery.decodeRevisionThumbnail(sha1, bytes)
        } catch (apiError: CommonsApiException) {
            if (apiError.isBusy) gate.recordRateLimit()
            CommonsRevisionAnswer.Unanswered
        } catch (_: IllegalArgumentException) {
            CommonsRevisionAnswer.Unanswered
        }
        return when (answer) {
            is CommonsRevisionAnswer.Thumbnail -> download(answer.url)
            CommonsRevisionAnswer.Refused -> CommonsPictureAnswer.Refused
            CommonsRevisionAnswer.Unanswered -> unanswered()
        }
    }

    /** What the answer says about the file, or `null` when it says nothing usable this time. */
    private fun decodeNamed(bytes: ByteArray): CommonsNamedFileAnswer? = try {
        CommonsPhotoQuery.decodeNamedFile(bytes)
    } catch (apiError: CommonsApiException) {
        if (apiError.isBusy) gate.recordRateLimit()
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    /** One Action API answer's body, in its turn at the gate, or `null` when none came back. */
    private suspend fun apiBytes(url: String): ByteArray? = gate.withApiPermit {
        withContext(ioDispatcher) {
            if (heldBack() != null) null else fetch(url, acceptJson = true)
        }
    }

    private suspend fun download(url: String): CommonsPictureAnswer {
        if (!HttpCommonsPhotoSource.isAllowedImageUrl(url)) return CommonsPictureAnswer.Refused
        val bytes = withContext(ioDispatcher) {
            if (heldBack() != null) null else fetch(url, acceptJson = false)
        }
        return if (bytes != null && CommonsPhotoQuery.isValidImageBytes(bytes)) {
            CommonsPictureAnswer.Picture(bytes)
        } else {
            unanswered()
        }
    }

    private fun fetch(url: String, acceptJson: Boolean): ByteArray? = try {
        val builder = Request.Builder().url(url).get()
        if (acceptJson) builder.header("Accept", "application/json")
        httpClient.newCall(builder.build()).execute().use { response ->
            when (response.code) {
                HTTP_OK -> response.body.bytes()
                RetryAfterParser.HTTP_TOO_MANY_REQUESTS -> {
                    gate.recordRateLimit(response.header(RETRY_AFTER_HEADER))
                    null
                }
                else -> null
            }
        }
    } catch (_: IOException) {
        null
    }

    /** What holds a request back now, if anything: offline, Data Saver, or Wikimedia's cooldown. */
    private fun heldBack(): CommonsRefetchHold? =
        when (val decision = tileNetworkPolicy.decide(TileNetworkPurpose.INTERACTIVE)) {
            TileNetworkDecision.Allowed -> if (gate.isCoolingDown()) CommonsRefetchHold.UNANSWERED else null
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
        const val RETRY_AFTER_HEADER = "Retry-After"
    }
}
