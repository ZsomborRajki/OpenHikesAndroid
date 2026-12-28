package app.openhikes.core.network

import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.model.HikeLinkAnswer
import app.openhikes.core.model.HikeLinkKey
import app.openhikes.core.model.HikeLinkPublisher
import app.openhikes.core.model.TileNetworkDecision
import app.openhikes.core.model.TileNetworkDenialReason
import app.openhikes.core.model.TileNetworkPurpose
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Saves and stops shared links at `openhikes.app`: `PUT` and `DELETE` of `/api/hikes/<id>`, whose
 * contract is the header of the OpenHikes Web repository's `src/lib/hikes/share-document.ts`.
 *
 * A save carries the hike's document and the link's key, and a stop the key alone; beside them
 * goes only what any request does, the app's `User-Agent` and the phone's IP address. Both go only
 * to [baseUrl]'s own scheme and host. A redirect is never followed, or the key would go with it,
 * and reads as no answer. The client keeps no cookies and no cache, and a call is given up after
 * [CALL_TIMEOUT_SECONDS], long enough for the largest document on a slow connection. Nothing goes
 * offline or under Data Saver, and the answer says which held it back.
 */
@Singleton
class HttpHikeLinkPublisher @Inject constructor(
    @TileOkHttpClient httpClient: OkHttpClient,
    private val tileNetworkPolicy: TileNetworkPolicy,
    @SharedHikeLinkBaseUrl baseUrl: String,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) : HikeLinkPublisher {
    private val site: HttpUrl = baseUrl.toHttpUrl()

    private val client: OkHttpClient = httpClient.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .callTimeout(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .build()

    override suspend fun publish(key: HikeLinkKey, document: ByteArray): HikeLinkAnswer =
        ask(key) { put(document.toRequestBody(JSON)) }

    override suspend fun stop(key: HikeLinkKey): HikeLinkAnswer = ask(key) { delete() }

    private suspend fun ask(key: HikeLinkKey, method: Request.Builder.() -> Unit): HikeLinkAnswer =
        withContext(ioDispatcher) {
            heldBack() ?: try {
                val request = Request.Builder()
                    .url(
                        site.newBuilder().encodedPath(
                            "/"
                        ).addPathSegments(API_PATH).addPathSegment(key.linkId.value).build()
                    )
                    .header("Authorization", "Bearer ${key.value}")
                    .apply(method)
                    .build()
                client.newCall(request).execute().use { response ->
                    answerOf(response.code, isStop = request.method == "DELETE")
                }
            } catch (_: IOException) {
                HikeLinkAnswer.UNAVAILABLE
            }
        }

    private fun answerOf(status: Int, isStop: Boolean): HikeLinkAnswer = when (status) {
        HTTP_OK, HTTP_CREATED, HTTP_NO_CONTENT -> HikeLinkAnswer.DONE
        HTTP_FORBIDDEN -> HikeLinkAnswer.REFUSED
        HTTP_GONE -> HikeLinkAnswer.GONE
        HTTP_TOO_MANY_REQUESTS -> HikeLinkAnswer.BUSY
        // The site only refuses an individual DELETE for a bad key. An endpoint failure
        // such as 404 or 405 must pause the batch without trying every remaining link.
        HTTP_CONFLICT, HTTP_LENGTH_REQUIRED, HTTP_TOO_LARGE, HTTP_UNPROCESSABLE ->
            if (isStop) HikeLinkAnswer.UNAVAILABLE else HikeLinkAnswer.REFUSED
        else -> HikeLinkAnswer.UNAVAILABLE
    }

    /** What holds the request back now, if anything: no connection, or Data Saver. */
    private fun heldBack(): HikeLinkAnswer? =
        when (val decision = tileNetworkPolicy.decide(TileNetworkPurpose.INTERACTIVE)) {
            TileNetworkDecision.Allowed -> null
            is TileNetworkDecision.Denied -> when (decision.reason) {
                TileNetworkDenialReason.OFFLINE -> HikeLinkAnswer.OFFLINE
                TileNetworkDenialReason.LOW_DATA_MODE -> HikeLinkAnswer.DATA_SAVER
                else -> HikeLinkAnswer.UNAVAILABLE
            }
        }

    companion object {
        const val CALL_TIMEOUT_SECONDS = 60L
        private const val API_PATH = "api/hikes"
        private const val HTTP_OK = 200
        private const val HTTP_CREATED = 201
        private const val HTTP_NO_CONTENT = 204
        private const val HTTP_FORBIDDEN = 403
        private const val HTTP_CONFLICT = 409
        private const val HTTP_GONE = 410
        private const val HTTP_LENGTH_REQUIRED = 411
        private const val HTTP_TOO_LARGE = 413
        private const val HTTP_UNPROCESSABLE = 422
        private const val HTTP_TOO_MANY_REQUESTS = 429
        private val JSON = "application/json; charset=utf-8".toMediaType()
    }
}
