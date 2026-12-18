package app.openhikes.core.map

import android.content.Context
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.data.KeepTileOutcome
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.KeptTileKey
import app.openhikes.core.model.KeptTileSource
import app.openhikes.core.model.MapProviderKeys
import app.openhikes.core.model.MapStyleCatalog
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.network.TileNetworkPolicy
import app.openhikes.core.network.TileOkHttpClient
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.time.Instant as JavaInstant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.zip.DataFormatException
import java.util.zip.Inflater
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.coroutines.CoroutineDispatcher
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

/** Reads a tile MapLibre's own cache holds, for keeping a tile it drew without asking the network. */
internal fun interface AmbientTileLookup {
    fun read(urlTemplate: String, z: Int, x: Int, y: Int): ByteArray?
}

/**
 * *Auto-Save Tiles* for the raster maps whose terms allow it (see [KeptTileSource]): Stadia
 * Outdoors, Stamen Terrain and Thunderforest Outdoors, with a developer key.
 *
 * MapLibre loads a raster tile from its ambient cache first and asks the network only for what that
 * cache cannot serve. A request handler sees only those network requests, so this one takes them
 * over for the keeping maps, and only while there is something to do: while the switch is on, or
 * while tiles of that map are kept. It then does what MapLibre's own loader would, one request for
 * one request asked, honoring the cache's expiry and revalidating with its validators, and on top:
 *
 * - a tile fetched while it lies near the selected hike is kept for it;
 * - a tile MapLibre drew from its fresh cache, which it asks about without needing an answer, is
 *   answered *not modified* without the network, as its own loader would, and kept from that cache
 *   when it is near the hike and not kept yet;
 * - with no connection, or when the request fails, a kept tile answers it. This is how a kept map
 *   draws on a launch with no signal.
 *
 * It never asks for a tile MapLibre did not ask for. Everything runs on MapLibre's loader thread
 * pool, never on its render thread.
 */
@Singleton
internal class KeptRasterTiles(
    private val keeper: KeptRasterTileKeeper,
    private val httpClient: OkHttpClient,
    private val tileNetworkPolicy: TileNetworkPolicy,
    private val mapProviderKeys: MapProviderKeys,
    private val ambientCache: AmbientTileLookup,
    private val clock: OpenHikesClock,
    private val ioDispatcher: CoroutineDispatcher
) {
    @Inject
    constructor(
        keeper: BrowsedTileKeeper,
        @TileOkHttpClient httpClient: OkHttpClient,
        tileNetworkPolicy: TileNetworkPolicy,
        mapProviderKeys: MapProviderKeys,
        @ApplicationContext context: Context,
        clock: OpenHikesClock,
        @IoDispatcher ioDispatcher: CoroutineDispatcher
    ) : this(
        keeper = KeptRasterTileKeeper.of(keeper),
        httpClient = httpClient,
        tileNetworkPolicy = tileNetworkPolicy,
        mapProviderKeys = mapProviderKeys,
        ambientCache = MapLibreAmbientTileLookup(mapLibreCacheFile(context)),
        clock = clock,
        ioDispatcher = ioDispatcher
    )

    private val templates: List<RasterTemplate> by lazy {
        KeptTileSource.entries.mapNotNull { source ->
            val style = MapStyleCatalog.all.firstOrNull { it.id == source.rasterStyleId } ?: return@mapNotNull null
            val template = style.resolvedUrl(mapProviderKeys)?.takeIf { style.keepsBrowsedTiles }
            template?.let { RasterTemplate.of(source, it) }
        }
    }

    fun accepts(url: String): Boolean {
        val match = templates.firstNotNullOfOrNull { it.match(url) } ?: return false
        return keeper.isSwitchOn() || keeper.holds(match.key.source)
    }

    suspend fun load(request: RasterTileRequest): RasterTileLoad {
        val match = templates.firstNotNullOfOrNull { it.match(request.url) }
            ?: return RasterTileLoad.Failed(RasterTileLoad.Reason.OTHER, "Not a raster tile this map keeps")
        val key = match.key
        val hikeId = keeper.claimingHike(key)
        return when {
            !tileNetworkPolicy.decide(TileNetworkPurpose.INTERACTIVE).isAllowed -> answerOffline(request, match, hikeId)
            request.hasDrawnCopy && request.priorExpires?.let { it > now() } == true -> {
                hikeId?.let { keepFromCache(it, match) }
                RasterTileLoad.NotModified(modified = request.priorModified, expires = request.priorExpires)
            }

            else -> fetch(request, match, hikeId)
        }
    }

    private suspend fun answerOffline(request: RasterTileRequest, match: RasterMatch, hikeId: HikeId?): RasterTileLoad {
        if (request.hasDrawnCopy) {
            hikeId?.let { keepFromCache(it, match) }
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
        val response = try {
            withContext(ioDispatcher) { execute(request) }
        } catch (_: IOException) {
            return answerOffline(request, match, hikeId)
        }
        return when (response.code) {
            HTTP_OK -> {
                response.bytes?.takeIf { it.isNotEmpty() }?.let { bytes ->
                    hikeId?.let { keeper.keep(it, match.key, bytes, replacesStoredBytes = true) }
                    RasterTileLoad.Bytes(
                        bytes = bytes,
                        etag = response.etag,
                        mustRevalidate = response.mustRevalidate,
                        modified = response.modified,
                        expires = response.expires
                    )
                } ?: RasterTileLoad.Failed(RasterTileLoad.Reason.OTHER, "Empty tile")
            }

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

    private suspend fun notModified(
        request: RasterTileRequest,
        response: FetchedTile,
        match: RasterMatch,
        hikeId: HikeId?
    ): RasterTileLoad {
        val priorData = request.priorData
        if (hikeId != null) {
            if (priorData != null) keeper.keep(hikeId, match.key, priorData) else keepFromCache(hikeId, match)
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

    /** Keeps a tile MapLibre drew from its own cache, reading the bytes from that cache. */
    private suspend fun keepFromCache(hikeId: HikeId, match: RasterMatch) {
        if (keeper.keep(hikeId, match.key, bytes = null) != KeepTileOutcome.NEEDS_BYTES) return
        val cached = withContext(ioDispatcher) {
            ambientCache.read(match.template, match.key.z, match.key.x, match.key.y)
        } ?: return
        keeper.keep(hikeId, match.key, cached)
    }

    private fun execute(request: RasterTileRequest): FetchedTile {
        val builder = Request.Builder().url(request.url)
        request.priorEtag?.let { builder.header("If-None-Match", it) }
        request.priorModified?.let { builder.header("If-Modified-Since", httpDate(it)) }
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

/** What [KeptRasterTiles] needs of [BrowsedTileKeeper], so its tests can stand in a fake. */
internal interface KeptRasterTileKeeper {
    fun isSwitchOn(): Boolean

    fun holds(source: KeptTileSource): Boolean

    fun claimingHike(key: KeptTileKey): HikeId?

    suspend fun keep(
        hikeId: HikeId,
        key: KeptTileKey,
        bytes: ByteArray?,
        replacesStoredBytes: Boolean = false
    ): KeepTileOutcome

    suspend fun read(key: KeptTileKey): ByteArray?

    companion object {
        fun of(keeper: BrowsedTileKeeper): KeptRasterTileKeeper = object : KeptRasterTileKeeper {
            override fun isSwitchOn(): Boolean = keeper.isSwitchOn.value

            override fun holds(source: KeptTileSource): Boolean = keeper.holds(source)

            override fun claimingHike(key: KeptTileKey): HikeId? = keeper.claimingHike(key)

            override suspend fun keep(
                hikeId: HikeId,
                key: KeptTileKey,
                bytes: ByteArray?,
                replacesStoredBytes: Boolean
            ) = keeper.keepNow(hikeId, key, bytes, replacesStoredBytes)

            override suspend fun read(key: KeptTileKey): ByteArray? = keeper.read(key)
        }
    }
}

/** A keeping map's tile URL, with the developer key in it, and the tile a URL names. */
internal class RasterTemplate private constructor(
    private val source: KeptTileSource,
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
        return key?.let { RasterMatch(key = it, template = template) }
    }

    companion object {
        private val PLACEHOLDERS = listOf("{z}", "{x}", "{y}")

        /** Only templates naming `{z}`, `{x}` and `{y}` once each and in that order, as every keeping map's does. */
        fun of(source: KeptTileSource, template: String): RasterTemplate? {
            val parts = template.split("{z}", "{x}", "{y}")
            val positions = PLACEHOLDERS.map(template::indexOf)
            val isTileTemplate = parts.size == PLACEHOLDERS.size + 1 && positions == positions.sorted()
            val pattern = parts.joinToString(separator = "(\\d+)") { Regex.escape(it) }
            return if (isTileTemplate) RasterTemplate(source, template, Regex(pattern)) else null
        }
    }
}

internal class RasterMatch(val key: KeptTileKey, val template: String)

/**
 * Reads a tile from MapLibre's ambient cache database, read-only and beside MapLibre's own
 * connection. A database busy with a write, or a tile it no longer holds, reads as `null`: the tile
 * is then kept the next time MapLibre fetches it.
 */
internal class MapLibreAmbientTileLookup(private val databaseFile: File) : AmbientTileLookup {
    override fun read(urlTemplate: String, z: Int, x: Int, y: Int): ByteArray? = if (databaseFile.isFile) {
        readFromDatabase(urlTemplate, z, x, y)
    } else {
        null
    }

    private fun readFromDatabase(urlTemplate: String, z: Int, x: Int, y: Int): ByteArray? = try {
        // A handler that does nothing: the platform's default deletes a database it finds corrupt,
        // and this one is MapLibre's, read mid-write at worst.
        SQLiteDatabase.openDatabase(
            databaseFile.path,
            null,
            SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
            DatabaseErrorHandler { }
        ).use { database -> readTile(database, arrayOf(urlTemplate, "$z", "$x", "$y")) }
    } catch (_: SQLiteException) {
        null
    } catch (_: DataFormatException) {
        null
    }

    private fun readTile(database: SQLiteDatabase, arguments: Array<String>): ByteArray? =
        database.rawQuery(TILE_QUERY, arguments).use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) {
                val data = cursor.getBlob(0)
                if (cursor.getInt(1) != 0) inflate(data) else data
            } else {
                null
            }
        }

    private fun inflate(data: ByteArray): ByteArray {
        val inflater = Inflater()
        try {
            inflater.setInput(data)
            val out = ByteArrayOutputStream(data.size * 2)
            val buffer = ByteArray(BUFFER_BYTES)
            while (!inflater.finished()) {
                val count = inflater.inflate(buffer)
                if (count == 0 && (inflater.needsInput() || inflater.needsDictionary())) {
                    throw DataFormatException("Truncated tile")
                }
                out.write(buffer, 0, count)
            }
            return out.toByteArray()
        } finally {
            inflater.end()
        }
    }

    private companion object {
        const val BUFFER_BYTES = 16 * 1_024
        const val TILE_QUERY =
            "SELECT data, compressed FROM tiles WHERE url_template = ? AND z = ? AND x = ? AND y = ? " +
                "ORDER BY pixel_ratio DESC LIMIT 1"
    }
}
