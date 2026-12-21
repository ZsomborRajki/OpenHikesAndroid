package app.openhikes.core.map

import app.openhikes.core.common.IoDispatcher
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import org.maplibre.compose.resource.MapResourceLoad
import org.maplibre.compose.resource.MapResourceLoadRequest
import org.maplibre.compose.resource.MapResourceProvider
import org.maplibre.compose.resource.MapResourceRequest

/**
 * MapLibre requests the index and pixels separately, with an @2x suffix on high-density screens.
 * Both use the same bundled 2x sheet (each entry declares its pixel ratio). Only these four URLs
 * resolve, and neither the interactive map nor a shared picture needs a sprite server.
 */
@Singleton
internal class OpenHikesPointSprites @Inject constructor(@IoDispatcher private val io: CoroutineDispatcher) :
    MapResourceProvider {
    override fun accepts(request: MapResourceRequest): Boolean = acceptsUrl(request.url)

    override suspend fun load(request: MapResourceLoadRequest): MapResourceLoad = loadUrl(request.url)

    suspend fun loadUrl(url: String): MapResourceLoad {
        val path = files[url] ?: return MapResourceLoad.NoContent()
        return withContext(io) {
            val stream = javaClass.getResourceAsStream(path)
            if (stream == null) MapResourceLoad.NoContent() else MapResourceLoad.Bytes(stream.use { it.readBytes() })
        }
    }

    companion object {
        const val URL = "openhikes-sprites://v1/points"
        private val files = mapOf(
            "$URL.json" to "/openhikes-points.json",
            "$URL@2x.json" to "/openhikes-points.json",
            "$URL.png" to "/openhikes-points.png",
            "$URL@2x.png" to "/openhikes-points.png"
        )

        fun acceptsUrl(url: String): Boolean = url in files
    }
}
