package app.openhikes.core.map

import android.content.Context
import app.openhikes.core.model.MapProviderKeys
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import org.maplibre.compose.logging.MapLogging
import org.maplibre.compose.map.DefaultMapRuntime
import org.maplibre.compose.map.MapRuntimeOptions
import org.maplibre.compose.resource.MapResourceError
import org.maplibre.compose.resource.MapResourceKind
import org.maplibre.compose.resource.MapResourceLoad
import org.maplibre.compose.resource.MapResourceLoadRequest
import org.maplibre.compose.resource.MapResourceProvider
import org.maplibre.compose.resource.MapResourceRequest
import org.maplibre.compose.util.DelicateMaplibreComposeApi
import org.maplibre.compose.util.ExperimentalMaplibreComposeApi

/**
 * MapLibre takes one in-process [MapResourceProvider], and this one answers every request MapLibre
 * makes: the terrain's `openhikes-relief://` tiles from [relief], the OpenHikes styles' glyphs from
 * [glyphs], the raster tiles of the maps *Auto-Save Tiles* keeps from [rasterTiles] while it has
 * them to keep or to answer from, and every other web request through the app's own client from
 * [web]. So no request goes out through MapLibre's own loader, which cannot say it comes from
 * OpenHikes (see [MapHttpFetcher]).
 */
internal class OpenHikesMapResourceProvider(
    private val relief: OpenHikesReliefResourceProvider,
    private val glyphs: OpenHikesGlyphResourceProvider,
    private val web: MapHttpResources,
    private val rasterTiles: KeptRasterTiles? = null
) : MapResourceProvider {
    override fun accepts(request: MapResourceRequest): Boolean = accepts(request.url)

    override suspend fun load(request: MapResourceLoadRequest): MapResourceLoad = if (acceptsUrl(request.url)) {
        loadUrl(request.url)
    } else {
        loadFromWeb(request.toMapHttpRequest()).toMapResourceLoad()
    }

    fun accepts(url: String): Boolean = acceptsUrl(url) || web.accepts(url)

    /** A request to a server: a kept map's tile from [rasterTiles] while it takes them, else from [web]. */
    suspend fun loadFromWeb(request: MapHttpRequest): MapHttpLoad {
        val raster = rasterTiles
        return if (request.kind == MapResourceKind.Tile && raster?.accepts(request.url) == true) {
            raster.load(request)
        } else {
            web.load(request)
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
 * The options MapLibre's process-default runtime is created with: the ambient cache in [cacheFile]
 * at the size [useAmbientCache] sets, and [resourceProvider], which takes every request the engine
 * makes, so no header is set on the engine itself.
 */
@OptIn(ExperimentalMaplibreComposeApi::class)
internal fun openHikesMapRuntimeOptions(cacheFile: File, resourceProvider: MapResourceProvider): MapRuntimeOptions =
    MapRuntimeOptions(MapRuntimeOptions.Standard) {
        useAmbientCache(cacheFile)
        this.resourceProvider = resourceProvider
    }

/**
 * Configures MapLibre Compose's process-default runtime once before the first map instance is
 * created ([openHikesMapRuntimeOptions]) so every request a map makes goes through
 * [OpenHikesMapResourceProvider]: the `openhikes-relief://` terrain tiles and the OpenHikes styles'
 * glyphs drawn in-process, and every web request fetched through the app's own client with the
 * OpenHikes `User-Agent`. MapLibre's log lines go through [KeyRedactingMapLogger]. The ambient
 * cache lives in the file [MapLibreAmbientCache] measures for Settings, at the size
 * [useAmbientCache] sets.
 */
@Singleton
class MapRuntimeConfigurator @Inject internal constructor(
    @ApplicationContext private val context: Context,
    private val reliefResourceProvider: OpenHikesReliefResourceProvider,
    private val glyphResourceProvider: OpenHikesGlyphResourceProvider,
    private val keptRasterTiles: KeptRasterTiles,
    private val mapHttpResources: MapHttpResources,
    private val mapProviderKeys: MapProviderKeys
) {
    private val configured = AtomicBoolean(false)

    @OptIn(DelicateMaplibreComposeApi::class)
    fun ensureConfigured() {
        if (!configured.compareAndSet(false, true)) return
        // MapLibre Compose's log lines can name a request's URL, keyed ones included.
        MapLogging.logger = KeyRedactingMapLogger(mapProviderKeys)
        runCatching {
            DefaultMapRuntime.configure(
                from = openHikesMapRuntimeOptions(
                    cacheFile = mapLibreCacheFile(context),
                    resourceProvider = OpenHikesMapResourceProvider(
                        relief = reliefResourceProvider,
                        glyphs = glyphResourceProvider,
                        web = mapHttpResources,
                        rasterTiles = keptRasterTiles
                    )
                )
            )
        }
    }
}

private fun MapResourceLoadRequest.toMapHttpRequest(): MapHttpRequest = MapHttpRequest(
    url = url,
    kind = kind,
    range = range,
    priorEtag = priorEtag,
    priorModified = priorModified,
    priorExpires = priorExpires,
    priorData = priorData,
    lowPriority = priority == MapResourceLoadRequest.Priority.Low
)

internal fun MapHttpLoad.toMapResourceLoad(): MapResourceLoad = when (this) {
    is MapHttpLoad.Bytes -> MapResourceLoad.Bytes(
        bytes = bytes,
        etag = etag,
        mustRevalidate = mustRevalidate,
        modified = modified,
        expires = expires
    )

    is MapHttpLoad.NoContent -> MapResourceLoad.NoContent(modified = modified, expires = expires)
    is MapHttpLoad.NotModified -> MapResourceLoad.NotModified(modified = modified, expires = expires)
    is MapHttpLoad.Failed -> MapResourceLoad.Failed(
        reason = when (reason) {
            MapHttpLoad.Reason.NOT_FOUND -> MapResourceError.NotFound
            MapHttpLoad.Reason.SERVER -> MapResourceError.Server
            MapHttpLoad.Reason.CONNECTION -> MapResourceError.Connection
            MapHttpLoad.Reason.RATE_LIMIT -> MapResourceError.RateLimit
            MapHttpLoad.Reason.OTHER -> MapResourceError.Other
        },
        message = message,
        retryAfter = retryAfter
    )
}
