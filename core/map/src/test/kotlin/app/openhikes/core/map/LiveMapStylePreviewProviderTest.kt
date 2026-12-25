package app.openhikes.core.map

import android.graphics.Bitmap
import app.openhikes.core.data.OfflineTileArchiveSource
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.MapReliefStyle
import app.openhikes.core.model.MapStyleCatalog
import app.openhikes.core.model.OpenHikesVectorPaletteId
import app.openhikes.core.model.TileAddress
import app.openhikes.core.model.TileNetworkConditions
import app.openhikes.core.model.TileNetworkDecision
import app.openhikes.core.model.TileNetworkPolicyEvaluator
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.model.TilePreviewFrame
import app.openhikes.core.model.VectorTileArchiveManifest
import app.openhikes.core.network.TileNetworkPolicy
import app.openhikes.core.network.VectorTileArchivesManager
import app.openhikes.core.network.VectorTileManifestDataSource
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class LiveMapStylePreviewProviderTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val ioDispatcher = UnconfinedTestDispatcher()
    private val policy = SwitchablePolicy()
    private val drawer = RecordingDrawer()
    private val downloads = Downloads()
    private val hiker = TilePreviewFrame.around(GeoCoordinate(latitude = 46.56, longitude = 7.97))

    @Test
    fun everyVectorMapIsDrawnAsItselfOverTheSameGround() = runTest {
        val provider = provider()
        val vectorStyles = MapStyleCatalog.all - MapStyleCatalog.openStreetMapRaster

        vectorStyles.forEach { style -> assertThat(provider.loadPreview(style, hiker)).isNotNull() }

        val looks = drawer.requests.map { it.ground }.filterIsInstance<OffscreenMapGround.OpenHikes>()
            .map { it.paletteId to it.reliefStyle }
        assertThat(looks).containsExactly(
            OpenHikesVectorPaletteId.CARTO_LIGHT to null,
            OpenHikesVectorPaletteId.DARK to null,
            OpenHikesVectorPaletteId.TERRAIN_LIGHT to MapReliefStyle.LIGHT,
            OpenHikesVectorPaletteId.DARK to MapReliefStyle.DARK
        ).inOrder()
        assertThat(drawer.requests.last().ground)
            .isEqualTo(OffscreenMapGround.RemoteStyle(checkNotNull(MapStyleCatalog.openFreeMap.urlTemplate)))
        assertThat(drawer.requests.map { it.copy(ground = drawer.requests.first().ground) }.toSet()).hasSize(1)
    }

    /** A 2 × 2 block of 256-unit tiles at z14 is 512 units across, which MapLibre draws at zoom 13. */
    @Test
    fun theDrawnGroundIsTheRasterCardsBlock() = runTest {
        provider().loadPreview(MapStyleCatalog.openHikes, hiker)

        val request = drawer.requests.single()
        assertThat(request.center).isEqualTo(hiker.center)
        assertThat(request.zoom).isEqualTo(13.0)
        assertThat(request.width).isEqualTo(512.0)
        assertThat(request.height).isEqualTo(512.0)
        assertThat(request.pixelWidth).isEqualTo(512)
        assertThat(request.pixelHeight).isEqualTo(512)
    }

    @Test
    fun aFinishedCardIsDrawnOnceForItsGround() = runTest {
        val provider = provider()
        val first = provider.loadPreview(MapStyleCatalog.openHikes, hiker)

        assertThat(provider.loadPreview(MapStyleCatalog.openHikes, hiker)).isSameInstanceAs(first)
        assertThat(drawer.requests).hasSize(1)

        provider.loadPreview(MapStyleCatalog.openHikes, hiker.copy(x = hiker.x + 1))
        assertThat(drawer.requests).hasSize(2)
    }

    @Test
    fun aCardThatCouldNotBeDrawnIsTriedAgainNextTime() = runTest {
        val provider = provider()
        drawer.draws = false
        assertThat(provider.loadPreview(MapStyleCatalog.openHikes, hiker)).isNull()

        drawer.draws = true
        assertThat(provider.loadPreview(MapStyleCatalog.openHikes, hiker)).isNotNull()
    }

    @Test
    fun withNoConnectionOnlyTheMapsTheDeviceMayHoldAreTried() = runTest {
        policy.isOnline = false
        val provider = provider()

        assertThat(provider.loadPreview(MapStyleCatalog.openHikesTerrain, hiker)).isNotNull()
        assertThat(provider.loadPreview(MapStyleCatalog.openFreeMap, hiker)).isNull()
        assertThat(provider.loadPreview(MapStyleCatalog.openStreetMapRaster, hiker)).isNull()
        assertThat(drawer.requests).hasSize(1)
    }

    @Test
    fun aCardDrawnWithNoConnectionIsDrawnAnewOnceThereIsOne() = runTest {
        policy.isOnline = false
        val provider = provider()
        val offline = provider.loadPreview(MapStyleCatalog.openHikes, hiker)

        policy.isOnline = true
        assertThat(provider.loadPreview(MapStyleCatalog.openHikes, hiker)).isNotSameInstanceAs(offline)
        assertThat(drawer.requests).hasSize(2)
    }

    /** Deleting a download, or a newer archive on the server, can change what this ground looks like. */
    @Test
    fun aCardIsDrawnAnewOnceTheDownloadedMapsChange() = runTest {
        val provider = provider()
        val before = provider.loadPreview(MapStyleCatalog.openHikes, hiker)

        downloads.archiveRevision.value += 1

        assertThat(provider.loadPreview(MapStyleCatalog.openHikes, hiker)).isNotSameInstanceAs(before)
        assertThat(drawer.requests).hasSize(2)
    }

    @Test
    fun aCardWhoseConnectionDroppedWhileItWasDrawnIsShownButNotKept() = runTest {
        val provider = provider()
        drawer.onDraw = { policy.isOnline = false }
        assertThat(provider.loadPreview(MapStyleCatalog.openHikes, hiker)).isNotNull()

        drawer.onDraw = {}
        policy.isOnline = true
        provider.loadPreview(MapStyleCatalog.openHikes, hiker)
        assertThat(drawer.requests).hasSize(2)
    }

    private fun TestScope.provider() = LiveMapStylePreviewProvider(
        rasterPreviews = HttpMapStylePreviewProvider(
            okHttpClient = OkHttpClient(),
            tileNetworkPolicy = policy,
            ioDispatcher = ioDispatcher
        ),
        drawer = drawer,
        tileNetworkPolicy = policy,
        offlineTileArchives = downloads,
        vectorTileArchivesManager = VectorTileArchivesManager(
            manifestDataSource = object : VectorTileManifestDataSource {
                override suspend fun fetchManifest(): VectorTileArchiveManifest = throw IOException("Unused in test")
            },
            tileNetworkPolicy = policy,
            clock = TestClock(),
            serverBaseUrl = "https://tiles.invalid",
            stateFile = File(tempFolder.root, "archives.json"),
            ioDispatcher = ioDispatcher,
            applicationScope = backgroundScope
        )
    )

    private class RecordingDrawer : OffscreenMapDrawer {
        val requests = mutableListOf<OffscreenMapRequest>()
        var draws = true
        var onDraw: () -> Unit = {}

        override suspend fun draw(request: OffscreenMapRequest): Bitmap? {
            requests += request
            onDraw()
            return if (draws) Bitmap.createBitmap(1, 1, Bitmap.Config.RGB_565) else null
        }
    }

    private class SwitchablePolicy : TileNetworkPolicy {
        var isOnline = true
        override val conditions: StateFlow<TileNetworkConditions> = MutableStateFlow(TileNetworkConditions())
        override val allowsInteractiveRequests: StateFlow<Boolean> = MutableStateFlow(true)

        override fun decide(purpose: TileNetworkPurpose): TileNetworkDecision =
            TileNetworkPolicyEvaluator.evaluate(purpose, TileNetworkConditions(isOnline = isOnline))
    }

    private class Downloads : OfflineTileArchiveSource {
        override val archiveRevision = MutableStateFlow(1L)
        override val maximumBasemapZoom: StateFlow<Int> = MutableStateFlow(0)
        override val maximumExtrasZoom: StateFlow<Int> = MutableStateFlow(0)
        override fun readBasemapTile(address: TileAddress): ByteArray? = null
        override fun readExtrasTile(address: TileAddress): ByteArray? = null
        override fun containsTile(address: TileAddress): Boolean = false
    }
}
