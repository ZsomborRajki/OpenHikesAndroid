package app.openhikes.core.map

import android.content.Context
import app.openhikes.core.model.AppBuildInfo
import app.openhikes.core.network.OpenHikesUserAgent
import dagger.hilt.android.qualifiers.ApplicationContext
import java.net.URI
import java.net.URISyntaxException
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.io.files.Path
import org.maplibre.compose.map.DefaultMapRuntime
import org.maplibre.compose.resource.MapRequestInterceptor
import org.maplibre.compose.resource.MapResourceError
import org.maplibre.compose.resource.MapResourceKind
import org.maplibre.compose.resource.MapResourceLoad
import org.maplibre.compose.resource.MapResourceLoadRequest
import org.maplibre.compose.resource.MapResourceProvider
import org.maplibre.compose.resource.MapResourceRequest
import org.maplibre.compose.util.ExperimentalMaplibreComposeApi

private val IDENTIFIED_TILE_HOSTS = setOf(
    "tile.openstreetmap.org",
    "tiles.openfreemap.org"
)

/**
 * Returns OpenHikes app-identification headers for live MapLibre tile/style requests targeting
 * OSMF and public community map hosts so requests never rely on SDK-default identification.
 */
internal fun openHikesMapRequestHeaders(url: String, userAgent: String): Map<String, String> {
    val host = try {
        URI(url).host?.lowercase(Locale.ROOT)
    } catch (_: URISyntaxException) {
        null
    }
    return if (host in IDENTIFIED_TILE_HOSTS) {
        mapOf(OpenHikesUserAgent.HEADER_NAME to userAgent)
    } else {
        emptyMap()
    }
}

/**
 * MapLibre takes one in-process [MapResourceProvider]: this one answers the terrain's
 * `openhikes-relief://` tiles from [relief], the OpenHikes styles' glyphs from [glyphs], and the
 * raster tiles of the maps *Auto-Save Tiles* keeps from [rasterTiles], while it has them to keep or
 * to answer from.
 */
internal class OpenHikesMapResourceProvider(
    private val relief: OpenHikesReliefResourceProvider,
    private val glyphs: OpenHikesGlyphResourceProvider,
    private val rasterTiles: KeptRasterTiles? = null
) : MapResourceProvider {
    override fun accepts(request: MapResourceRequest): Boolean =
        acceptsUrl(request.url) || (request.kind == MapResourceKind.Tile && rasterTiles?.accepts(request.url) == true)

    override suspend fun load(request: MapResourceLoadRequest): MapResourceLoad {
        val raster = rasterTiles
        return if (!acceptsUrl(request.url) && raster != null && request.kind == MapResourceKind.Tile) {
            raster.load(request.toRasterTileRequest()).toMapResourceLoad()
        } else {
            loadUrl(request.url)
        }
    }

    fun acceptsUrl(url: String): Boolean = relief.acceptsUrl(url) || OpenHikesGlyphs.accepts(url)

    suspend fun loadUrl(url: String): MapResourceLoad = when {
        relief.acceptsUrl(url) -> relief.loadUrl(url)
        OpenHikesGlyphs.accepts(url) -> glyphs.loadUrl(url)
        else -> MapResourceLoad.NoContent()
    }
}

/**
 * Configures MapLibre Compose's process-default runtime once before the first map instance is
 * created so live raster/style requests carry the OpenHikes `User-Agent`, `openhikes-relief://`
 * terrain tiles resolve in-process via [reliefResourceProvider], the OpenHikes styles' glyphs are
 * drawn on the phone by [glyphResourceProvider], and the ambient cache lives in the file
 * [MapLibreAmbientCache] measures for Settings.
 */
@Singleton
class MapRuntimeConfigurator @Inject internal constructor(
    @ApplicationContext private val context: Context,
    private val buildInfo: AppBuildInfo,
    private val reliefResourceProvider: OpenHikesReliefResourceProvider,
    private val glyphResourceProvider: OpenHikesGlyphResourceProvider,
    private val keptRasterTiles: KeptRasterTiles
) {
    private val configured = AtomicBoolean(false)

    @OptIn(ExperimentalMaplibreComposeApi::class)
    fun ensureConfigured() {
        if (!configured.compareAndSet(false, true)) return
        val userAgent = OpenHikesUserAgent.build(buildInfo)
        runCatching {
            DefaultMapRuntime.configure {
                cacheFile = Path(mapLibreCacheFile(context).absolutePath)
                requestInterceptor = MapRequestInterceptor(
                    headers = { request -> openHikesMapRequestHeaders(request.url, userAgent) }
                )
                resourceProvider = OpenHikesMapResourceProvider(
                    relief = reliefResourceProvider,
                    glyphs = glyphResourceProvider,
                    rasterTiles = keptRasterTiles
                )
            }
        }
    }
}

private fun MapResourceLoadRequest.toRasterTileRequest(): RasterTileRequest = RasterTileRequest(
    url = url,
    priorEtag = priorEtag,
    priorModified = priorModified,
    priorExpires = priorExpires,
    priorData = priorData
)

private fun RasterTileLoad.toMapResourceLoad(): MapResourceLoad = when (this) {
    is RasterTileLoad.Bytes -> MapResourceLoad.Bytes(
        bytes = bytes,
        etag = etag,
        mustRevalidate = mustRevalidate,
        modified = modified,
        expires = expires
    )

    is RasterTileLoad.NotModified -> MapResourceLoad.NotModified(modified = modified, expires = expires)
    is RasterTileLoad.Failed -> MapResourceLoad.Failed(
        reason = when (reason) {
            RasterTileLoad.Reason.NOT_FOUND -> MapResourceError.NotFound
            RasterTileLoad.Reason.SERVER -> MapResourceError.Server
            RasterTileLoad.Reason.CONNECTION -> MapResourceError.Connection
            RasterTileLoad.Reason.RATE_LIMIT -> MapResourceError.RateLimit
            RasterTileLoad.Reason.OTHER -> MapResourceError.Other
        },
        message = message,
        retryAfter = retryAfter
    )
}
