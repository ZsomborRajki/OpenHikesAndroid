package app.openhikes.core.map

import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.data.ProEntitlementRepository
import app.openhikes.core.model.MapProviderKeys
import app.openhikes.core.model.MapStyle
import app.openhikes.core.model.MapStyleCatalog
import app.openhikes.core.model.ProEntitlement
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.network.TileNetworkPolicy
import java.io.IOException
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.maplibre.compose.resource.MapResourceKind

/**
 * Every request MapLibre makes of a server, fetched through the app's own client by
 * [MapHttpFetcher], so each identifies OpenHikes: the tiles, styles, TileJSON, sprites and glyphs of
 * OpenStreetMap, OpenFreeMap, Stadia Maps and Thunderforest. (The OpenHikes maps' own tiles and
 * glyphs never reach MapLibre's loader at all.) Tiles of a map whose tiles are kept go through
 * [KeptRasterTiles] instead, while it has something to keep or to answer from.
 *
 * Taking a request over from MapLibre's own loader, this does what that loader did:
 *
 * - one request for one request asked, with the cached copy's validators, and a copy MapLibre drew
 *   from its cache while still fresh answered *not modified* without the network;
 * - a status read as that loader reads it, so the map tells a refusal (401, 403: a failure that is
 *   not retried) from a rate limit (429, with when to ask again) and from a lost connection;
 * - while requests are not allowed (no connection, or Data Saver on a metered one) a request waits
 *   for them, as MapLibre's own did offline, and goes out once they are;
 * - a style, TileJSON, sprite or glyph request that failed for a lost connection, a server error or
 *   a rate limit is asked again after MapLibre's own back-off, for as long as MapLibre still wants
 *   it. A tile is asked once, as MapLibre's tile loader does.
 *
 * MapLibre stores every answer in its ambient cache, as it stored what its own loader fetched.
 *
 * OpenHikes Pro's gate holds here too: nothing is asked of a host that only keyed maps are drawn
 * from (Stadia Maps, Thunderforest) unless one of those maps passes [MapStyleCatalog.renderable]
 * for this hiker, so a build without the key, or a hiker without Pro, never asks it anything. Such a
 * request is still taken here and refused, since a request this declined would go out through
 * MapLibre's own loader.
 */
@Singleton
internal class MapHttpResources(
    private val fetcher: MapHttpFetcher,
    private val tileNetworkPolicy: TileNetworkPolicy,
    private val mapProviderKeys: MapProviderKeys,
    private val entitlement: () -> ProEntitlement
) {
    @Inject
    constructor(
        fetcher: MapHttpFetcher,
        tileNetworkPolicy: TileNetworkPolicy,
        mapProviderKeys: MapProviderKeys,
        proEntitlementRepository: ProEntitlementRepository,
        @ApplicationScope scope: CoroutineScope
    ) : this(
        fetcher = fetcher,
        tileNetworkPolicy = tileNetworkPolicy,
        mapProviderKeys = mapProviderKeys,
        entitlement = latestEntitlement(proEntitlementRepository, scope)
    )

    /** The hosts only keyed maps are drawn from, each with those maps. */
    private val keyedHosts: Map<String, List<MapStyle>> = MapStyleCatalog.all
        .filter { it.apiKeySlot != null }
        .mapNotNull { style -> style.urlTemplate?.let { templateHost(it) to style } }
        .groupBy(keySelector = { it.first }, valueTransform = { it.second })

    /** Every web address: a request this declined would go out as MapLibre's own. */
    fun accepts(url: String): Boolean = url.toHttpUrlOrNull() != null

    suspend fun load(request: MapHttpRequest): MapHttpLoad {
        val host = request.url.toHttpUrlOrNull()?.host
        val fresh = request.hasDrawnCopy && request.priorExpires?.let { it > fetcher.now() } == true
        return when {
            host == null -> MapHttpLoad.Failed(MapHttpLoad.Reason.OTHER, "Not a web address")
            fresh -> MapHttpLoad.NotModified(modified = request.priorModified, expires = request.priorExpires)
            else -> fetchUntilAnswered(request, host)
        }
    }

    private suspend fun fetchUntilAnswered(request: MapHttpRequest, host: String): MapHttpLoad {
        var failures = 0
        var load: MapHttpLoad
        do {
            // Asked again before every try: Pro can lapse while a request waits.
            if (!mayAsk(host)) {
                return MapHttpLoad.Failed(MapHttpLoad.Reason.OTHER, "A map this hiker may not draw now")
            }
            awaitRequestsAllowed()
            load = fetchOnce(request)
            failures++
            val wait = retryWait(request, load, failures)
            wait?.let { delay(it) }
        } while (wait != null)
        return load
    }

    private fun mayAsk(host: String): Boolean {
        val styles = keyedHosts[host] ?: return true
        return styles.any { MapStyleCatalog.renderable(it.id, mapProviderKeys, entitlement()).id == it.id }
    }

    private suspend fun awaitRequestsAllowed() {
        if (!tileNetworkPolicy.decide(TileNetworkPurpose.INTERACTIVE).isAllowed) {
            tileNetworkPolicy.allowsInteractiveRequests.first { it }
        }
    }

    private suspend fun fetchOnce(request: MapHttpRequest): MapHttpLoad {
        val response = try {
            fetcher.fetch(request, conditional = true)
        } catch (_: IOException) {
            return MapHttpLoad.Failed(MapHttpLoad.Reason.CONNECTION, "No connection")
        }
        return when (response.code) {
            MapHttpResponse.HTTP_OK, MapHttpResponse.HTTP_PARTIAL -> MapHttpLoad.Bytes(
                bytes = response.bytes ?: ByteArray(0),
                etag = response.etag,
                mustRevalidate = response.mustRevalidate,
                modified = response.modified,
                expires = response.expires
            )

            MapHttpResponse.HTTP_NO_CONTENT -> MapHttpLoad.NoContent(response.modified, response.expires)
            MapHttpResponse.HTTP_NOT_MODIFIED -> notModified(request, response)
            // A tile the server has none of is drawn empty, as MapLibre's own loader draws it.
            MapHttpResponse.HTTP_NOT_FOUND -> if (request.kind == MapResourceKind.Tile) {
                MapHttpLoad.NoContent(response.modified, response.expires)
            } else {
                MapHttpLoad.Failed(MapHttpLoad.Reason.NOT_FOUND, "Not found")
            }

            MapHttpResponse.HTTP_TOO_MANY_REQUESTS ->
                MapHttpLoad.Failed(MapHttpLoad.Reason.RATE_LIMIT, "Rate limited", response.retryAfter)

            in MapHttpResponse.HTTP_SERVER_ERRORS ->
                MapHttpLoad.Failed(MapHttpLoad.Reason.SERVER, "Server error ${response.code}")

            else -> MapHttpLoad.Failed(MapHttpLoad.Reason.OTHER, "HTTP ${response.code}")
        }
    }

    private fun notModified(request: MapHttpRequest, response: MapHttpResponse): MapHttpLoad {
        val modified = response.modified ?: request.priorModified
        val priorData = request.priorData
        // MapLibre gave the cached bytes back because it could not draw them; a bare "not modified"
        // would leave the map empty there, so they go back with the new expiry.
        return if (priorData != null) {
            MapHttpLoad.Bytes(
                bytes = priorData,
                etag = response.etag ?: request.priorEtag,
                mustRevalidate = response.mustRevalidate,
                modified = modified,
                expires = response.expires
            )
        } else {
            MapHttpLoad.NotModified(modified = modified, expires = response.expires)
        }
    }

    /**
     * How long to wait before asking again after [failures] failed tries, as MapLibre Native's
     * `errorRetryTimeout`, at most [MAX_RETRY_WAIT]; `null` when the answer stands.
     */
    private fun retryWait(request: MapHttpRequest, load: MapHttpLoad, failures: Int): Duration? {
        if (request.kind == MapResourceKind.Tile || load !is MapHttpLoad.Failed) return null
        val wait = when (load.reason) {
            MapHttpLoad.Reason.SERVER ->
                if (failures <= SERVER_QUICK_RETRIES) 1.seconds else backOff(failures - SERVER_QUICK_RETRIES)
            MapHttpLoad.Reason.CONNECTION -> backOff(failures - 1)
            MapHttpLoad.Reason.RATE_LIMIT ->
                load.retryAfter?.let { (it - fetcher.now()).coerceAtLeast(Duration.ZERO) } ?: DEFAULT_RATE_LIMIT_WAIT
            MapHttpLoad.Reason.NOT_FOUND, MapHttpLoad.Reason.OTHER -> null
        }
        return wait?.coerceAtMost(MAX_RETRY_WAIT)
    }

    private companion object {
        const val SERVER_QUICK_RETRIES = 3
        const val MAX_BACK_OFF_SHIFT = 6
        val DEFAULT_RATE_LIMIT_WAIT = 5.seconds
        val MAX_RETRY_WAIT = 1.minutes

        fun backOff(shift: Int): Duration = (1L shl shift.coerceIn(0, MAX_BACK_OFF_SHIFT)).seconds

        /** The host of a catalog URL template, which holds `{z}`-style placeholders a URL parser refuses. */
        fun templateHost(template: String): String =
            template.substringAfter("://").substringBefore('/').substringBefore('?').lowercase(Locale.ROOT)
    }
}
