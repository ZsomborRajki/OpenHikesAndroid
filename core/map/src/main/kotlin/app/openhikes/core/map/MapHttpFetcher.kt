package app.openhikes.core.map

import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.network.TileOkHttpClient
import java.io.IOException
import java.time.Instant as JavaInstant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Date
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.CacheControl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.maplibre.compose.resource.MapResourceKind

/** One request MapLibre makes of a server, with what its cache already knows about it. */
internal class MapHttpRequest(
    val url: String,
    val kind: MapResourceKind = MapResourceKind.Tile,
    /** The inclusive byte range to ask for, or `null` for the whole resource. */
    val range: LongRange? = null,
    val priorEtag: String? = null,
    val priorModified: Instant? = null,
    val priorExpires: Instant? = null,
    val priorData: ByteArray? = null
) {
    /** MapLibre drew the resource from its cache already and only asks whether it changed. */
    val hasDrawnCopy: Boolean
        get() = priorData == null && (priorEtag != null || priorModified != null || priorExpires != null)
}

/** What the app answers MapLibre for a [MapHttpRequest], mirroring its resource results. */
internal sealed interface MapHttpLoad {
    class Bytes(
        val bytes: ByteArray,
        val etag: String? = null,
        val mustRevalidate: Boolean = false,
        val modified: Instant? = null,
        val expires: Instant? = null
    ) : MapHttpLoad

    /** A 204, or a tile the server has none of: MapLibre draws nothing there and reports no error. */
    class NoContent(val modified: Instant? = null, val expires: Instant? = null) : MapHttpLoad

    class NotModified(val modified: Instant? = null, val expires: Instant? = null) : MapHttpLoad

    /** A failure. [message] never names the URL, which can hold a provider's key. */
    class Failed(val reason: Reason, val message: String, val retryAfter: Instant? = null) : MapHttpLoad

    enum class Reason { NOT_FOUND, SERVER, CONNECTION, RATE_LIMIT, OTHER }
}

/** A server's answer to one [MapHttpRequest], its body read whole. */
internal class MapHttpResponse(
    val code: Int,
    val bytes: ByteArray?,
    val etag: String?,
    val mustRevalidate: Boolean,
    val modified: Instant?,
    val expires: Instant?,
    val retryAfter: Instant?
) {
    companion object {
        const val HTTP_OK = 200
        const val HTTP_NO_CONTENT = 204
        const val HTTP_PARTIAL = 206
        const val HTTP_NOT_MODIFIED = 304
        const val HTTP_NOT_FOUND = 404
        const val HTTP_TOO_MANY_REQUESTS = 429
        val HTTP_SERVER_ERRORS = 500..599

        /** Reads [response]'s caching headers as MapLibre's own loader does: `max-age` first, then `Expires`. */
        fun of(response: Response, now: Instant): MapHttpResponse {
            val cacheControl = CacheControl.parse(response.headers)
            val maxAge = cacheControl.maxAgeSeconds.takeIf { it >= 0 }
            val expires = maxAge?.let { now + it.seconds } ?: response.headers.getDate("Expires")?.toTimeInstant()
            // Seconds to wait, or the date to wait until.
            val retryAfter = response.header("Retry-After")?.trim()?.toLongOrNull()?.let { now + it.seconds }
                ?: response.headers.getDate("Retry-After")?.toTimeInstant()
            val hasBody = response.code == HTTP_OK || response.code == HTTP_PARTIAL
            return MapHttpResponse(
                code = response.code,
                bytes = if (hasBody) response.body.bytes() else null,
                etag = response.header("ETag"),
                mustRevalidate = cacheControl.mustRevalidate || cacheControl.noCache,
                modified = response.headers.getDate("Last-Modified")?.toTimeInstant(),
                expires = expires,
                retryAfter = retryAfter
            )
        }

        private fun Date.toTimeInstant(): Instant = Instant.fromEpochMilliseconds(time)
    }
}

/**
 * Sends MapLibre's requests through the app's own HTTP client ([TileOkHttpClient]), so each carries
 * the OpenHikes `User-Agent` like every other request the app makes. The map engine's own client
 * sends `MapLibreNative/1.0` and, at the engine version this build runs, rejects any other: a
 * request it sends cannot say it comes from OpenHikes.
 *
 * The client keeps no cache of its own, so what is fetched here lives only where MapLibre's own
 * loader would have put it: in MapLibre's ambient cache (and in the kept tiles, for a tile kept).
 *
 * At most [MAX_CONCURRENT_REQUESTS] are in flight, as with MapLibre's own loader, and a request
 * MapLibre drops, as when the map moves on, stops downloading. Runs on the IO dispatcher, never on
 * MapLibre's render thread.
 */
@Singleton
internal class MapHttpFetcher @Inject constructor(
    @TileOkHttpClient private val httpClient: OkHttpClient,
    private val clock: OpenHikesClock,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) {
    private val permits = Semaphore(MAX_CONCURRENT_REQUESTS)

    /**
     * Fetches [request], with its validators when [conditional]. Throws [IOException] when no answer
     * came, and cancels the download when the caller is cancelled.
     */
    suspend fun fetch(request: MapHttpRequest, conditional: Boolean): MapHttpResponse = permits.withPermit {
        withContext(ioDispatcher) {
            val call = httpClient.newCall(request.toOkHttpRequest(conditional))
            // The call blocks this thread, so a cancellation cannot reach it: this watch cancels it.
            val cancelWhenDropped = launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    awaitCancellation()
                } finally {
                    call.cancel()
                }
            }
            try {
                call.execute().use { response -> MapHttpResponse.of(response, now()) }
            } catch (failure: IOException) {
                // A call cancelled because MapLibre dropped it ends as a cancellation, not a failure.
                currentCoroutineContext().ensureActive()
                throw failure
            } finally {
                cancelWhenDropped.cancel()
            }
        }
    }

    fun now(): Instant = Instant.fromEpochMilliseconds(clock.nowEpochMillis())

    private fun MapHttpRequest.toOkHttpRequest(conditional: Boolean): Request {
        val builder = Request.Builder().url(url)
        range?.let { builder.header("Range", "bytes=${it.first}-${it.last}") }
        if (conditional) {
            priorEtag?.let { builder.header("If-None-Match", it) }
            priorModified?.let { builder.header("If-Modified-Since", httpDate(it)) }
        }
        return builder.build()
    }

    private companion object {
        /** MapLibre Native's own `DEFAULT_MAXIMUM_CONCURRENT_REQUESTS`. */
        const val MAX_CONCURRENT_REQUESTS = 20

        fun httpDate(instant: Instant): String = DateTimeFormatter.RFC_1123_DATE_TIME.format(
            JavaInstant.ofEpochMilli(instant.toEpochMilliseconds()).atZone(ZoneOffset.UTC)
        )
    }
}
