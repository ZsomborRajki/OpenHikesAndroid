package app.openhikes.core.map

import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.data.ProEntitlementRepository
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.KeptTileKey
import app.openhikes.core.model.KeptTileSource
import app.openhikes.core.model.MapProviderKeys
import app.openhikes.core.model.MapStyle
import app.openhikes.core.model.MapStyleCatalog
import app.openhikes.core.model.ProEntitlement
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.network.TileNetworkPolicy
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn

/**
 * *Auto-Save Tiles* for the raster maps whose terms allow it (see [KeptTileSource]): Stadia
 * Outdoors, Stamen Terrain and Thunderforest Outdoors, all OpenHikes Pro styles, in a build with
 * their keys.
 *
 * A style's tiles are handled here only while [MapStyleCatalog.renderable] lets that style draw for
 * this hiker. While OpenHikes Pro is locked (lapsed, or never bought) its kept tiles answer nothing
 * and nothing new is kept; they stay on the device and in the Storage amount, and answer again once
 * Pro is back. A style's kept tiles answer only its own tile URLs, never another style's.
 *
 * MapLibre loads a raster tile from its ambient cache first and asks the network only for what that
 * cache cannot serve. A request handler sees only those network requests, so this one takes them
 * over for the keeping maps, and only while there is something to do: while the switch is on, or
 * while tiles of that map are kept; otherwise [MapHttpResources] fetches them. It then does what
 * MapLibre's own loader would, one request for one request asked, honoring the cache's expiry and
 * revalidating with its validators, and on top:
 *
 * - a tile fetched while it lies near the selected hike is kept for it;
 * - a fresh copy fetched of a tile any hike keeps replaces the kept one, whatever is selected and
 *   whether or not the switch is on: Thunderforest allows keeping a tile only until a fresh one is
 *   downloaded;
 * - a tile MapLibre drew from its fresh cache, which it asks about without needing an answer, is
 *   answered *not modified* without the network, as its own loader would;
 * - a tile near the hike that is not kept yet is revalidated without validators, so the one request
 *   MapLibre makes brings its bytes back to keep rather than a bare *not modified*;
 * - with no connection, or when the request fails, a kept tile answers it. This is how a kept map
 *   draws on a launch with no signal;
 * - a server's `no-cache` counts as `must-revalidate`, so such a tile is not drawn from MapLibre's
 *   cache offline past its expiry (MapLibre's own loader reads only `must-revalidate`).
 *
 * So a kept tile, which carries no date, is drawn only when the network cannot answer, and then
 * however old it is: what Stadia's offline guide allows ("may serve a stale tile if the user's
 * device is offline") and Thunderforest's terms too ("retain tiles beyond the HTTP Expiry date,
 * until fresh tiles are downloaded"); see their [MapStyleCatalog] entries.
 *
 * MapLibre's own cache is never read: it is MapLibre's database, written by its own copy of SQLite,
 * and a second reader in the process could see a page mid-write. So a tile MapLibre draws from that
 * cache while it is still fresh is kept only once MapLibre asks for it again, when its copy expires.
 *
 * Keeping never holds MapLibre up: the tile is answered first, and what is to be kept is queued to
 * [BrowsedTileKeeper]'s worker. It never asks for a tile MapLibre did not ask for. Everything runs
 * on MapLibre's loader thread pool, never on its render thread.
 */
@Singleton
internal class KeptRasterTiles(
    private val keeper: KeptRasterTileKeeper,
    private val fetcher: MapHttpFetcher,
    private val tileNetworkPolicy: TileNetworkPolicy,
    private val mapProviderKeys: MapProviderKeys,
    private val entitlement: () -> ProEntitlement
) {
    @Inject
    constructor(
        keeper: BrowsedTileKeeper,
        fetcher: MapHttpFetcher,
        tileNetworkPolicy: TileNetworkPolicy,
        mapProviderKeys: MapProviderKeys,
        proEntitlementRepository: ProEntitlementRepository,
        @ApplicationScope scope: CoroutineScope
    ) : this(
        keeper = KeptRasterTileKeeper.of(keeper),
        fetcher = fetcher,
        tileNetworkPolicy = tileNetworkPolicy,
        mapProviderKeys = mapProviderKeys,
        entitlement = latestEntitlement(proEntitlementRepository, scope)
    )

    private val templates: List<RasterTemplate> by lazy {
        KeptTileSource.entries.mapNotNull { source ->
            val style = MapStyleCatalog.all.firstOrNull { it.id == source.rasterStyleId } ?: return@mapNotNull null
            val template = style.resolvedUrl(mapProviderKeys)?.takeIf { style.keepsBrowsedTiles }
            template?.let { RasterTemplate.of(source, style, it) }
        }
    }

    /** The template [url] matches, while its style may draw for this hiker; else `null`. */
    private fun drawableMatch(url: String): RasterMatch? = templates
        .firstNotNullOfOrNull { it.match(url) }
        ?.takeIf { mayDraw(it.style) }

    private fun requestsAllowed(): Boolean = tileNetworkPolicy.decide(TileNetworkPurpose.INTERACTIVE).isAllowed

    private fun mayDraw(style: MapStyle): Boolean =
        MapStyleCatalog.renderable(style.id, mapProviderKeys, entitlement()).id == style.id

    fun accepts(url: String): Boolean {
        val match = drawableMatch(url) ?: return false
        return keeper.isSwitchOn() || keeper.holds(match.key.source)
    }

    suspend fun load(request: MapHttpRequest): MapHttpLoad {
        val match = drawableMatch(request.url)
            ?: return MapHttpLoad.Failed(MapHttpLoad.Reason.OTHER, "Not a raster tile this map may keep now")
        val key = match.key
        val hikeId = keeper.claimingHike(key)
        return when {
            !requestsAllowed() -> answerOffline(request, match, hikeId)
            request.hasDrawnCopy && request.priorExpires?.let { it > now() } == true -> {
                hikeId?.let { claimIfKept(it, key) }
                MapHttpLoad.NotModified(modified = request.priorModified, expires = request.priorExpires)
            }

            else -> fetch(request, match, hikeId)
        }
    }

    private suspend fun answerOffline(request: MapHttpRequest, match: RasterMatch, hikeId: HikeId?): MapHttpLoad {
        if (request.hasDrawnCopy) {
            hikeId?.let { claimIfKept(it, match.key) }
            return MapHttpLoad.NotModified(modified = request.priorModified, expires = request.priorExpires)
        }
        val kept = keeper.read(match.key)
        return when {
            kept != null -> MapHttpLoad.Bytes(kept)
            request.priorData != null -> MapHttpLoad.Bytes(
                bytes = request.priorData,
                etag = request.priorEtag,
                mustRevalidate = true,
                modified = request.priorModified,
                expires = request.priorExpires
            )

            else -> MapHttpLoad.Failed(MapHttpLoad.Reason.CONNECTION, "No connection and no kept tile")
        }
    }

    private suspend fun fetch(request: MapHttpRequest, match: RasterMatch, hikeId: HikeId?): MapHttpLoad {
        // A tile to keep that no hike keeps yet is asked for whole: a bare "not modified" would
        // leave nothing to keep. Still the one request MapLibre made.
        val needsBytes = hikeId != null && request.priorData == null && !keeper.isKept(match.key)
        val response = try {
            // Asked again once the request has its slot, immediately before it goes out: Pro can
            // lapse, and Data Saver come on, while it waits behind others.
            fetcher.fetch(request, conditional = !needsBytes) { mayDraw(match.style) && requestsAllowed() }
        } catch (_: IOException) {
            null
        }
        return when {
            response != null -> answer(request, response, match, hikeId)
            mayDraw(match.style) -> answerOffline(request, match, hikeId)
            else -> MapHttpLoad.Failed(MapHttpLoad.Reason.OTHER, "Not a raster tile this map may keep now")
        }
    }

    private suspend fun answer(
        request: MapHttpRequest,
        response: MapHttpResponse,
        match: RasterMatch,
        hikeId: HikeId?
    ): MapHttpLoad = when (response.code) {
        MapHttpResponse.HTTP_OK -> fresh(response, match, hikeId)

        MapHttpResponse.HTTP_NOT_MODIFIED -> notModified(request, response, match, hikeId)
        MapHttpResponse.HTTP_NO_CONTENT, MapHttpResponse.HTTP_NOT_FOUND ->
            MapHttpLoad.Failed(MapHttpLoad.Reason.NOT_FOUND, "No tile here")
        MapHttpResponse.HTTP_TOO_MANY_REQUESTS ->
            MapHttpLoad.Failed(MapHttpLoad.Reason.RATE_LIMIT, "Rate limited", response.retryAfter)

        in MapHttpResponse.HTTP_SERVER_ERRORS -> keeper.read(match.key)?.let { MapHttpLoad.Bytes(it) }
            ?: MapHttpLoad.Failed(MapHttpLoad.Reason.SERVER, "Server error ${response.code}")

        else -> MapHttpLoad.Failed(MapHttpLoad.Reason.OTHER, "HTTP ${response.code}")
    }

    /** A 200: the map gets its tile, and keeping its bytes is queued after. */
    private fun fresh(response: MapHttpResponse, match: RasterMatch, hikeId: HikeId?): MapHttpLoad {
        val bytes = response.bytes?.takeIf { it.isNotEmpty() }
            ?: return MapHttpLoad.Failed(MapHttpLoad.Reason.OTHER, "Empty tile")
        keeper.offerFreshCopy(match.key, bytes)
        hikeId?.let { keeper.offerKeep(it, match.key, bytes) }
        return MapHttpLoad.Bytes(
            bytes = bytes,
            etag = response.etag,
            mustRevalidate = response.mustRevalidate || response.noCache,
            modified = response.modified,
            expires = response.expires
        )
    }

    private fun notModified(
        request: MapHttpRequest,
        response: MapHttpResponse,
        match: RasterMatch,
        hikeId: HikeId?
    ): MapHttpLoad {
        val priorData = request.priorData
        if (hikeId != null) {
            if (priorData != null) keeper.offerKeep(hikeId, match.key, priorData) else claimIfKept(hikeId, match.key)
        }
        val modified = response.modified ?: request.priorModified
        // MapLibre gave the cached bytes back because it could not draw them; a bare "not modified"
        // would leave the tile empty, so they go back with the new expiry.
        return if (priorData != null) {
            MapHttpLoad.Bytes(
                bytes = priorData,
                etag = response.etag ?: request.priorEtag,
                mustRevalidate = response.mustRevalidate || response.noCache,
                modified = modified,
                expires = response.expires
            )
        } else {
            MapHttpLoad.NotModified(modified = modified, expires = response.expires)
        }
    }

    /** A tile another hike keeps already is claimed for [hikeId] too, which needs no bytes. */
    private fun claimIfKept(hikeId: HikeId, key: KeptTileKey) {
        if (keeper.isKept(key)) keeper.offerKeep(hikeId, key, bytes = null)
    }

    private fun now(): Instant = fetcher.now()
}

/**
 * What [KeptRasterTiles] needs of [BrowsedTileKeeper], so its tests can stand in a fake. Every call
 * but [read] answers at once: keeping is queued, never waited on.
 */
internal interface KeptRasterTileKeeper {
    fun isSwitchOn(): Boolean

    fun holds(source: KeptTileSource): Boolean

    fun claimingHike(key: KeptTileKey): HikeId?

    fun isKept(key: KeptTileKey): Boolean

    fun offerKeep(hikeId: HikeId, key: KeptTileKey, bytes: ByteArray?)

    fun offerFreshCopy(key: KeptTileKey, bytes: ByteArray)

    suspend fun read(key: KeptTileKey): ByteArray?

    companion object {
        fun of(keeper: BrowsedTileKeeper): KeptRasterTileKeeper = object : KeptRasterTileKeeper {
            override fun isSwitchOn(): Boolean = keeper.isSwitchOn.value

            override fun holds(source: KeptTileSource): Boolean = keeper.holds(source)

            override fun claimingHike(key: KeptTileKey): HikeId? = keeper.claimingHike(key)

            override fun isKept(key: KeptTileKey): Boolean = keeper.isKept(key)

            override fun offerKeep(hikeId: HikeId, key: KeptTileKey, bytes: ByteArray?) =
                keeper.offerKeep(hikeId, key, bytes)

            override fun offerFreshCopy(key: KeptTileKey, bytes: ByteArray) = keeper.offerFreshCopy(key, bytes)

            override suspend fun read(key: KeptTileKey): ByteArray? = keeper.read(key)
        }
    }
}

/** A keeping map's tile URL, with the developer key in it, and the tile a URL names. */
internal class RasterTemplate private constructor(
    private val source: KeptTileSource,
    val style: MapStyle,
    val template: String,
    private val pattern: Regex
) {
    fun match(url: String): RasterMatch? {
        val numbers = pattern.matchEntire(url)?.groupValues?.drop(1)?.mapNotNull(String::toIntOrNull).orEmpty()
        val key = if (numbers.size == PLACEHOLDERS.size) {
            KeptTileKey(source, z = numbers[0], x = numbers[1], y = numbers[2]).takeIf { it.isValid }
        } else {
            null
        }
        return key?.let { RasterMatch(key = it, template = template, style = style) }
    }

    companion object {
        private val PLACEHOLDERS = listOf("{z}", "{x}", "{y}")

        /** Only templates naming `{z}`, `{x}` and `{y}` once each and in that order, as every keeping map's does. */
        fun of(source: KeptTileSource, style: MapStyle, template: String): RasterTemplate? {
            val parts = template.split("{z}", "{x}", "{y}")
            val positions = PLACEHOLDERS.map(template::indexOf)
            val isTileTemplate = parts.size == PLACEHOLDERS.size + 1 && positions == positions.sorted()
            val pattern = parts.joinToString(separator = "(\\d+)") { Regex.escape(it) }
            return if (isTileTemplate) RasterTemplate(source, style, template, Regex(pattern)) else null
        }
    }
}

internal class RasterMatch(val key: KeptTileKey, val template: String, val style: MapStyle)

/**
 * The hiker's entitlement as last heard, read on MapLibre's resource threads. Locked until the
 * remembered answer is read, as the map itself is.
 */
internal fun latestEntitlement(repository: ProEntitlementRepository, scope: CoroutineScope): () -> ProEntitlement {
    val latest = repository.entitlement.stateIn(scope, SharingStarted.Eagerly, ProEntitlement.NOT_ENTITLED)
    return { latest.value }
}
