package app.openhikes.core.map

import app.openhikes.core.model.MAP_CACHE_BYTE_LIMIT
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

        val options = openHikesMapRuntimeOptions(cacheFile = cacheFile, resourceProvider = provider)

        assertThat(options.cacheFile).isEqualTo(Path(cacheFile.absolutePath))
        assertThat(options.maximumCacheSizeBytes).isEqualTo(MAP_CACHE_BYTE_LIMIT)
        assertThat(options.resourceProvider).isSameInstanceAs(provider)
        // Every request goes to the app's provider, so nothing sets a header on the engine itself.
        assertThat(options.requestInterceptor).isNull()
    }
}
