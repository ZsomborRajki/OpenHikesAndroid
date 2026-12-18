package app.openhikes.core.map

import app.openhikes.core.common.vectortile.MapboxVectorTile
import app.openhikes.core.common.vectortile.MvtFeature
import app.openhikes.core.common.vectortile.MvtGeometryCodec
import app.openhikes.core.common.vectortile.MvtGeometryType
import app.openhikes.core.common.vectortile.MvtLayer
import app.openhikes.core.common.vectortile.MvtPoint
import app.openhikes.core.common.vectortile.MvtPolygon
import app.openhikes.core.common.vectortile.MvtValue
import app.openhikes.core.data.FileKeptTileStore
import app.openhikes.core.data.OfflineTileArchiveSource
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.KeptTileKey
import app.openhikes.core.model.KeptTileSource
import app.openhikes.core.model.MapStyleId
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.TileAddress
import app.openhikes.core.model.TileNetworkConditions
import app.openhikes.core.model.TileNetworkDecision
import app.openhikes.core.model.TileNetworkPolicyEvaluator
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.model.VectorTileArchiveManifest
import app.openhikes.core.network.TileNetworkPolicy
import app.openhikes.core.network.VectorTileArchivesManager
import app.openhikes.core.network.VectorTileManifestDataSource
import app.openhikes.core.network.VectorTileNetworkClient
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.tan
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.maplibre.compose.sources.TileCoordinate

@OptIn(ExperimentalCoroutinesApi::class)
class BrowsedTileKeeperTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var server: MockWebServer
    private val hike = HikeId("hike-near-the-alps")
    private val route = listOf(RouteCoordinate(47.0, 11.0), RouteCoordinate(47.02, 11.0))
    private val nearTile = tileAt(latitude = 47.01, longitude = 11.0)
    private val farTile = tileAt(latitude = 47.5, longitude = 11.0)

    @Before
    fun startServer() {
        server = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse =
                    MockResponse.Builder().code(200).body(okio.Buffer().write(TILE_BYTES)).build()
            }
            start()
        }
    }

    @After
    fun stopServer() {
        server.close()
    }

    @Test
    fun aTileViewedNearTheSelectedHikeDrawsAgainOnAColdLaunchWithNoSignal() = runTest {
        val root = tempFolder.newFolder("kept")
        val online = map(root, online = true, switchOn = true, selected = hike)
        runCurrent()

        assertThat(online.provider.loadTile(nearTile)).isEqualTo(TILE_BYTES)
        runCurrent()
        assertThat(online.store.usage.value.tileCount(hike)).isEqualTo(1)
        assertThat(server.requestCount).isEqualTo(1)

        // A new launch, with no signal, the switch since turned off and no hike open.
        val coldOffline = map(root, online = false, switchOn = false, selected = null)

        assertThat(coldOffline.provider.loadTile(nearTile)).isEqualTo(TILE_BYTES)
        assertThat(server.requestCount).isEqualTo(1)
    }

    @Test
    fun nothingIsKeptWithTheSwitchOff() = runTest {
        val map = map(tempFolder.newFolder("kept"), online = true, switchOn = false, selected = hike)
        runCurrent()

        map.provider.loadTile(nearTile)
        runCurrent()

        assertThat(map.store.usage.value.totalBytes).isEqualTo(0L)
        assertThat(map.keeper.target.value).isNull()
    }

    @Test
    fun nothingIsKeptWithNoHikeSelected() = runTest {
        val map = map(tempFolder.newFolder("kept"), online = true, switchOn = true, selected = null)
        runCurrent()

        map.provider.loadTile(nearTile)
        runCurrent()

        assertThat(map.store.usage.value.totalBytes).isEqualTo(0L)
    }

    @Test
    fun aTileFarFromTheLineIsDrawnButNotKept() = runTest {
        val map = map(tempFolder.newFolder("kept"), online = true, switchOn = true, selected = hike)
        runCurrent()

        assertThat(map.provider.loadTile(farTile)).isEqualTo(TILE_BYTES)
        runCurrent()

        assertThat(map.store.usage.value.totalBytes).isEqualTo(0L)
    }

    @Test
    fun keepingAsksTheNetworkForNothingTheMapDidNotAskFor() = runTest {
        val map = map(tempFolder.newFolder("kept"), online = true, switchOn = true, selected = hike)
        runCurrent()

        map.provider.loadTile(nearTile)
        map.provider.loadTile(farTile)
        runCurrent()

        assertThat(server.requestCount).isEqualTo(2)
    }

    @Test
    fun aTileADownloadedCountryHoldsIsNeitherFetchedNorKept() = runTest {
        val countryBytes = "country-tile".encodeToByteArray()
        val address = TileAddress(nearTile.zoomLevel, nearTile.x.toInt(), nearTile.y.toInt())
        val map = map(
            tempFolder.newFolder("kept"),
            online = true,
            switchOn = true,
            selected = hike,
            country = mapOf(address to countryBytes)
        )

        assertThat(map.provider.loadTile(nearTile)).isEqualTo(countryBytes)
        runCurrent()

        assertThat(server.requestCount).isEqualTo(0)
        assertThat(map.store.usage.value.totalBytes).isEqualTo(0L)
    }

    @Test
    fun withNoSignalAZoom15TileOfADownloadedCountryIsCutToItsOwnSquare() = runTest {
        val country = TileAddress(nearTile.zoomLevel, nearTile.x.toInt(), nearTile.y.toInt())
        val map = map(
            tempFolder.newFolder("kept"),
            online = false,
            switchOn = true,
            selected = hike,
            country = mapOf(country to TILE_BYTES)
        )
        val southEast = TileCoordinate(15, nearTile.x * 2 + 1, nearTile.y * 2 + 1)

        val cut = MapboxVectorTile.decode(map.provider.loadTile(southEast))

        // The country's land covers its whole tile; the child gets its own square of it, plus a
        // buffer, not the parent's far side scaled past the grid MapLibre holds geometry in.
        val land = MvtGeometryCodec.decodePolygons(cut.layers.getValue("earth").features.single().geometry)
        assertThat(land.single().outer.toSet()).containsExactly(
            MvtPoint(-256, -256),
            MvtPoint(4_096, -256),
            MvtPoint(4_096, 4_096),
            MvtPoint(-256, 4_096)
        )
        assertThat(server.requestCount).isEqualTo(0)
    }

    @Test
    fun withNoSignalAndNothingKeptATileIsStillUnavailable() = runTest {
        val map = map(tempFolder.newFolder("kept"), online = false, switchOn = true, selected = hike)

        val error = runCatching { map.provider.loadTile(nearTile) }.exceptionOrNull()

        assertThat(error).isInstanceOf(TileUnavailableException::class.java)
        assertThat(server.requestCount).isEqualTo(0)
    }

    @Test
    fun aRouteEditMovesTheCorridor() = runTest {
        val routeState = MutableStateFlow<List<RouteCoordinate>?>(route)
        val map = map(tempFolder.newFolder("kept"), online = true, switchOn = true, selected = hike, route = routeState)
        runCurrent()
        assertThat(map.keeper.claimingHike(keyOf(farTile))).isNull()

        routeState.value = listOf(RouteCoordinate(47.49, 11.0), RouteCoordinate(47.51, 11.0))
        runCurrent()

        assertThat(map.keeper.claimingHike(keyOf(farTile))).isEqualTo(hike)
        assertThat(map.keeper.claimingHike(keyOf(nearTile))).isNull()
    }

    @Test
    fun aTrailBrowsedAtZoom15And16DrawsAtThoseZoomsWithNoSignal() = runTest {
        val root = tempFolder.newFolder("kept")
        val online = map(root, online = true, switchOn = true, selected = hike)
        runCurrent()
        // Online the OpenHikes sources stop at the server's deepest zoom, 15: a camera at 15 or 16
        // asks for the same zoom-15 tiles and overzooms them at 16.
        assertThat(resolveOpenHikesVectorZooms(true, 15, offlineBasemapMaxZoom = 0, offlineExtrasMaxZoom = 0))
            .isEqualTo(15 to 15)
        val trailReading = tileAt(latitude = 47.01, longitude = 11.0, z = 15)
        online.provider.loadTile(trailReading)
        online.provider.loadTile(nearTile)
        runCurrent()
        assertThat(online.store.usage.value.tileCount(hike)).isEqualTo(2)
        val requestsOnline = server.requestCount

        val coldOffline = map(root, online = false, switchOn = false, selected = null)
        runCurrent()

        // With tiles kept, the offline sources run to 15 too, so a camera at 15 or 16 reads them.
        assertThat(coldOffline.keeper.keepsOpenHikesTiles.value).isTrue()
        assertThat(
            resolveOpenHikesVectorZooms(
                allowRemoteRequests = false,
                onlineMaxZoom = 15,
                offlineBasemapMaxZoom = 0,
                offlineExtrasMaxZoom = 0,
                keepsTiles = coldOffline.keeper.keepsOpenHikesTiles.value
            )
        ).isEqualTo(15 to 15)
        assertThat(coldOffline.provider.loadTile(trailReading)).isEqualTo(TILE_BYTES)
        // A zoom-15 tile only ever seen from zoom 14 is cut from its kept parent, never left blank.
        val seenFromFurtherOut = listOf(0L to 0L, 0L to 1L, 1L to 0L, 1L to 1L)
            .map { (dx, dy) -> TileCoordinate(15, nearTile.x * 2 + dx, nearTile.y * 2 + dy) }
            .first { it.x != trailReading.x || it.y != trailReading.y }
        val cut = MapboxVectorTile.decode(coldOffline.provider.loadTile(seenFromFurtherOut))
        assertThat(cut.layers.keys).containsExactly("earth")
        assertThat(server.requestCount).isEqualTo(requestsOnline)
    }

    @Test
    fun withNothingKeptTheOfflineSourcesStopWhereTheDownloadsDo() {
        assertThat(
            resolveOpenHikesVectorZooms(
                false,
                15,
                offlineBasemapMaxZoom = 0,
                offlineExtrasMaxZoom = 0,
                keepsTiles = false
            )
        ).isEqualTo(14 to 14)
    }

    @Test
    fun aDeletedHikeKeepsNothingTheMapLoadedBeforeItsTargetCleared() = runTest {
        val map = map(tempFolder.newFolder("kept"), online = true, switchOn = true, selected = hike)
        runCurrent()

        // The map loads a tile near the hike, and the hike is deleted before the write is made.
        map.provider.loadTile(nearTile)
        map.store.releaseHike(hike)
        runCurrent()

        assertThat(map.store.usage.value.totalBytes).isEqualTo(0L)
        assertThat(map.keeper.claimingHike(keyOf(nearTile))).isEqualTo(hike)
    }

    @Test
    fun aHikeThatLetGoOfItsTilesKeepsAgainOnlyWhenSelectedAnewAndStillInTheLibrary() = runTest {
        val selected = MutableStateFlow<HikeId?>(hike)
        val routeState = MutableStateFlow<List<RouteCoordinate>?>(route)
        val map =
            map(tempFolder.newFolder("kept"), online = true, switchOn = true, selected = selected, route = routeState)
        runCurrent()
        map.store.releaseHike(hike)

        selected.value = null
        runCurrent()
        selected.value = hike
        runCurrent()
        map.provider.loadTile(nearTile)
        runCurrent()
        assertThat(map.store.usage.value.tileCount(hike)).isEqualTo(1)

        map.store.releaseHike(hike)
        routeState.value = null
        selected.value = null
        runCurrent()
        selected.value = hike
        runCurrent()
        assertThat(map.keeper.target.value).isNull()
    }

    @Test
    fun onATemporaryLaunchNothingIsKeptAndNoClaimIsLetGo() = runTest {
        val root = tempFolder.newFolder("kept")
        val other = HikeId("kept-on-disk")
        val seeded = FileKeptTileStore(root = root, ioDispatcher = StandardTestDispatcher(testScheduler))
        seeded.keep(other, keyOf(farTile), TILE_BYTES)

        val map = map(root, online = true, switchOn = true, selected = hike, durable = false, otherRoutes = emptyMap())
        runCurrent()
        map.provider.loadTile(nearTile)
        runCurrent()

        assertThat(map.keeper.target.value).isNull()
        assertThat(map.store.usage.value.tileCount(hike)).isEqualTo(0)
        assertThat(map.store.usage.value.tileCount(other)).isEqualTo(1)
    }

    @Test
    fun aLaunchNeverLetsGoOfTilesBecauseTheLibraryLacksTheirHike() = runTest {
        val root = tempFolder.newFolder("kept")
        val absent = HikeId("not-in-the-library-read")
        val seeded = FileKeptTileStore(root = root, ioDispatcher = StandardTestDispatcher(testScheduler))
        seeded.keep(absent, keyOf(farTile), TILE_BYTES)

        val map = map(root, online = true, switchOn = true, selected = null, otherRoutes = mapOf(absent to null))
        runCurrent()

        assertThat(map.store.usage.value.isMeasured).isTrue()
        assertThat(map.store.usage.value.tileCount(absent)).isEqualTo(1)
        assertThat(map.store.read(keyOf(farTile))).isEqualTo(TILE_BYTES)
    }

    @Test
    fun rasterMapsWithKeptTilesAreReportedSoTheyDrawOffline() = runTest {
        val root = tempFolder.newFolder("kept")
        val map = map(root, online = true, switchOn = true, selected = hike)
        map.store.keep(hike, KeptTileKey(KeptTileSource.THUNDERFOREST_OUTDOORS, 15, 1, 1), TILE_BYTES)
        runCurrent()

        assertThat(map.keptStyles.value).containsExactly(MapStyleId.THUNDERFOREST_OUTDOORS)
    }

    private class KeepingMap(
        val provider: OpenHikesBasemapTileProvider,
        val keeper: BrowsedTileKeeper,
        val store: FileKeptTileStore,
        val keptStyles: MutableStateFlow<Set<String>>
    )

    @Suppress("LongParameterList")
    private fun TestScope.map(
        root: File,
        online: Boolean,
        switchOn: Boolean,
        selected: HikeId?,
        country: Map<TileAddress, ByteArray> = emptyMap(),
        route: MutableStateFlow<List<RouteCoordinate>?> = MutableStateFlow(this@BrowsedTileKeeperTest.route),
        durable: Boolean = true,
        otherRoutes: Map<HikeId, List<RouteCoordinate>?> = emptyMap()
    ): KeepingMap = map(root, online, switchOn, MutableStateFlow(selected), country, route, durable, otherRoutes)

    @Suppress("LongParameterList")
    private fun TestScope.map(
        root: File,
        online: Boolean,
        switchOn: Boolean,
        selected: MutableStateFlow<HikeId?>,
        country: Map<TileAddress, ByteArray> = emptyMap(),
        route: MutableStateFlow<List<RouteCoordinate>?> = MutableStateFlow(this@BrowsedTileKeeperTest.route),
        durable: Boolean = true,
        otherRoutes: Map<HikeId, List<RouteCoordinate>?> = emptyMap()
    ): KeepingMap {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val policy = stubPolicy(online)
        val store = FileKeptTileStore(root = root, ioDispatcher = dispatcher, freeBytes = { Long.MAX_VALUE })
        val keptStyles = MutableStateFlow<Set<String>>(emptySet())
        val keeper = BrowsedTileKeeper(
            store = store,
            switchSetting = MutableStateFlow(switchOn),
            selectedHikeId = selected,
            routeOf = { id -> if (id in otherRoutes) MutableStateFlow(otherRoutes[id]) else route },
            onKeptStylesChanged = { keptStyles.value = it },
            isLibraryDurable = { durable },
            scope = backgroundScope,
            defaultDispatcher = dispatcher
        )
        val archivesManager = VectorTileArchivesManager(
            manifestDataSource = object : VectorTileManifestDataSource {
                override suspend fun fetchManifest(): VectorTileArchiveManifest = error("Unused in test")
            },
            tileNetworkPolicy = policy,
            clock = TestClock(),
            serverBaseUrl = server.url("/").toString().trimEnd('/'),
            stateFile = File(tempFolder.root, "archives-${System.nanoTime()}.json"),
            ioDispatcher = dispatcher
        )
        val networkClient = VectorTileNetworkClient(
            okHttpClient = OkHttpClient(),
            archivesManager = archivesManager,
            tileNetworkPolicy = policy,
            clock = TestClock(),
            ioDispatcher = dispatcher
        )
        val provider = OpenHikesBasemapTileProvider(stubCountry(country), networkClient, policy, keeper)
        return KeepingMap(provider, keeper, store, keptStyles)
    }

    private fun stubCountry(tiles: Map<TileAddress, ByteArray>): OfflineTileArchiveSource =
        object : OfflineTileArchiveSource {
            override val archiveRevision: StateFlow<Long> = MutableStateFlow(1L)
            override val maximumBasemapZoom: StateFlow<Int> = MutableStateFlow(14)
            override val maximumExtrasZoom: StateFlow<Int> = MutableStateFlow(14)
            override fun readBasemapTile(address: TileAddress): ByteArray? = tiles[address]
            override fun readExtrasTile(address: TileAddress): ByteArray? = null
            override fun containsTile(address: TileAddress): Boolean = address in tiles
        }

    private fun stubPolicy(isOnline: Boolean): TileNetworkPolicy = object : TileNetworkPolicy {
        override val conditions: StateFlow<TileNetworkConditions> =
            MutableStateFlow(TileNetworkConditions(isOnline = isOnline))
        override val allowsInteractiveRequests: StateFlow<Boolean> = MutableStateFlow(isOnline)
        override fun decide(purpose: TileNetworkPurpose): TileNetworkDecision =
            TileNetworkPolicyEvaluator.evaluate(purpose, conditions.value)
    }

    private fun keyOf(tile: TileCoordinate) =
        KeptTileKey(KeptTileSource.OPENHIKES_BASEMAP, tile.zoomLevel, tile.x.toInt(), tile.y.toInt())

    private companion object {
        /** A real MVT, so a tile cut from it decodes. */
        val TILE_BYTES: ByteArray = MapboxVectorTile.encode(
            MapboxVectorTile(
                mapOf(
                    "earth" to MvtLayer(
                        name = "earth",
                        features = listOf(
                            MvtFeature(
                                type = MvtGeometryType.POLYGON,
                                properties = mapOf("kind" to MvtValue.Text("earth")),
                                geometry = MvtGeometryCodec.encodePolygons(
                                    listOf(
                                        MvtPolygon(
                                            listOf(
                                                MvtPoint(0, 0),
                                                MvtPoint(4_096, 0),
                                                MvtPoint(4_096, 4_096),
                                                MvtPoint(0, 4_096)
                                            )
                                        )
                                    )
                                )
                            )
                        )
                    )
                )
            )
        )

        fun tileAt(latitude: Double, longitude: Double, z: Int = 14): TileCoordinate {
            val n = (1 shl z).toDouble()
            val x = floor((longitude + 180.0) / 360.0 * n).toLong()
            val radians = latitude * PI / 180.0
            val y = floor((1.0 - ln(tan(radians) + 1.0 / cos(radians)) / PI) / 2.0 * n).toLong()
            return TileCoordinate(z, x, y)
        }
    }
}
