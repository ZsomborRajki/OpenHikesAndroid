package app.openhikes.core.network

import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.places.CommonsApiException
import app.openhikes.core.common.places.CommonsPhotoQuery
import app.openhikes.core.model.RetryAfterParser
import app.openhikes.core.model.TileNetworkDecision
import app.openhikes.core.model.TileNetworkPurpose
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

/**
 * Dispatches discovery, place cards, and photo repair through the same Commons cooldown. Only
 * Commons Action API requests take the permit. Decode their replies before releasing it so that
 * an API-level busy answer also stops the next caller already waiting its turn.
 *
 * Callers are handed a successful answer already read whole. One longer than its [Kind] allows is
 * no answer, as one that never came.
 */
@Singleton
class WikimediaRequests @Inject constructor(
    @TileOkHttpClient httpClient: OkHttpClient,
    private val tileNetworkPolicy: TileNetworkPolicy,
    private val gate: CommonsRequestGate,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) {
    private val client = httpClient.newBuilder().addNetworkInterceptor { chain ->
        val request = chain.request()
        val kind = checkNotNull(request.tag(Kind::class.java))
        // This runs after connecting and again for each redirect or retry.
        if (!canSend(kind)) throw IOException("Wikimedia request blocked before sending")
        chain.proceed(request)
    }.build()

    internal fun networkDecision(): TileNetworkDecision = tileNetworkPolicy.decide(TileNetworkPurpose.INTERACTIVE)

    internal fun isCommonsCoolingDown(): Boolean = gate.isCoolingDown()

    internal fun canSendToCommons(): Boolean = canSend(Kind.COMMONS_API)

    internal suspend fun <T> commonsApi(url: String, onResponse: (Response) -> T?): T? {
        if (!canSendToCommons()) return null
        return gate.withApiPermit { request(url, Kind.COMMONS_API, onResponse) }
    }

    internal suspend fun <T> commonsImage(url: String, onResponse: (Response) -> T?): T? =
        request(url, Kind.COMMONS_IMAGE, onResponse)

    internal suspend fun <T> json(url: String, onResponse: (Response) -> T?): T? =
        request(url, Kind.OTHER_JSON, onResponse)

    private suspend fun <T> request(url: String, kind: Kind, onResponse: (Response) -> T?): T? =
        withContext(ioDispatcher) {
            // Recheck after any permit or IO dispatcher wait, before creating the call.
            if (!canSend(kind)) return@withContext null
            val request = Request.Builder().url(url).tag(Kind::class.java, kind)
                .apply { if (kind != Kind.COMMONS_IMAGE) header("Accept", "application/json") }
                .build()
            try {
                client.executeCancellably(request) { response -> readResponse(kind, response, onResponse) }
            } catch (_: IOException) {
                null
            }
        }

    private fun <T> readResponse(kind: Kind, response: Response, onResponse: (Response) -> T?): T? {
        if (response.priorResponse != null && !kind.acceptsRedirect(response.request.url)) return null
        val retryAfter = response.header("Retry-After")
        if (kind.isCommons) {
            when (response.code) {
                RetryAfterParser.HTTP_TOO_MANY_REQUESTS -> gate.recordRateLimit(retryAfter)
                RetryAfterParser.HTTP_SERVICE_UNAVAILABLE -> retryAfter?.let(gate::recordRateLimit)
            }
        }
        return try {
            val answer = if (response.isSuccessful) response.readWhole(kind.maxBytes) else response
            answer?.let(onResponse)
        } catch (apiError: CommonsApiException) {
            if (apiError.isBusy && kind.isCommons) gate.recordRateLimit(retryAfter)
            null
        }
    }

    private fun Response.readWhole(maxBytes: Long): Response? =
        body.boundedBytes(maxBytes)?.let { newBuilder().body(it.toResponseBody(body.contentType())).build() }

    private fun canSend(kind: Kind): Boolean = networkDecision().isAllowed &&
        (!kind.isCommons || !isCommonsCoolingDown())

    internal enum class Kind(val isCommons: Boolean, val maxBytes: Long) {
        COMMONS_API(true, MAX_API_BYTES),
        COMMONS_IMAGE(true, MAX_IMAGE_BYTES),
        OTHER_JSON(false, MAX_ITEM_BYTES);

        fun acceptsRedirect(url: HttpUrl): Boolean = when (this) {
            COMMONS_API -> url.isHttps && url.host == "commons.wikimedia.org"
            COMMONS_IMAGE -> url.isHttps && url.host in CommonsPhotoQuery.IMAGE_HOSTS
            OTHER_JSON -> true
        }
    }

    private companion object {
        /** The longest answers, 50 files described, take a few hundred KB. */
        const val MAX_API_BYTES = 8L * 1024 * 1024

        /** Far above any 960 px thumbnail. */
        const val MAX_IMAGE_BYTES = 16L * 1024 * 1024

        /** Wikidata's item for the United States, among its largest, takes 1.7 MB; an article's summary a few KB. */
        const val MAX_ITEM_BYTES = 16L * 1024 * 1024
    }
}
