package app.openhikes.core.map

import app.openhikes.core.common.offline.OfflineCountryDigest
import app.openhikes.core.common.offline.OfflineCountryStore
import app.openhikes.core.common.vectortile.MapboxVectorTile
import app.openhikes.core.common.vectortile.MvtFeature
import app.openhikes.core.common.vectortile.MvtGeometryCodec
import app.openhikes.core.common.vectortile.MvtGeometryType
import app.openhikes.core.common.vectortile.MvtLayer
import app.openhikes.core.common.vectortile.MvtPoint
import app.openhikes.core.common.vectortile.MvtPolygon
import app.openhikes.core.common.vectortile.MvtValue
import app.openhikes.core.data.OfflineCountryArchives
import app.openhikes.core.data.OfflineTileArchiveSource
import app.openhikes.core.model.InstalledCountryRecord
import app.openhikes.core.model.KeptTileKey
import app.openhikes.core.model.OfflineBounds
import app.openhikes.core.model.OfflineCountry
import app.openhikes.core.model.OfflineCountryFile
import app.openhikes.core.model.OfflineFileRole
import app.openhikes.core.model.TileAddress
import app.openhikes.core.model.TileNetworkConditions
import app.openhikes.core.model.TileNetworkDecision
import app.openhikes.core.model.TileNetworkPolicyEvaluator
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.model.VectorTileArchiveManifest
import app.openhikes.core.network.BrowsedVectorTiles
import app.openhikes.core.network.TileNetworkPolicy
import app.openhikes.core.network.VectorTileArchivesManager
import app.openhikes.core.network.VectorTileManifestDataSource
import app.openhikes.core.network.VectorTileNetworkClient
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.pmtiles.PMTilesWriter
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.maplibre.compose.sources.TileCoordinate

class OpenHikesVectorTileProvidersTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun offlineCountryArchiveServesExactTileAndThrowsUnavailableForMissingOfflineTiles() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val offlineBytes = "local-pmtiles-mvt".encodeToByteArray()
        val offlineSource = stubOfflineSource(TileAddress(5, 17, 11) to offlineBytes)
        val offlinePolicy = stubPolicy(isOnline = false)
        val provider = createBasemapProvider(offlineSource, offlinePolicy, "https://tiles.openhikes.app", dispatcher)

        assertThat(provider.loadTile(TileCoordinate(5, 17L, 11L))).isEqualTo(offlineBytes)
        val error = runCatching { provider.loadTile(TileCoordinate(5, 0L, 0L)) }.exceptionOrNull()
        assertThat(error).isInstanceOf(TileUnavailableException::class.java)
    }

    @Test
    fun offlineBasemapProviderServesOriginalArchiveTileAfterArchivesReopenOffline() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val tileAddress = TileAddress(z = 14, x = 8_587, y = 5_548)
        val tileBytes = "reopened-offline-mvt".encodeToByteArray()
        val archiveBytes = PMTilesWriter.buildArchive(
            tiles = listOf(PMTilesWriter.TileSpec(tileAddress.z, tileAddress.x, tileAddress.y, tileBytes))
        )
        val store = OfflineCountryStore(File(tempFolder.root, "OfflineCountries"))
        val file = OfflineCountryFile(
            role = OfflineFileRole.BASEMAP,
            path = "countries/DE-20261117.pmtiles",
            byteCount = archiveBytes.size.toLong(),
            sha256 = OfflineCountryDigest.sha256Hex(archiveBytes),
            minimumZoom = 0,
            maximumZoom = 14
        )
        val country = OfflineCountry(
            id = "DE",
            build = "20261117",
            schema = 4,
            bounds = OfflineBounds(west = 5.8, south = 47.2, east = 15.1, north = 55.1),
            files = listOf(file)
        )
        store.prepare()
        store.fileFor(file).writeBytes(archiveBytes)
        val archives = OfflineCountryArchives()
        val provider = createBasemapProvider(
            offlineSource = archives,
            policy = stubPolicy(isOnline = false),
            serverBaseUrl = "https://tiles.openhikes.app",
            dispatcher = dispatcher
        )

        val beforeReopen = runCatching { provider.loadTile(TileCoordinate(14, 8_587L, 5_548L)) }.exceptionOrNull()
        assertThat(beforeReopen).isInstanceOf(TileUnavailableException::class.java)

        val unopenable = archives.reopen(listOf(InstalledCountryRecord(country, installedAtEpochMillis = 1L)), store)
        assertThat(unopenable).isEmpty()
        assertThat(provider.loadTile(TileCoordinate(14, 8_587L, 5_548L))).isEqualTo(tileBytes)
        archives.close()
    }

    @Test
    fun groundLoadedOnlineIsStillDrawnOnceTheSignalDropsAndAfterAnOfflineRelaunch() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val server = MockWebServer().apply {
            enqueue(MockResponse.Builder().body(Buffer().write(MVT_BYTES)).build())
            start()
        }
        try {
            val baseUrl = server.url("/").toString().trimEnd('/')
            val policy = SwitchedPolicy(isOnline = true)
            val missingTiles = MissingMapTiles()
            val provider =
                createBasemapProvider(stubOfflineSource(), policy, baseUrl, dispatcher).notingIn(missingTiles)
            val viewed = TileCoordinate(14, 8_587L, 5_548L)
            assertThat(provider.loadTile(viewed)).isEqualTo(MVT_BYTES)

            policy.setOnline(false)

            assertThat(provider.loadTile(viewed)).isEqualTo(MVT_BYTES)
            val relaunched =
                createBasemapProvider(stubOfflineSource(), policy, baseUrl, dispatcher).notingIn(missingTiles)
            assertThat(relaunched.loadTile(viewed)).isEqualTo(MVT_BYTES)
            assertThat(server.requestCount).isEqualTo(1)
            // Nothing was missing, so the map has nothing to load anew when the signal is back.
            missingTiles.connectionCameBack()
            assertThat(missingTiles.areDue.value).isFalse()
        } finally {
            server.close()
        }
    }

    @Test
    fun withNoConnectionADeeperZoomIsDrawnFromTheTileBrowsedAboveItAndNotedAsMissing() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val server = MockWebServer().apply {
            enqueue(MockResponse.Builder().body(Buffer().write(MVT_BYTES)).build())
            start()
        }
        try {
            val policy = SwitchedPolicy(isOnline = true)
            val provider = createBasemapProvider(
                offlineSource = stubOfflineSource(),
                policy = policy,
                serverBaseUrl = server.url("/").toString().trimEnd('/'),
                dispatcher = dispatcher
            )
            provider.loadTile(TileCoordinate(14, 8_587L, 5_548L))
            policy.setOnline(false)

            val cutTiles = MissingMapTiles()
            val cut = MapboxVectorTile.decode(
                provider.notingIn(cutTiles).loadTile(TileCoordinate(15, 17_174L, 11_096L))
            )

            assertThat(cut.layers.keys).containsExactly("earth")
            cutTiles.connectionCameBack()
            assertThat(cutTiles.areDue.value).isTrue()
            val blankTiles = MissingMapTiles()
            val elsewhere = runCatching { provider.notingIn(blankTiles).loadTile(TileCoordinate(15, 5L, 5L)) }
            assertThat(elsewhere.exceptionOrNull()).isInstanceOf(TileUnavailableException::class.java)
            blankTiles.connectionCameBack()
            assertThat(blankTiles.areDue.value).isTrue()
        } finally {
            server.close()
        }
    }

    @Test
    fun anOlderArchivesTileIsDrawnWithNoConnectionAndAskedForAgainOnceItIsBack() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val server = MockWebServer().apply {
            enqueue(MockResponse.Builder().body(Buffer().write(MVT_BYTES)).build())
            start()
        }
        try {
            val policy = SwitchedPolicy(isOnline = true)
            val archives = createArchivesManager(policy, server.url("/").toString().trimEnd('/'), dispatcher)
            val offered = mutableListOf<KeptTileKey>()
            val provider = createBasemapProvider(stubOfflineSource(), policy, archives, dispatcher, offeringTo(offered))
            val viewed = TileCoordinate(14, 8_587L, 5_548L)
            provider.loadTile(viewed)
            assertThat(offered).hasSize(1)

            archives.adopt(MOVED_MANIFEST)
            policy.setOnline(false)

            val missingTiles = MissingMapTiles()
            assertThat(provider.notingIn(missingTiles).loadTile(viewed)).isEqualTo(MVT_BYTES)
            assertThat(offered).hasSize(1)
            assertThat(missingTiles.areDue.value).isFalse()
            missingTiles.connectionCameBack()
            assertThat(missingTiles.areDue.value).isTrue()
        } finally {
            server.close()
        }
    }

    @Test
    fun aTileKeptNearAHikeIsDrawnWithNoConnectionAndAskedForAgainOnceItIsBack() = runTest {
        val kept = object : KeptVectorTiles {
            override fun offer(key: KeptTileKey, bytes: ByteArray) = Unit
            override suspend fun read(key: KeptTileKey): ByteArray = MVT_BYTES
        }
        val dispatcher = StandardTestDispatcher(testScheduler)
        val policy = stubPolicy(isOnline = false)
        val archives = createArchivesManager(policy, "https://tiles.openhikes.app", dispatcher)
        val provider = createBasemapProvider(stubOfflineSource(), policy, archives, dispatcher, kept)
        val missingTiles = MissingMapTiles()

        assertThat(provider.notingIn(missingTiles).loadTile(TileCoordinate(5, 1L, 1L))).isEqualTo(MVT_BYTES)

        missingTiles.connectionCameBack()
        assertThat(missingTiles.areDue.value).isTrue()
    }

    @Test
    fun onlineConfirmedMissingReturnsEmptyTileWhileTransient503ThrowsUnavailable() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val server = MockWebServer().apply {
            this.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = when (request.target) {
                    "/planet-20261118/5/1/1.mvt" -> MockResponse.Builder().code(204).build()
                    "/planet-20261118/5/2/2.mvt" -> MockResponse.Builder().code(503).build()
                    else -> MockResponse.Builder().code(404).build()
                }
            }
            start()
        }
        try {
            val baseUrl = server.url("/").toString().trimEnd('/')
            val provider = createBasemapProvider(
                offlineSource = stubOfflineSource(),
                policy = stubPolicy(isOnline = true),
                serverBaseUrl = baseUrl,
                dispatcher = dispatcher
            )

            assertThat(provider.loadTile(TileCoordinate(5, 1L, 1L))).isEmpty()
            val transientError = runCatching { provider.loadTile(TileCoordinate(5, 2L, 2L)) }.exceptionOrNull()
            assertThat(transientError).isInstanceOf(TileUnavailableException::class.java)
        } finally {
            server.close()
        }
    }

    @Test
    fun anOnDevicePictureReadsDownloadsAndBrowsedTilesButNeverFetchesAMissingOneEvenOnline() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val server = MockWebServer().apply {
            enqueue(MockResponse.Builder().body(Buffer().write(MVT_BYTES)).build())
            enqueue(MockResponse.Builder().code(404).build())
            start()
        }
        try {
            val provider = createBasemapProvider(
                stubOfflineSource(TileAddress(5, 17, 11) to MVT_BYTES),
                stubPolicy(isOnline = true),
                server.url("/").toString().trimEnd('/'),
                dispatcher
            )
            val browsed = TileCoordinate(5, 1L, 1L)
            provider.loadTile(browsed)
            val local = provider.forPictures { true }
            assertThat(local.loadTile(TileCoordinate(5, 17L, 11L))).isEqualTo(MVT_BYTES)
            assertThat(local.loadTile(browsed)).isEqualTo(MVT_BYTES)
            val missing = runCatching { local.loadTile(TileCoordinate(5, 2L, 2L)) }.exceptionOrNull()
            assertThat(missing).isInstanceOf(TileUnavailableException::class.java)
            assertThat(server.requestCount).isEqualTo(1)
        } finally {
            server.close()
        }
    }

    @Test
    fun aPictureThatBecomesLocalWhileWaitingForNetworkPolicySendsNoTileRequest() = runTest {
        val waiting = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val policy = object : TileNetworkPolicy by stubPolicy(isOnline = true) {
            override suspend fun awaitDecision(purpose: TileNetworkPurpose): TileNetworkDecision {
                waiting.complete(Unit)
                resume.await()
                return decide(purpose)
            }
        }
        val server = MockWebServer().apply {
            enqueue(MockResponse.Builder().body(Buffer().write(MVT_BYTES)).build())
            start()
        }
        try {
            val provider = createBasemapProvider(
                stubOfflineSource(),
                policy,
                server.url("/").toString().trimEnd('/'),
                StandardTestDispatcher(testScheduler)
            )
            var local = false
            val picture = provider.forPictures { local }
            val tile = TileCoordinate(5, 1L, 1L)
            val pending = async { runCatching { picture.loadTile(tile) }.exceptionOrNull() }
            waiting.await()
            local = true
            resume.complete(Unit)
            assertThat(pending.await()).isInstanceOf(TileUnavailableException::class.java)
            assertThat(runCatching { picture.loadTile(tile) }.exceptionOrNull())
                .isInstanceOf(TileUnavailableException::class.java)
            assertThat(server.requestCount).isEqualTo(0)
            local = false
            assertThat(picture.loadTile(tile)).isEqualTo(MVT_BYTES)
            assertThat(server.requestCount).isEqualTo(1)
        } finally {
            server.close()
        }
    }

    @Test
    fun aTileFetchedForAPictureIsNotOfferedForKeepingNearAHike() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val server = MockWebServer().apply {
            this.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse =
                    MockResponse.Builder().code(200).body(Buffer().write(MVT_BYTES)).build()
            }
            start()
        }
        try {
            val offered = mutableListOf<KeptTileKey>()
            val policy = stubPolicy(isOnline = true)
            val archives = createArchivesManager(policy, server.url("/").toString().trimEnd('/'), dispatcher)
            val provider = createBasemapProvider(
                stubOfflineSource(),
                policy,
                archives,
                dispatcher,
                offeringTo(offered)
            )

            assertThat(provider.forPictures().loadTile(TileCoordinate(5, 1L, 1L))).isEqualTo(MVT_BYTES)
            assertThat(offered).isEmpty()

            provider.loadTile(TileCoordinate(5, 2L, 2L))
            assertThat(offered).hasSize(1)
        } finally {
            server.close()
        }
    }

    @Test
    fun vectorZoomResolutionAndPoiKindsMatchOfflineExtraDetailContract() {
        assertThat(resolveOpenHikesVectorZooms(false, 15, offlineBasemapMaxZoom = 14, offlineExtrasMaxZoom = 14))
            .isEqualTo(14 to 14)
        assertThat(resolveOpenHikesVectorZooms(false, 15, offlineBasemapMaxZoom = 15, offlineExtrasMaxZoom = 15))
            .isEqualTo(15 to 15)
        assertThat(resolveOpenHikesVectorZooms(true, 15, offlineBasemapMaxZoom = 14, offlineExtrasMaxZoom = 14))
            .isEqualTo(15 to 15)

        assertThat(OpenHikesPoiStyle.PRIMARY_KINDS).containsAtLeast("drinking_water", "toilets", "alpine_hut")
        // Toilets keep this zoom until the archive says which of them are open to everyone (#588).
        assertThat(PRIMARY_POIS_MIN_ZOOM).isEqualTo(14f)
    }

    @Test
    fun poiLayersMatchEachKindOnce() {
        // The icon and ink `match`es branch on PRIMARY_KINDS' and SUMMIT_KINDS' groups: MapLibre
        // refuses a layer whose `match` names a kind twice, and the map loses all its POIs.
        assertThat(OpenHikesPoiStyle.PRIMARY_KINDS).containsNoDuplicates()
        assertThat(OpenHikesPoiStyle.SUMMIT_KINDS).containsNoDuplicates()
        // Nor is any kind drawn by two POI layers, with two marks on one point.
        assertThat(OpenHikesPoiStyle.PRIMARY_KINDS + OpenHikesPoiStyle.SUMMIT_KINDS)
            .containsNoDuplicates()
    }

    /** Ground browsed before is held, also where the server had nothing; one further out is not enough. */
    @Test
    fun aTileIsHeldFromADownloadAHikeOrTheMapAtItsOwnZoomOnly() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val server = MockWebServer().apply {
            enqueue(MockResponse.Builder().body(Buffer().write(MVT_BYTES)).build())
            enqueue(MockResponse.Builder().code(204).build())
            start()
        }
        try {
            val downloaded = TileAddress(5, 17, 11)
            val policy = SwitchedPolicy(isOnline = true)
            val baseUrl = server.url("/").toString().trimEnd('/')
            val provider =
                createBasemapProvider(stubOfflineSource(downloaded to MVT_BYTES), policy, baseUrl, dispatcher)
            provider.loadTile(TileCoordinate(14, 8_587L, 5_548L))
            provider.loadTile(TileCoordinate(14, 8_588L, 5_548L))
            policy.setOnline(false)

            assertThat(provider.holds(downloaded)).isTrue()
            assertThat(provider.holds(TileAddress(14, 8_587, 5_548))).isTrue()
            assertThat(provider.holds(TileAddress(14, 8_588, 5_548))).isTrue()
            assertThat(provider.holds(TileAddress(14, 8_589, 5_548))).isFalse()
            assertThat(provider.holds(TileAddress(15, 17_174, 11_096))).isFalse()
        } finally {
            server.close()
        }
    }

    private fun TestScope.createBasemapProvider(
        offlineSource: OfflineTileArchiveSource,
        policy: TileNetworkPolicy,
        serverBaseUrl: String,
        dispatcher: CoroutineDispatcher
    ): OpenHikesBasemapTileProvider = createBasemapProvider(
        offlineSource,
        policy,
        createArchivesManager(policy, serverBaseUrl, dispatcher),
        dispatcher
    )

    private fun TestScope.createArchivesManager(
        policy: TileNetworkPolicy,
        serverBaseUrl: String,
        dispatcher: CoroutineDispatcher
    ) = VectorTileArchivesManager(
        manifestDataSource = object : VectorTileManifestDataSource {
            override suspend fun fetchManifest(): VectorTileArchiveManifest = error("Unused in test")
        },
        tileNetworkPolicy = policy,
        clock = TestClock(),
        serverBaseUrl = serverBaseUrl,
        stateFile = File(tempFolder.root, "archives-${System.nanoTime()}.json"),
        ioDispatcher = dispatcher,
        applicationScope = backgroundScope
    )

    private fun offeringTo(offered: MutableList<KeptTileKey>) = object : KeptVectorTiles {
        override fun offer(key: KeptTileKey, bytes: ByteArray) {
            offered += key
        }

        override suspend fun read(key: KeptTileKey): ByteArray? = null
    }

    private fun TestScope.createBasemapProvider(
        offlineSource: OfflineTileArchiveSource,
        policy: TileNetworkPolicy,
        archivesManager: VectorTileArchivesManager,
        dispatcher: CoroutineDispatcher,
        keptTiles: KeptVectorTiles = KeptVectorTiles.None
    ): OpenHikesBasemapTileProvider {
        val networkClient = VectorTileNetworkClient(
            okHttpClient = OkHttpClient(),
            archivesManager = archivesManager,
            tileNetworkPolicy = policy,
            browsedTiles = BrowsedVectorTiles(File(tempFolder.root, "browsed"), TestClock()),
            clock = TestClock(),
            ioDispatcher = dispatcher,
            applicationScope = backgroundScope
        )
        return OpenHikesBasemapTileProvider(offlineSource, networkClient, keptTiles)
    }

    private fun stubOfflineSource(vararg tiles: Pair<TileAddress, ByteArray>): OfflineTileArchiveSource {
        val map = tiles.toMap()
        return object : OfflineTileArchiveSource {
            override val archiveRevision: StateFlow<Long> = MutableStateFlow(1L)
            override val maximumBasemapZoom: StateFlow<Int> = MutableStateFlow(14)
            override val maximumExtrasZoom: StateFlow<Int> = MutableStateFlow(14)
            override fun readBasemapTile(address: TileAddress): ByteArray? = map[address]
            override fun readExtrasTile(address: TileAddress): ByteArray? = null
            override fun containsTile(address: TileAddress): Boolean = address in map
        }
    }

    private fun stubPolicy(isOnline: Boolean): TileNetworkPolicy = SwitchedPolicy(isOnline)

    private class SwitchedPolicy(isOnline: Boolean) : TileNetworkPolicy {
        override val conditions = MutableStateFlow(TileNetworkConditions(isOnline = isOnline))
        override val allowsInteractiveRequests = MutableStateFlow(isOnline)

        override fun decide(purpose: TileNetworkPurpose): TileNetworkDecision =
            TileNetworkPolicyEvaluator.evaluate(purpose, conditions.value)

        fun setOnline(isOnline: Boolean) {
            conditions.value = TileNetworkConditions(isOnline = isOnline)
            allowsInteractiveRequests.value = isOnline
        }
    }

    private companion object {
        val MOVED_MANIFEST = VectorTileArchiveManifest(
            version = VectorTileArchiveManifest.CURRENT_VERSION,
            revision = 1_000,
            basemaps = listOf(
                VectorTileArchiveManifest.BasemapArchive("planet-20261220", schema = 4, maximumZoom = 15)
            ),
            extras = emptyList()
        )

        /** A real MVT covering its tile with earth, so a tile cut from it decodes. */
        val MVT_BYTES: ByteArray = MapboxVectorTile.encode(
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
    }
}
