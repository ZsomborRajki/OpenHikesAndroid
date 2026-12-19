package app.openhikes.core.map

import app.openhikes.core.model.AppBuildInfo
import app.openhikes.core.model.MAP_CACHE_BYTE_LIMIT
import app.openhikes.core.network.OpenHikesUserAgent
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.io.files.Path
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.maplibre.compose.resource.MapResourceLoad
import org.maplibre.compose.resource.MapResourceLoadRequest
import org.maplibre.compose.resource.MapResourceProvider
import org.maplibre.compose.resource.MapResourceRequest
import org.maplibre.compose.util.ExperimentalMaplibreComposeApi

class MapRuntimeConfiguratorTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @OptIn(ExperimentalMaplibreComposeApi::class)
    @Test
    fun theRuntimeGetsTheCacheFileSettingsMeasuresAtTheSizeStadiasQuotaCountsAndTheAppsProvider() {
        val cacheFile = File(tempFolder.root, "maplibre-cache.db")
        val provider = object : MapResourceProvider {
            override fun accepts(request: MapResourceRequest): Boolean = false
            override suspend fun load(request: MapResourceLoadRequest): MapResourceLoad = MapResourceLoad.NoContent()
        }

        val options = openHikesMapRuntimeOptions(
            cacheFile = cacheFile,
            userAgent = OpenHikesUserAgent.build(AppBuildInfo(versionName = "0.1.0", versionCode = 1)),
            resourceProvider = provider
        )

        assertThat(options.cacheFile).isEqualTo(Path(cacheFile.absolutePath))
        assertThat(options.maximumCacheSizeBytes).isEqualTo(MAP_CACHE_BYTE_LIMIT)
        assertThat(options.resourceProvider).isSameInstanceAs(provider)
        assertThat(options.requestInterceptor).isNotNull()
    }

    @Test
    fun attachesOpenHikesUserAgentToOsmfAndPublicTileHostsOnly() {
        val userAgent = OpenHikesUserAgent.build(AppBuildInfo(versionName = "0.1.0", versionCode = 1))

        assertThat(
            openHikesMapRequestHeaders(
                url = "https://tile.openstreetmap.org/14/8782/5716.png",
                userAgent = userAgent
            )
        ).containsExactly(OpenHikesUserAgent.HEADER_NAME, userAgent)

        // The hiking routes are drawn from OpenHikes's own squares, so the map asks Waymarked Trails nothing.
        assertThat(
            openHikesMapRequestHeaders(
                url = "https://tile.waymarkedtrails.org/hiking/14/8782/5716.png",
                userAgent = userAgent
            )
        ).isEmpty()

        assertThat(
            openHikesMapRequestHeaders(
                url = "https://tiles.openfreemap.org/styles/liberty",
                userAgent = userAgent
            )
        ).containsExactly(OpenHikesUserAgent.HEADER_NAME, userAgent)

        assertThat(
            openHikesMapRequestHeaders(
                url = "https://example.com/tiles/1/2/3.png",
                userAgent = userAgent
            )
        ).isEmpty()

        assertThat(
            openHikesMapRequestHeaders(
                url = "not a valid uri :::",
                userAgent = userAgent
            )
        ).isEmpty()
    }
}
