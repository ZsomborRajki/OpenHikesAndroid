package app.openhikes.core.network

import app.openhikes.core.common.OverpassRemarkKind
import app.openhikes.core.common.community.OverpassRemarkException as CuratedOverpassRemarkException
import app.openhikes.core.common.places.OverpassRemarkException as PlaceOverpassRemarkException
import app.openhikes.core.model.CuratedTrailOutage
import app.openhikes.core.model.PlaceSearchOutage
import app.openhikes.core.model.RetryAfterParser
import app.openhikes.core.model.TileNetworkDenialReason
import app.openhikes.core.model.TileNetworkPurpose
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import okhttp3.FormBody
import okhttp3.Interceptor
import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okio.BufferedSink

internal enum class OverpassFailure {
    OFFLINE,
    DATA_SAVER,
    RATE_LIMITED,

    /** Time ran out before the whole answer was here; told to the hiker as [UNAVAILABLE] is. */
    TIMED_OUT,
    UNAVAILABLE;

    fun toCuratedTrailOutage(): CuratedTrailOutage = when (this) {
        OFFLINE -> CuratedTrailOutage.OFFLINE
        DATA_SAVER -> CuratedTrailOutage.DATA_SAVER
        RATE_LIMITED -> CuratedTrailOutage.RATE_LIMITED
        TIMED_OUT, UNAVAILABLE -> CuratedTrailOutage.UNAVAILABLE
    }

    fun toPlaceSearchOutage(): PlaceSearchOutage = when (this) {
        OFFLINE -> PlaceSearchOutage.OFFLINE
        DATA_SAVER -> PlaceSearchOutage.DATA_SAVER
        RATE_LIMITED -> PlaceSearchOutage.RATE_LIMITED
        TIMED_OUT, UNAVAILABLE -> PlaceSearchOutage.UNAVAILABLE
    }
}

internal sealed interface OverpassOutcome<out T> {
    data class Success<T>(val value: T) : OverpassOutcome<T>

    data class Failed(val failure: OverpassFailure) : OverpassOutcome<Nothing>
}

/**
 * Single Overpass HTTP dispatcher shared by curated trails (listing, geometry pass, direct
 * preview) and places. Applies one provider wait policy across all callers.
 *
 * [TileNetworkPolicy] and [OverpassRetryDeadline] are checked before a call starts and again in a
 * network interceptor, after DNS and connecting and immediately before the POST goes out, so Data
 * Saver or a wait recorded by another caller in the meantime still stops it. OkHttp would otherwise
 * repeat a POST by itself: after a connection failure, on a `408`, on a `503` with
 * `Retry-After: 0`, or by following a `307`/`308` redirect. Its own `Retry-After` reading also
 * throws [NumberFormatException] on a `503` whose delay does not fit an `Int`. So the body is
 * one-shot, retries and redirects are off, and the network interceptor moves `Retry-After` to
 * [OVERPASS_RETRY_AFTER_HEADER] before OkHttp's follow-up logic sees it; [RetryAfterParser] alone
 * reads and bounds it.
 *
 * Overpass sends nothing at all until a query is done, so the silence a request sits through is the
 * wait for a slot plus the whole query. Each request is therefore given a read timeout made from its
 * own query's limit, by iOS's sum (`OverpassRequest.idleTimeout`), and one limit over all of it, see
 * [readTimeoutSeconds] and [overallTimeoutSeconds]. Running out of that time is no answer, so it
 * holds no other request back; it is told apart as [OverpassFailure.TIMED_OUT] for a caller that
 * would otherwise sit out the same wait again.
 */
@Singleton
internal class OverpassClient @Inject constructor(
    @ManifestOkHttpClient httpClient: OkHttpClient,
    private val tileNetworkPolicy: TileNetworkPolicy,
    private val retryDeadline: OverpassRetryDeadline,
    @OverpassEndpointUrl private val endpointUrl: String
) {
    private val overpassHttpClient: OkHttpClient = httpClient.newBuilder()
        .retryOnConnectionFailure(false)
        .followRedirects(false)
        .followSslRedirects(false)
        .addNetworkInterceptor(::interceptNetworkSend)
        .build()

    /**
     * Sends [query], which asks the server for [serverTimeoutSeconds] in its `[timeout:]`, and reads
     * the answer with [decode]. Cancelling the caller cancels the request, also halfway through its
     * answer, and ends in that cancellation rather than in an [OverpassOutcome].
     */
    suspend fun <T> execute(query: String, serverTimeoutSeconds: Int, decode: (ByteArray) -> T): OverpassOutcome<T> {
        currentBlockFailure()?.let { return OverpassOutcome.Failed(it) }
        val body = OneShotRequestBody(FormBody.Builder().add("data", query).build())
        val request = Request.Builder().url(endpointUrl).post(body).build()
        return try {
            clientWaitingFor(serverTimeoutSeconds).executeCancellably(request) { response ->
                handleResponse(response, decode)
            }
        } catch (refused: OverpassSendRefusedException) {
            OverpassOutcome.Failed(refused.failure)
        } catch (_: InterruptedIOException) {
            OverpassOutcome.Failed(failureWithoutAnswer(OverpassFailure.TIMED_OUT))
        } catch (_: IOException) {
            OverpassOutcome.Failed(failureWithoutAnswer(OverpassFailure.UNAVAILABLE))
        }
    }

    private fun failureWithoutAnswer(whileAllowed: OverpassFailure): OverpassFailure = networkRefusal() ?: whileAllowed

    /** [overpassHttpClient] with a query's own timeouts, on the same connections and dispatcher. */
    private fun clientWaitingFor(serverTimeoutSeconds: Int): OkHttpClient = overpassHttpClient.newBuilder()
        .readTimeout(readTimeoutSeconds(serverTimeoutSeconds), TimeUnit.SECONDS)
        .callTimeout(overallTimeoutSeconds(serverTimeoutSeconds), TimeUnit.SECONDS)
        .build()

    private fun interceptNetworkSend(chain: Interceptor.Chain): Response {
        currentBlockFailure()?.let { throw OverpassSendRefusedException(it) }
        val response = chain.proceed(chain.request())
        val retryAfter = response.header(RETRY_AFTER_HEADER) ?: return response
        return response.newBuilder()
            .removeHeader(RETRY_AFTER_HEADER)
            .header(OVERPASS_RETRY_AFTER_HEADER, retryAfter)
            .build()
    }

    private fun <T> handleResponse(response: Response, decode: (ByteArray) -> T): OverpassOutcome<T> =
        when (response.code) {
            HTTP_OK -> response.body.boundedBytes(MAX_ANSWER_BYTES)?.let { decodePayload(it, decode) }
                ?: OverpassOutcome.Failed(OverpassFailure.UNAVAILABLE)
            RetryAfterParser.HTTP_TOO_MANY_REQUESTS -> {
                retryDeadline.recordRateLimit(response.retryAfter())
                OverpassOutcome.Failed(OverpassFailure.RATE_LIMITED)
            }
            RetryAfterParser.HTTP_SERVICE_UNAVAILABLE, HTTP_GATEWAY_TIMEOUT -> {
                retryDeadline.recordBusy(response.retryAfter())
                OverpassOutcome.Failed(OverpassFailure.RATE_LIMITED)
            }
            else -> OverpassOutcome.Failed(OverpassFailure.UNAVAILABLE)
        }

    private fun <T> decodePayload(bytes: ByteArray, decode: (ByteArray) -> T): OverpassOutcome<T> = try {
        OverpassOutcome.Success(decode(bytes))
    } catch (remark: CuratedOverpassRemarkException) {
        OverpassOutcome.Failed(handleRemark(remark.kind))
    } catch (remark: PlaceOverpassRemarkException) {
        OverpassOutcome.Failed(handleRemark(remark.kind))
    } catch (_: IllegalArgumentException) {
        OverpassOutcome.Failed(OverpassFailure.UNAVAILABLE)
    }

    private fun handleRemark(kind: OverpassRemarkKind): OverpassFailure = when (kind) {
        OverpassRemarkKind.QUOTA_REFUSED -> {
            retryDeadline.recordRateLimit()
            OverpassFailure.RATE_LIMITED
        }
        OverpassRemarkKind.BUSY_OR_ABORTED -> {
            retryDeadline.recordBusy()
            OverpassFailure.RATE_LIMITED
        }
        OverpassRemarkKind.OTHER -> OverpassFailure.UNAVAILABLE
    }

    private fun currentBlockFailure(): OverpassFailure? =
        networkRefusal() ?: OverpassFailure.RATE_LIMITED.takeIf { retryDeadline.isCoolingDown() }

    /** What the network policy holds a request back for now, or `null` when it lets one out. */
    private fun networkRefusal(): OverpassFailure? =
        when (tileNetworkPolicy.decide(TileNetworkPurpose.INTERACTIVE).denialReason) {
            null -> null
            TileNetworkDenialReason.OFFLINE -> OverpassFailure.OFFLINE
            TileNetworkDenialReason.LOW_DATA_MODE -> OverpassFailure.DATA_SAVER
            TileNetworkDenialReason.LOW_POWER_MODE,
            TileNetworkDenialReason.THERMAL,
            TileNetworkDenialReason.CELLULAR_SPECULATIVE -> OverpassFailure.UNAVAILABLE
        }

    private fun Response.retryAfter(): String? = header(OVERPASS_RETRY_AFTER_HEADER) ?: header(RETRY_AFTER_HEADER)

    private class OverpassSendRefusedException(val failure: OverpassFailure) :
        IOException("Overpass request refused before sending: $failure")

    private class OneShotRequestBody(private val delegate: RequestBody) : RequestBody() {
        override fun contentType(): MediaType? = delegate.contentType()

        override fun contentLength(): Long = delegate.contentLength()

        override fun writeTo(sink: BufferedSink) = delegate.writeTo(sink)

        override fun isOneShot(): Boolean = true
    }

    companion object {
        const val DEFAULT_ENDPOINT = "https://overpass-api.de/api/interpreter"
        const val OVERPASS_RETRY_AFTER_HEADER = "X-OpenHikes-Overpass-Retry-After"

        /**
         * The trails with their lines over the largest area asked for at once took 12 MB where the
         * Moselle meets the Rhine: a long-distance path that crosses the area comes with its whole line.
         */
        const val MAX_ANSWER_BYTES = 32L * 1024 * 1024
        private const val RETRY_AFTER_HEADER = "Retry-After"
        private const val HTTP_OK = 200
        private const val HTTP_GATEWAY_TIMEOUT = 504

        /** The longest Overpass keeps a request in its queue before a slot frees, by its own figure. */
        private const val QUEUE_ALLOWANCE_SECONDS = 15L

        /** For the answer's way here, and for a server that overruns its own limit. */
        private const val TRANSFER_ALLOWANCE_SECONDS = 20L

        /** How long a query given [serverTimeoutSeconds] may leave the connection silent. */
        private fun readTimeoutSeconds(serverTimeoutSeconds: Int): Long =
            QUEUE_ALLOWANCE_SECONDS + serverTimeoutSeconds + TRANSFER_ALLOWANCE_SECONDS

        /**
         * How long the whole request may take, from looking up the host to the answer's last byte:
         * an answer that only begins as the silence runs out still has its time to arrive.
         */
        private fun overallTimeoutSeconds(serverTimeoutSeconds: Int): Long =
            readTimeoutSeconds(serverTimeoutSeconds) + TRANSFER_ALLOWANCE_SECONDS
    }
}
