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
 * Configures MapLibre Compose's process-default runtime once before the first map instance is
 * created so live raster/style requests carry the OpenHikes `User-Agent`, `openhikes-relief://`
 * terrain tiles resolve in-process via [reliefResourceProvider], and the ambient cache lives in
 * the file [MapLibreAmbientCache] measures for Settings.
 */
@Singleton
class MapRuntimeConfigurator @Inject internal constructor(
    @ApplicationContext private val context: Context,
    private val buildInfo: AppBuildInfo,
    private val reliefResourceProvider: OpenHikesReliefResourceProvider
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
                resourceProvider = reliefResourceProvider
            }
        }
    }
}
