package app.openhikes.core.network

import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.links.SharedHikeDocument
import app.openhikes.core.common.links.SharedHikeDocumentRead
import app.openhikes.core.model.SharedHikeLinkId
import app.openhikes.core.model.SharedHikeLinkSource
import app.openhikes.core.model.SharedHikeLoad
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
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.ResponseBody

/**
 * Asks `openhikes.app` for the document behind a shared hike's link: one `GET` of
 * `/api/hikes/<id>`, which the site's Worker answers without any token, with the document it read
 * from the iOS app's public record and checked, or with `404` when no hike has the link (never
 * had, or its sender stopped sharing it), `502` when the record is no document, and `503` when it
 * could not ask just now.
 *
 * The request carries the link's id and nothing else of the hiker's: no account, no device
 * identifier, only the app's `User-Agent` and the phone's IP address that any request carries.
 * The id was checked by [SharedHikeLinkId.parse] before it got here, so no other text reaches
 * the path. It goes only to [baseUrl]'s own scheme and host: a redirect is never followed, so no
 * answer can send the request on to another address, and it reads as no answer. The client keeps
 * no cookies and no cache, and the whole call, slow body included, is given up after
 * [CALL_TIMEOUT_SECONDS]. It goes only while [TileNetworkPolicy] allows interactive requests, so
 * offline and under Data Saver nothing is sent and the answer says which held it back.
 *
 * The body is read only up to [SharedHikeDocument.MAXIMUM_BYTES] (one byte more tells it is too
 * long, and nothing past that is read), then held to every rule of the format by
 * [SharedHikeDocument] again, rather than trusted because the site checked it.
 */
@Singleton
class HttpSharedHikeLinkSource @Inject constructor(
    @TileOkHttpClient private val httpClient: OkHttpClient,
    private val tileNetworkPolicy: TileNetworkPolicy,
    @SharedHikeLinkBaseUrl baseUrl: String,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) : SharedHikeLinkSource {
    private val site: HttpUrl = baseUrl.toHttpUrl()

    // The tile client's pool and User-Agent, without following a redirect anywhere, and with a
    // bound on the whole call that its per-read timeout alone does not give.
    private val client: OkHttpClient = httpClient.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .callTimeout(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .build()

    override suspend fun load(id: SharedHikeLinkId): SharedHikeLoad = withContext(ioDispatcher) {
        heldBack() ?: try {
            fetch(id)
        } catch (_: IOException) {
            heldBack() ?: SharedHikeLoad.Unavailable
        }
    }

    internal fun documentUrl(id: SharedHikeLinkId): HttpUrl = site.newBuilder()
        .encodedPath("/")
        .addPathSegments(API_PATH)
        .addPathSegment(id.value)
        .build()

    private fun fetch(id: SharedHikeLinkId): SharedHikeLoad {
        val request = Request.Builder()
            .url(documentUrl(id))
            .header("Accept", "application/json")
            .get()
            .build()
        return client.newCall(request).execute().use { response ->
            when {
                response.code == HTTP_OK -> response.body.boundedBytes(SharedHikeDocument.MAXIMUM_BYTES.toLong())
                    ?.let(::readDocument)
                    ?: SharedHikeLoad.Unreadable
                response.code == HTTP_NOT_FOUND -> SharedHikeLoad.NotFound
                response.code == HTTP_BAD_GATEWAY -> SharedHikeLoad.Unreadable
                else -> SharedHikeLoad.Unavailable
            }
        }
    }

    private fun readDocument(bytes: ByteArray): SharedHikeLoad = when (val read = SharedHikeDocument.read(bytes)) {
        is SharedHikeDocumentRead.Read -> SharedHikeLoad.Loaded(read.hike)
        SharedHikeDocumentRead.NewerVersion -> SharedHikeLoad.NewerVersion
        is SharedHikeDocumentRead.Refused -> SharedHikeLoad.Unreadable
    }

    /** What holds the request back now, if anything: no connection, or Data Saver. */
    private fun heldBack(): SharedHikeLoad? =
        when (val decision = tileNetworkPolicy.decide(TileNetworkPurpose.INTERACTIVE)) {
            TileNetworkDecision.Allowed -> null
            is TileNetworkDecision.Denied -> when (decision.reason) {
                TileNetworkDenialReason.OFFLINE -> SharedHikeLoad.Offline
                TileNetworkDenialReason.LOW_DATA_MODE -> SharedHikeLoad.DataSaver
                else -> SharedHikeLoad.Unavailable
            }
        }

    companion object {
        const val DEFAULT_BASE_URL = "https://${SharedHikeLinkId.HOST}"
        const val CALL_TIMEOUT_SECONDS = 30L
        private const val API_PATH = "api/hikes"
        private const val HTTP_OK = 200
        private const val HTTP_NOT_FOUND = 404
        private const val HTTP_BAD_GATEWAY = 502
    }
}

/** The whole body, or `null` when it is longer than [maxBytes]; at most `maxBytes + 1` bytes are read. */
private fun ResponseBody.boundedBytes(maxBytes: Long): ByteArray? {
    if (contentLength() > maxBytes) return null
    val source = source()
    return if (source.request(maxBytes + 1)) null else source.buffer.readByteArray()
}
