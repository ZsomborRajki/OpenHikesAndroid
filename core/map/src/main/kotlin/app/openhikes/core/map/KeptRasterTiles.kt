package app.openhikes.core.map

import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.OpenHikesClock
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
import app.openhikes.core.network.TileOkHttpClient
import java.io.IOException
import java.time.Instant as JavaInstant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext
import okhttp3.CacheControl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/** One raster tile MapLibre asks for, with what its cache already knows about it. */
internal class RasterTileRequest(
    val url: String,
    val priorEtag: String? = null,
    val priorModified: Instant? = null,
    val priorExpires: Instant? = null,
    val priorData: ByteArray? = null
) {
    /** MapLibre drew the tile from its cache already and only asks whether it changed. */
    val hasDrawnCopy: Boolean
        get() = priorData == null && (priorEtag != null || priorModified != null || priorExpires != null)
}

/** What [KeptRasterTiles] answers MapLibre, mirroring its resource results. */
internal sealed interface RasterTileLoad {
    class Bytes(
        val bytes: ByteArray,
        val etag: String? = null,
        val mustRevalidate: Boolean = false,
        val modified: Instant? = null,
        val expires: Instant? = null
    ) : RasterTileLoad

    class NotModified(val modified: Instant? = null, val expires: Instant? = null) : RasterTileLoad

    class Failed(val reason: Reason, val message: String, val retryAfter: Instant? = null) : RasterTileLoad

    enum class Reason { NOT_FOUND, SERVER, CONNECTION, RATE_LIMIT, OTHER }
}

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
 * while tiles of that map are kept. It then does what MapLibre's own loader would, one request for
 * one request asked, honoring the cache's expiry and revalidating with its validators, and on top:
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
 *   draws on a launch with no signal.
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
    private val httpClient: OkHttpClient,
    private val tileNetworkPolicy: TileNetworkPolicy,
    private val mapProviderKeys: MapProviderKeys,
    private val clock: OpenHikesClock,
    private val ioDispatcher: CoroutineDispatcher,
    private val entitlement: () -> ProEntitlement
) {
    @Inject
    constructor(
        keeper: BrowsedTileKeeper,
        @TileOkHttpClient httpClient: OkHttpClient,
        tileNetworkPolicy: TileNetworkPolicy,
        mapProviderKeys: MapProviderKeys,
        clock: OpenHikesClock,
        @IoDispatcher ioDispatcher: CoroutineDispatcher,
        proEntitlementRepository: ProEntitlementRepository,
        @ApplicationScope scope: CoroutineScope
    ) : this(
        keeper = KeptRasterTileKeeper.of(keeper),
        httpClient = httpClient,
        tileNetworkPolicy = tileNetworkPolicy,
        mapProviderKeys = mapProviderKeys,
        clock = clock,
        ioDispatcher = ioDispatcher,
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

    private fun mayDraw(style: MapStyle): Boolean =
        MapStyleCatalog.renderable(style.id, mapProviderKeys, entitlement()).id == style.id

    fun accepts(url: String): Boolean {
        val match = drawableMatch(url) ?: return false
        return keeper.isSwitchOn() || keeper.holds(match.key.source)
    }

    suspend fun load(request: RasterTileRequest): RasterTileLoad {
        val match = drawableMatch(request.url)
            ?: return RasterTileLoad.Failed(RasterTileLoad.Reason.OTHER, "Not a raster tile this map may keep now")
        val key = match.key
        val hikeId = keeper.claimingHike(key)
        return when {
            !tileNetworkPolicy.decide(TileNetworkPurpose.INTERACTIVE).isAllowed -> answerOffline(request, match, hikeId)
            request.hasDrawnCopy && request.priorExpires?.let { it > now() } == true -> {
                hikeId?.let { claimIfKept(it, key) }
                RasterTileLoad.NotModified(modified = request.priorModified, expires = request.priorExpires)
            }

            else -> fetch(request, match, hikeId)
        }
    }

    private suspend fun answerOffline(request: RasterTileRequest, match: RasterMatch, hikeId: HikeId?): RasterTileLoad {
        if (request.hasDrawnCopy) {
            hikeId?.let { claimIfKept(it, match.key) }
            return RasterTileLoad.NotModified(modified = request.priorModified, expires = request.priorExpires)
        }
        val kept = keeper.read(match.key)
        return when {
            kept != null -> RasterTileLoad.Bytes(kept)
            request.priorData != null -> RasterTileLoad.Bytes(
                bytes = request.priorData,
                etag = request.priorEtag,
                mustRevalidate = true,
                modified = request.priorModified,
                expires = request.priorExpires
            )

            else -> RasterTileLoad.Failed(RasterTileLoad.Reason.CONNECTION, "No connection and no kept tile")
        }
    }

    private suspend fun fetch(request: RasterTileRequest, match: RasterMatch, hikeId: HikeId?): RasterTileLoad {
        // A tile to keep that no hike keeps yet is asked for whole: a bare "not modified" would
        // leave nothing to keep. Still the one request MapLibre made.
        val needsBytes = hikeId != null && request.priorData == null && !keeper.isKept(match.key)
        val response = try {
            withContext(ioDispatcher) { execute(request, conditional = !needsBytes) }
        } catch (_: IOException) {
            return answerOffline(request, match, hikeId)
        }
        return when (response.code) {
            HTTP_OK -> fresh(response, match, hikeId)

            HTTP_NOT_MODIFIED -> notModified(request, response, match, hikeId)
            HTTP_NO_CONTENT, HTTP_NOT_FOUND -> RasterTileLoad.Failed(RasterTileLoad.Reason.NOT_FOUND, "No tile here")
            HTTP_TOO_MANY_REQUESTS -> RasterTileLoad.Failed(
                reason = RasterTileLoad.Reason.RATE_LIMIT,
                message = "Rate limited",
                retryAfter = response.retryAfterSeconds?.let { now() + it.seconds }
            )

            in HTTP_SERVER_ERRORS -> keeper.read(match.key)?.let { RasterTileLoad.Bytes(it) }
                ?: RasterTileLoad.Failed(RasterTileLoad.Reason.SERVER, "Server error ${response.code}")

            else -> RasterTileLoad.Failed(RasterTileLoad.Reason.OTHER, "HTTP ${response.code}")
        }
    }

    /** A 200: the map gets its tile, and keeping its bytes is queued after. */
    private fun fresh(response: FetchedTile, match: RasterMatch, hikeId: HikeId?): RasterTileLoad {
        val bytes = response.bytes?.takeIf { it.isNotEmpty() }
            ?: return RasterTileLoad.Failed(RasterTileLoad.Reason.OTHER, "Empty tile")
        keeper.offerFreshCopy(match.key, bytes)
        hikeId?.let { keeper.offerKeep(it, match.key, bytes) }
        return RasterTileLoad.Bytes(
            bytes = bytes,
            etag = response.etag,
            mustRevalidate = response.mustRevalidate,
            modified = response.modified,
            expires = response.expires
        )
    }

    private fun notModified(
        request: RasterTileRequest,
        response: FetchedTile,
        match: RasterMatch,
        hikeId: HikeId?
    ): RasterTileLoad {
        val priorData = request.priorData
        if (hikeId != null) {
            if (priorData != null) keeper.offerKeep(hikeId, match.key, priorData) else claimIfKept(hikeId, match.key)
        }
        val modified = response.modified ?: request.priorModified
        // MapLibre gave the cached bytes back because it could not draw them; a bare "not modified"
        // would leave the tile empty, so they go back with the new expiry.
        return if (priorData != null) {
            RasterTileLoad.Bytes(
                bytes = priorData,
                etag = response.etag ?: request.priorEtag,
                mustRevalidate = response.mustRevalidate,
                modified = modified,
                expires = response.expires
            )
        } else {
            RasterTileLoad.NotModified(modified = modified, expires = response.expires)
        }
    }

    /** A tile another hike keeps already is claimed for [hikeId] too, which needs no bytes. */
    private fun claimIfKept(hikeId: HikeId, key: KeptTileKey) {
        if (keeper.isKept(key)) keeper.offerKeep(hikeId, key, bytes = null)
    }

    private fun execute(request: RasterTileRequest, conditional: Boolean): FetchedTile {
        val builder = Request.Builder().url(request.url)
        if (conditional) {
            request.priorEtag?.let { builder.header("If-None-Match", it) }
            request.priorModified?.let { builder.header("If-Modified-Since", httpDate(it)) }
        }
        return httpClient.newCall(builder.build()).execute().use { response -> FetchedTile.of(response, now()) }
    }

    private fun now(): Instant = Instant.fromEpochMilliseconds(clock.nowEpochMillis())

    private class FetchedTile(
        val code: Int,
        val bytes: ByteArray?,
        val etag: String?,
        val mustRevalidate: Boolean,
        val modified: Instant?,
        val expires: Instant?,
        val retryAfterSeconds: Long?
    ) {
        companion object {
            fun of(response: Response, now: Instant): FetchedTile {
                val cacheControl = CacheControl.parse(response.headers)
                val maxAge = cacheControl.maxAgeSeconds.takeIf { it >= 0 }
                val expires = maxAge?.let { now + it.seconds }
                    ?: response.headers.getDate("Expires")?.let { Instant.fromEpochMilliseconds(it.time) }
                return FetchedTile(
                    code = response.code,
                    bytes = if (response.code == HTTP_OK) response.body.bytes() else null,
                    etag = response.header("ETag"),
                    mustRevalidate = cacheControl.mustRevalidate || cacheControl.noCache,
                    modified = response.headers.getDate("Last-Modified")?.let {
                        Instant.fromEpochMilliseconds(it.time)
                    },
                    expires = expires,
                    retryAfterSeconds = response.header("Retry-After")?.trim()?.toLongOrNull()
                )
            }
        }
    }

    private companion object {
        const val HTTP_OK = 200
        const val HTTP_NO_CONTENT = 204
        const val HTTP_NOT_MODIFIED = 304
        const val HTTP_NOT_FOUND = 404
        const val HTTP_TOO_MANY_REQUESTS = 429
        val HTTP_SERVER_ERRORS = 500..599

        fun httpDate(instant: Instant): String = DateTimeFormatter.RFC_1123_DATE_TIME.format(
            JavaInstant.ofEpochMilli(instant.toEpochMilliseconds()).atZone(ZoneOffset.UTC)
        )
    }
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
private fun latestEntitlement(repository: ProEntitlementRepository, scope: CoroutineScope): () -> ProEntitlement {
    val latest = repository.entitlement.stateIn(scope, SharingStarted.Eagerly, ProEntitlement.NOT_ENTITLED)
    return { latest.value }
}
