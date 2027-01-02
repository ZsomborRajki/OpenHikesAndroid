package app.openhikes.core.map

import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.network.TileOkHttpClient
import app.openhikes.core.network.boundedBytes
import java.io.IOException
import java.time.Instant as JavaInstant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.CacheControl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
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
    val priorData: ByteArray? = null,
    /** MapLibre only revalidates a copy it drew already (see [MapRequestSlots]). */
    val lowPriority: Boolean = false
) {
    /** MapLibre drew the resource from its cache already and only asks whether it changed. */
    val hasDrawnCopy: Boolean
        get() = priorData == null && (priorEtag != null || priorModified != null || priorExpires != null)

    val isOpenStreetMapTile: Boolean =
        kind == MapResourceKind.Tile && url.toHttpUrlOrNull()?.host == OPEN_STREET_MAP_TILE_HOST

    private companion object {
        const val OPEN_STREET_MAP_TILE_HOST = "tile.openstreetmap.org"
    }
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

    /** A failure. */
    class Failed(val reason: Reason, val message: String, val retryAfter: Instant? = null) : MapHttpLoad

    enum class Reason { NOT_FOUND, SERVER, CONNECTION, RATE_LIMIT, OTHER }
}

/** A server's answer to one [MapHttpRequest], its body read whole. */
internal class MapHttpResponse(
    val code: Int,
    /** `null` for an answer that has no body, and for a 200 or 206 longer than [MAX_BODY_BYTES]. */
    val bytes: ByteArray?,
    val etag: String?,
    /** `Cache-Control: must-revalidate`, the one flag MapLibre's own loader reads. */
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

        /** Tiles are the largest of what a map asks for, at most a few MB unpacked. */
        const val MAX_BODY_BYTES = 16L * 1024 * 1024
        val HTTP_SERVER_ERRORS = 500..599

        /**
         * Reads [response]'s headers as MapLibre Native's own loader does (`http::CacheControl::parse`,
         * `http::parseRetryHeaders`): the expiry from `max-age`, else from `Expires`; `must-revalidate`;
         * and when to ask again from `Retry-After` (seconds to wait, or the date to wait until), else
         * for a 429 from `x-rate-limit-reset` (the second since the epoch to wait until). For OpenStreetMap
         * tiles, [openStreetMapSentAt] lets us count the time a response has already aged.
         */
        fun of(response: Response, now: Instant, openStreetMapSentAt: Instant?): MapHttpResponse {
            val cacheControl = CacheControl.parse(response.headers)
            val maxAge = cacheControl.maxAgeSeconds.takeIf { it >= 0 }?.seconds
            val expires = if (openStreetMapSentAt != null) {
                response.openStreetMapExpiry(maxAge, openStreetMapSentAt, now)
            } else {
                maxAge?.let { now + it } ?: response.headers.getDate("Expires")?.toTimeInstant()
            }
            val retryAfterHeader = response.header("Retry-After")?.trim()
            val retryAfter = if (retryAfterHeader != null) {
                retryAfterHeader.toLongOrNull()?.let { now + it.seconds }
                    ?: response.headers.getDate("Retry-After")?.toTimeInstant()
            } else if (response.code == HTTP_TOO_MANY_REQUESTS) {
                response.header("x-rate-limit-reset")?.trim()?.toLongOrNull()?.let(Instant::fromEpochSeconds)
            } else {
                null
            }
            val hasBody = response.code == HTTP_OK || response.code == HTTP_PARTIAL
            return MapHttpResponse(
                code = response.code,
                bytes = if (hasBody) response.body.boundedBytes(MAX_BODY_BYTES) else null,
                etag = response.header("ETag"),
                mustRevalidate = cacheControl.mustRevalidate,
                modified = response.headers.getDate("Last-Modified")?.toTimeInstant(),
                expires = expires,
                retryAfter = retryAfter
            )
        }

        /**
         * Accounts for time already spent in an upstream cache as specified by RFC 9111 §4.2.
         *
         * The seven days OpenStreetMap's `stale-if-error` allows are not added: MapLibre has one
         * expiry for reading a tile as fresh and for asking about it again.
         */
        private fun Response.openStreetMapExpiry(maxAge: Duration?, sentAt: Instant, receivedAt: Instant): Instant? {
            val date = headers.getDate("Date")?.toTimeInstant() ?: receivedAt
            val lifetime = maxAge ?: headers.getDate("Expires")?.let { it.toTimeInstant() - date } ?: return null
            val age = header("Age")?.toLongOrNull()?.coerceIn(0, Int.MAX_VALUE.toLong())?.seconds ?: Duration.ZERO
            val transit = (receivedAt - sentAt).coerceAtLeast(Duration.ZERO)
            val initialAge = maxOf(receivedAt - date, age + transit)
            return receivedAt + (lifetime - initialAge)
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
 * The client is the tile client's own ([OkHttpClient.newBuilder]: the same `User-Agent`, the same
 * connection pool, and no cache of its own, so what is fetched here lives only where MapLibre's own
 * loader would have put it: in MapLibre's ambient cache). Only its timeouts are MapLibre's rather
 * than the tile client's 10 seconds, so a weak signal fails no more map requests than it did when
 * MapLibre sent them:
 *
 * - [CONNECT_TIMEOUT_SECONDS] to connect, MapLibre's own (`HTTP_CONNECT_TIMEOUT_SECONDS`);
 * - no read, write or call timeout, as MapLibre set none: a download that is slow but still moving
 *   completes however long it takes. On a weak signal the twenty requests in flight share one
 *   HTTP/2 connection, so a stream can go minutes between two frames while the link is busy with
 *   the others; any bound on that would fail tiles MapLibre's own transport finished, and a tile
 *   that fails is not asked again until the map moves. A request on a connection that died holds
 *   its slot until MapLibre drops it, as it did with MapLibre's own transport.
 *
 * At most [MAX_CONCURRENT_REQUESTS] are in flight, as with MapLibre's own loader, handed out by
 * [MapRequestSlots] with MapLibre's priorities, and a request MapLibre drops, as when the map moves
 * on, stops waiting or downloading. Runs on the IO dispatcher, never on MapLibre's render thread.
 *
 * Every status a server answers is told to [refusalWatch] here, where it is first known, so the map
 * can tell the hiker when its server refuses it ([MapTileRefusalWatch]).
 */
@Singleton
internal class MapHttpFetcher(
    tileClient: OkHttpClient,
    private val clock: OpenHikesClock,
    private val ioDispatcher: CoroutineDispatcher,
    maxConcurrentRequests: Int = MAX_CONCURRENT_REQUESTS,
    private val refusalWatch: MapTileRefusalWatch? = null
) {
    @Inject
    constructor(
        @TileOkHttpClient tileClient: OkHttpClient,
        clock: OpenHikesClock,
        @IoDispatcher ioDispatcher: CoroutineDispatcher,
        refusalWatch: MapTileRefusalWatch
    ) : this(tileClient, clock, ioDispatcher, MAX_CONCURRENT_REQUESTS, refusalWatch)

    /** Visible to tests, which check its timeouts. */
    internal val httpClient: OkHttpClient = tileClient.newBuilder()
        .connectTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.SECONDS)
        .writeTimeout(0, TimeUnit.SECONDS)
        .callTimeout(0, TimeUnit.SECONDS)
        .build()

    private val slots = MapRequestSlots(maxConcurrentRequests)

    /**
     * Fetches [request], with its validators when [conditional], once it has a slot and only if
     * [maySend] still says yes then, immediately before it goes out; `null` when it said no and
     * nothing was sent. Throws [IOException] when no answer came, and cancels the download when
     * the caller is cancelled.
     */
    suspend fun fetch(
        request: MapHttpRequest,
        conditional: Boolean,
        maySend: () -> Boolean = { true }
    ): MapHttpResponse? = slots.withSlot(request.lowPriority) {
        withContext(ioDispatcher) {
            if (!maySend()) return@withContext null
            val call = httpClient.newCall(request.toOkHttpRequest(conditional))
            // The call blocks this thread, so a cancellation cannot reach it: this watch cancels it.
            val cancelWhenDropped = launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    awaitCancellation()
                } finally {
                    call.cancel()
                }
            }
            // Numbered as it goes out, so its answer is judged in the order the requests were sent.
            val sentAs = refusalWatch?.onSent() ?: 0L
            val openStreetMapSentAt = if (request.isOpenStreetMapTile) now() else null
            try {
                call.execute().use { response -> MapHttpResponse.of(response, now(), openStreetMapSentAt) }
                    .also { refusalWatch?.onAnswer(request, it.code, sentAs) }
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
        // The ambient cache can use a fragment in its tile template. HTTP requests never need it.
        val builder = Request.Builder().url(url.substringBefore('#'))
        range?.let { builder.header("Range", "bytes=${it.first}-${it.last}") }
        // One validator, as MapLibre's own transport sends: the ETag when there is one, else the date.
        if (conditional) {
            when {
                priorEtag != null -> builder.header("If-None-Match", priorEtag)
                priorModified != null -> builder.header("If-Modified-Since", httpDate(priorModified))
            }
        }
        return builder.build()
    }

    internal companion object {
        /** MapLibre Native's own `DEFAULT_MAXIMUM_CONCURRENT_REQUESTS`. */
        const val MAX_CONCURRENT_REQUESTS = 20

        /** MapLibre Native's own HTTP transport's `HTTP_CONNECT_TIMEOUT_SECONDS`. */
        const val CONNECT_TIMEOUT_SECONDS = 30L

        fun httpDate(instant: Instant): String = DateTimeFormatter.RFC_1123_DATE_TIME.format(
            JavaInstant.ofEpochMilli(instant.toEpochMilliseconds()).atZone(ZoneOffset.UTC)
        )
    }
}
