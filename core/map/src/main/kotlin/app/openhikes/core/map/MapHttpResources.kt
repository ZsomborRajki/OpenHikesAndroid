package app.openhikes.core.map

import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.network.TileNetworkPolicy
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.maplibre.compose.resource.MapResourceKind

/**
 * Every request MapLibre makes of a server, fetched through the app's own client by
 * [MapHttpFetcher], so each identifies OpenHikes: the tiles, styles, TileJSON, sprites and glyphs of
 * OpenStreetMap and OpenFreeMap. (The OpenHikes maps' own tiles and glyphs never reach MapLibre's
 * loader at all.)
 *
 * Taking a request over from MapLibre Native's own loader (`OnlineFileSource`), this does what that
 * loader did, read from its source at the version this build runs:
 *
 * - send the cached copy's validators and wait until expiry when MapLibre already drew it while
 *   fresh. A 304 for a copy that must be revalidated needs a full answer (see [notModified]).
 * - a status read as that loader reads it, so the map tells a refusal (401, 403: a failure that is
 *   not retried) from a rate limit (429, with when to ask again) and from a lost connection, and
 *   caching headers read as it reads them. OpenStreetMap raster tiles also carry
 *   `must-revalidate` so their copies cannot be loaded from cache after expiry (see
 *   [useAmbientCache]).
 *   Each status is also told to [MapTileRefusalWatch] (by [MapHttpFetcher]), which tells the hiker
 *   when the map drawn is refused, something MapLibre's own loader never could;
 * - while requests are not allowed (no connection, or Data Saver on a metered one) nothing is sent:
 *   the request waits, as MapLibre's own did under the forced-offline mode, and goes out once they
 *   are, with no new request from the map. What decides is Android's answer at that moment
 *   ([TileNetworkPolicy.decide]), never a remembered one (see [awaitRequestsAllowed]);
 * - a style, TileJSON, sprite or glyph request that failed for a lost connection, a server error or
 *   a rate limit is asked again on MapLibre's own schedule (`http::errorRetryTimeout`, see
 *   [retryWait]), never before a server's `Retry-After`, for as long as MapLibre still wants it:
 *   when the map drops it, the wait ends with it. A tile is asked once, as MapLibre's tile loader
 *   does.
 *
 * MapLibre stores every answer in its ambient cache, as it stored what its own loader fetched.
 *
 * One thing that loader did cannot be done here: a style, TileJSON, sprite or glyph request it had
 * answered stayed open, and it asked again at each later expiry for as long as the map lived. A
 * request taken by a resource provider is answered once and is then closed, so here a resource is
 * asked about again only when MapLibre asks for it again (a new map, or a new style). That asks
 * the provider less, never more; a hiker sees a changed style at the next map rather than mid-walk.
 *
 * **When to remove this.** MapLibre's own loader at the version this build
 * runs (maplibre-compose 0.20.0 on maplibre-native-ffi 0.202610.0) sends `MapLibreNative/1.0` and
 * refuses another `User-Agent`. Once the app runs a release whose runtime takes the app's
 * `User-Agent` (maplibre-native-ffi 0.202612 or later, first used by maplibre-compose 0.22.0), and
 * a test at the `:core:map` seam shows MapLibre's own requests carrying it, delete this class and
 * its test, [MapHttpFetcher] and its [MapRequestSlots], and the `web` route of
 * [OpenHikesMapResourceProvider] (which then declines every web request, so MapLibre fetches it
 * itself), and set the `User-Agent` in `MapRuntimeConfigurator`. Before deleting it, preserve
 * OpenStreetMap's expiry policy and find another way for [MapTileRefusalWatch] to hear a refused
 * map's statuses. MapLibre Compose's map events at 0.20.0 give it no failed request to report.
 */
@Singleton
internal class MapHttpResources @Inject constructor(
    private val fetcher: MapHttpFetcher,
    private val tileNetworkPolicy: TileNetworkPolicy
) {
    /** Every web address: a request this declined would go out as MapLibre's own. */
    fun accepts(url: String): Boolean = url.toHttpUrlOrNull() != null

    suspend fun load(request: MapHttpRequest): MapHttpLoad {
        if (request.url.toHttpUrlOrNull() == null) {
            return MapHttpLoad.Failed(MapHttpLoad.Reason.OTHER, "Not a web address")
        }
        awaitExpiryOfDrawnCopy(request)
        return fetchUntilAnswered(request)
    }

    private suspend fun fetchUntilAnswered(request: MapHttpRequest): MapHttpLoad {
        val conditional = request.priorEtag != null || request.priorModified != null
        var failures = 0
        var load = fetchOnce(request, conditional)
        var wait = retryWait(request, load, ++failures)
        while (wait != null) {
            backOff(wait, load)
            load = fetchOnce(request, conditional)
            wait = retryWait(request, load, ++failures)
        }
        return load
    }

    private fun requestsAllowedNow(): Boolean = tileNetworkPolicy.decide(TileNetworkPurpose.INTERACTIVE).isAllowed

    /**
     * A copy MapLibre drew from its cache while still fresh is asked about when it expires, as
     * MapLibre's own loader scheduled it (`OnlineFileRequest::activate`), and not before.
     */
    private suspend fun awaitExpiryOfDrawnCopy(request: MapHttpRequest) {
        val expires = request.priorExpires?.takeIf { request.hasDrawnCopy } ?: return
        val untilExpiry = expires - fetcher.now()
        if (untilExpiry.isPositive()) delay(untilExpiry)
    }

    /**
     * Sends [request] once requests are allowed, asking again whether they are once it has its
     * slot, immediately before it goes out. Waiting for its slot or for the network, a request can
     * wait minutes.
     */
    private suspend fun send(request: MapHttpRequest, conditional: Boolean): MapHttpResponse {
        while (true) {
            awaitRequestsAllowed()
            fetcher.fetch(request, conditional) { requestsAllowedNow() }?.let { return it }
        }
    }

    /**
     * Returns once Android says requests are allowed. The policy's flow only wakes this up: a
     * `WhileSubscribed` flow nothing else collects holds whatever it last saw, so what decides is
     * [TileNetworkPolicy.decide], read live each time. Collecting the flow while waiting keeps
     * Android's callbacks registered, so it follows the network from then on. When the flow says
     * yes while Android says no (its callback not delivered yet), Android is asked again after at
     * most [CATCH_UP].
     */
    private suspend fun awaitRequestsAllowed() {
        val allowed = tileNetworkPolicy.allowsInteractiveRequests
        while (!requestsAllowedNow()) {
            if (allowed.value) {
                withTimeoutOrNull(CATCH_UP) { allowed.first { !it } }
            } else {
                allowed.first { it }
            }
        }
    }

    private suspend fun fetchOnce(request: MapHttpRequest, conditional: Boolean): MapHttpLoad {
        val response = try {
            send(request, conditional)
        } catch (_: IOException) {
            return MapHttpLoad.Failed(MapHttpLoad.Reason.CONNECTION, "No connection")
        }
        return read(request, response, conditional)
    }

    private suspend fun read(request: MapHttpRequest, response: MapHttpResponse, conditional: Boolean): MapHttpLoad {
        val mustRevalidate = response.mustRevalidate || request.isOpenStreetMapTile
        return when (response.code) {
            MapHttpResponse.HTTP_OK, MapHttpResponse.HTTP_PARTIAL -> response.bytes?.let { bytes ->
                MapHttpLoad.Bytes(
                    bytes = bytes,
                    etag = response.etag,
                    mustRevalidate = mustRevalidate,
                    modified = response.modified,
                    expires = response.expires
                )
            } ?: MapHttpLoad.Failed(MapHttpLoad.Reason.OTHER, "Answer too long")

            MapHttpResponse.HTTP_NO_CONTENT -> MapHttpLoad.NoContent(response.modified, response.expires)
            MapHttpResponse.HTTP_NOT_MODIFIED -> notModified(request, response, conditional, mustRevalidate)
            // A tile the server has none of is drawn empty, as MapLibre's own loader draws it.
            MapHttpResponse.HTTP_NOT_FOUND -> if (request.kind == MapResourceKind.Tile) {
                MapHttpLoad.NoContent(response.modified, response.expires)
            } else {
                MapHttpLoad.Failed(MapHttpLoad.Reason.NOT_FOUND, "Not found")
            }

            MapHttpResponse.HTTP_TOO_MANY_REQUESTS ->
                MapHttpLoad.Failed(MapHttpLoad.Reason.RATE_LIMIT, "Rate limited", response.retryAfter)

            in MapHttpResponse.HTTP_SERVER_ERRORS ->
                MapHttpLoad.Failed(MapHttpLoad.Reason.SERVER, "Server error ${response.code}", response.retryAfter)

            else -> MapHttpLoad.Failed(MapHttpLoad.Reason.OTHER, "HTTP ${response.code}")
        }
    }

    /**
     * A 304. MapLibre's ambient cache stores a *not modified* answer's `must-revalidate` with it,
     * but MapLibre Compose's [org.maplibre.compose.resource.MapResourceLoad.NotModified] cannot
     * carry the flag. When revalidation is required, answer in full with the cached bytes if
     * MapLibre handed them over, or ask once more without validators. A 304 to that full request
     * is invalid and cannot update the cache.
     */
    private suspend fun notModified(
        request: MapHttpRequest,
        response: MapHttpResponse,
        conditional: Boolean,
        mustRevalidate: Boolean
    ): MapHttpLoad {
        val modified = response.modified ?: request.priorModified
        val priorData = request.priorData
        return when {
            !conditional -> MapHttpLoad.Failed(MapHttpLoad.Reason.OTHER, "HTTP 304 without a validator")
            // MapLibre gave the cached bytes back because it could not draw them; a bare "not
            // modified" would leave the map empty there, so they go back with the new expiry.
            priorData != null -> MapHttpLoad.Bytes(
                bytes = priorData,
                etag = response.etag ?: request.priorEtag,
                mustRevalidate = mustRevalidate,
                modified = modified,
                expires = response.expires
            )

            mustRevalidate -> fetchOnce(request, conditional = false)
            else -> MapHttpLoad.NotModified(modified = modified, expires = response.expires)
        }
    }

    /**
     * How long to wait before asking again after [failures] failed tries in a row, based on
     * MapLibre Native's `http::errorRetryTimeout`: a server error after a second three times, then
     * after 2, 4, 8 … seconds, always waiting longer if `Retry-After` asks for it. A lost connection
     * retries after 1, 2, 4 … seconds; a rate limit when the
     * server's `Retry-After` (or `x-rate-limit-reset`) says, however long that is, else after
     * [DEFAULT_RATE_LIMIT_WAIT]. `null` when the answer stands: every answer to a tile, and any
     * other answer than those three failures.
     */
    private fun retryWait(request: MapHttpRequest, load: MapHttpLoad, failures: Int): Duration? {
        if (request.kind == MapResourceKind.Tile || load !is MapHttpLoad.Failed) return null
        val serverWait = load.retryAfter?.let { (it - fetcher.now()).coerceAtLeast(Duration.ZERO) }
        return when (load.reason) {
            MapHttpLoad.Reason.SERVER ->
                maxOf(doubling(failures - SERVER_QUICK_RETRIES), serverWait ?: Duration.ZERO)
            MapHttpLoad.Reason.CONNECTION -> doubling(failures - 1)
            MapHttpLoad.Reason.RATE_LIMIT -> serverWait ?: DEFAULT_RATE_LIMIT_WAIT
            MapHttpLoad.Reason.NOT_FOUND, MapHttpLoad.Reason.OTHER -> null
        }
    }

    /**
     * Waits [wait] before the next try; cancelled with the request when MapLibre drops it. After a
     * lost connection the wait also ends when requests stop being allowed, so the next try goes
     * out as soon as the network is back, as MapLibre's own loader asked again at once a request
     * that failed for its connection when the network became reachable again.
     */
    private suspend fun backOff(wait: Duration, load: MapHttpLoad) {
        if (load is MapHttpLoad.Failed && load.reason == MapHttpLoad.Reason.CONNECTION) {
            withTimeoutOrNull(wait) {
                tileNetworkPolicy.allowsInteractiveRequests.first { !it && !requestsAllowedNow() }
            }
        } else {
            delay(wait)
        }
    }

    private companion object {
        const val SERVER_QUICK_RETRIES = 3

        /** MapLibre Native caps its doubling at 2^31 seconds. */
        const val MAX_DOUBLINGS = 31

        /** MapLibre Native's `DEFAULT_RATE_LIMIT_TIMEOUT`. */
        val DEFAULT_RATE_LIMIT_WAIT = 5.seconds

        val CATCH_UP = 1.seconds

        fun doubling(times: Int): Duration = (1L shl times.coerceIn(0, MAX_DOUBLINGS)).seconds
    }
}
