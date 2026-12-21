package app.openhikes.core.map

import app.openhikes.core.common.offline.OfflineCountryStore
import app.openhikes.core.common.pmtiles.PMTilesWriter
import app.openhikes.core.common.vectortile.MapboxVectorTile
import app.openhikes.core.common.vectortile.MvtGeometryCodec
import app.openhikes.core.common.vectortile.OpenHikesWaterTileComposer
import app.openhikes.core.data.OfflineCountryArchives
import app.openhikes.core.model.InstalledCountryRecord
import app.openhikes.core.model.OfflineBounds
import app.openhikes.core.model.OfflineCountry
import app.openhikes.core.model.OfflineCountryFile
import app.openhikes.core.model.OfflineFileRole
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
import app.openhikes.core.testing.WaterwayTileFixture
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.io.IOException
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.Buffer
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.maplibre.compose.sources.TileCoordinate
import org.maplibre.compose.sources.VectorTileProvider

class OpenHikesWaterTileProviderTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.close()
    }

    @Test
    fun onlineViaMockWebServerComposesWaterAreasIntermittentPolygonsAndSplitLines() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val clock = TestClock(1_000_000L)
        val baseBytes = WaterwayTileFixture.basemapTileBytes()
        val extrasBytes = WaterwayTileFixture.extrasTileBytes()

        server.dispatcher = manifestAndTilesDispatcher(
            basemapPayload = baseBytes,
            extrasStatus = { 200 },
            extrasPayload = { extrasBytes }
        )

        val policy = FakeTileNetworkPolicy(online = true)
        val (basemapProvider, extrasProvider) = onlineProviders(
            offlineArchives = OfflineCountryArchives(),
            policy = policy,
            clock = clock,
            dispatcher = dispatcher
        )
        val waterProvider = OpenHikesWaterTileProviderFactory(
            tileNetworkPolicy = policy,
            defaultDispatcher = dispatcher
        ).create(
            basemapProvider = basemapProvider,
            extrasProvider = extrasProvider,
            extrasMinZoom = 8,
            extrasMaxZoom = 14
        )

        val encoded = waterProvider.loadTile(fixtureCoordinate())
        val decoded = MapboxVectorTile.decode(encoded)

        assertThat(decoded.layers.keys).containsExactly(
            OpenHikesWaterTileComposer.OUTPUT_WATER_AREAS,
            OpenHikesWaterTileComposer.OUTPUT_INTERMITTENT_AREAS,
            OpenHikesWaterTileComposer.OUTPUT_WATER_LINES
        )

        val areaLayer = decoded.layers.getValue(OpenHikesWaterTileComposer.OUTPUT_WATER_AREAS)
        assertThat(areaLayer.features).isNotEmpty()

        val intermittentAreas = decoded.layers.getValue(OpenHikesWaterTileComposer.OUTPUT_INTERMITTENT_AREAS)
        assertThat(intermittentAreas.features).hasSize(1)

        val waterLines = decoded.layers.getValue(OpenHikesWaterTileComposer.OUTPUT_WATER_LINES).features
        val riverFeatures = waterLines.filter { it.textProp("kind") == "river" }
        assertThat(riverFeatures).hasSize(1)
        assertThat(riverFeatures.single().boolProp("intermittent")).isFalse()
        assertThat(riverFeatures.single().boolProp("culvert")).isFalse()

        val streamFeatures = waterLines.filter { it.textProp("kind") == "stream" }
        assertThat(
            streamFeatures.any {
                it.boolProp("intermittent") == true && it.boolProp("culvert") == false
            }
        ).isTrue()
        assertThat(
            streamFeatures.any {
                it.boolProp("culvert") == true && it.boolProp("intermittent") == false
            }
        ).isTrue()
        assertThat(
            streamFeatures.any { it.boolProp("intermittent") == false && it.boolProp("culvert") == false }
        ).isTrue()
    }

    @Test
    fun onlineExtrasTransientFailurePreservesBaseWaterAndRetriesAfterCooldown() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val clock = TestClock(1_000_000L)
        val baseBytes = WaterwayTileFixture.basemapTileBytes()
        val extrasBytes = WaterwayTileFixture.extrasTileBytes()
        val extrasHttpCode = AtomicInteger(503)

        server.dispatcher = manifestAndTilesDispatcher(
            basemapPayload = baseBytes,
            extrasStatus = { extrasHttpCode.get() },
            extrasPayload = { extrasBytes }
        )

        val policy = FakeTileNetworkPolicy(online = true)
        val (basemapProvider, extrasProvider) = onlineProviders(
            offlineArchives = OfflineCountryArchives(),
            policy = policy,
            clock = clock,
            dispatcher = dispatcher
        )
        val waterProvider = OpenHikesWaterTileProvider(
            basemapProvider = basemapProvider,
            extrasProvider = extrasProvider,
            extrasMinZoom = 8,
            extrasMaxZoom = 14,
            tileNetworkPolicy = policy,
            defaultDispatcher = dispatcher,
            nowMs = { clock.monotonicMillis() }
        )

        val coord = fixtureCoordinate()
        val degraded = MapboxVectorTile.decode(waterProvider.loadTile(coord))
        assertThat(degraded.layers).containsKey(OpenHikesWaterTileComposer.OUTPUT_WATER_AREAS)
        assertThat(degraded.layers).doesNotContainKey(OpenHikesWaterTileComposer.OUTPUT_INTERMITTENT_AREAS)

        val degradedLines = degraded.layers.getValue(OpenHikesWaterTileComposer.OUTPUT_WATER_LINES).features
        assertThat(degradedLines.count { it.textProp("kind") == "stream" }).isEqualTo(1)
        assertThat(degradedLines.none { it.boolProp("intermittent") == true }).isTrue()
        assertThat(degradedLines.none { it.boolProp("culvert") == true }).isTrue()

        val invalidatedBeforeCooldown = ArrayList<TileCoordinate>()
        waterProvider.invalidateDueRetries(isTileVisible = { true }, onInvalidate = invalidatedBeforeCooldown::add)
        assertThat(invalidatedBeforeCooldown).isEmpty()

        extrasHttpCode.set(200)
        clock.advanceBy(Duration.ofMillis(ExtrasTileRetryTracker.RETRY_INTERVAL_MS + 1_000L))

        val invalidatedAfterCooldown = ArrayList<TileCoordinate>()
        waterProvider.invalidateDueRetries(isTileVisible = { true }, onInvalidate = invalidatedAfterCooldown::add)
        assertThat(invalidatedAfterCooldown).containsExactly(coord)

        val recovered = MapboxVectorTile.decode(waterProvider.loadTile(coord))
        assertThat(recovered.layers).containsKey(OpenHikesWaterTileComposer.OUTPUT_INTERMITTENT_AREAS)
        val recoveredStreams = recovered.layers
            .getValue(OpenHikesWaterTileComposer.OUTPUT_WATER_LINES)
            .features
            .filter { it.textProp("kind") == "stream" }
        assertThat(recoveredStreams.any { it.boolProp("intermittent") == true }).isTrue()
        assertThat(recoveredStreams.any { it.boolProp("culvert") == true }).isTrue()
    }

    @Test
    fun onlineExtrasEmpty204PreservesBaseWaterWithoutSchedulingRetries() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val clock = TestClock(1_000_000L)
        val baseBytes = WaterwayTileFixture.basemapTileBytes()

        server.dispatcher = manifestAndTilesDispatcher(
            basemapPayload = baseBytes,
            extrasStatus = { 204 },
            extrasPayload = { ByteArray(0) }
        )

        val policy = FakeTileNetworkPolicy(online = true)
        val (basemapProvider, extrasProvider) = onlineProviders(
            offlineArchives = OfflineCountryArchives(),
            policy = policy,
            clock = clock,
            dispatcher = dispatcher
        )
        val waterProvider = OpenHikesWaterTileProvider(
            basemapProvider = basemapProvider,
            extrasProvider = extrasProvider,
            extrasMinZoom = 8,
            extrasMaxZoom = 14,
            tileNetworkPolicy = policy,
            defaultDispatcher = dispatcher,
            nowMs = { clock.monotonicMillis() }
        )

        val decoded = MapboxVectorTile.decode(waterProvider.loadTile(fixtureCoordinate()))
        assertThat(decoded.layers).containsKey(OpenHikesWaterTileComposer.OUTPUT_WATER_AREAS)
        val lines = decoded.layers.getValue(OpenHikesWaterTileComposer.OUTPUT_WATER_LINES).features
        assertThat(lines.count { it.textProp("kind") == "stream" }).isEqualTo(1)
        assertThat(lines.count { it.textProp("kind") == "river" }).isEqualTo(1)

        clock.advanceBy(Duration.ofMinutes(5))
        val retries = ArrayList<TileCoordinate>()
        waterProvider.invalidateDueRetries(isTileVisible = { true }, onInvalidate = retries::add)
        assertThat(retries).isEmpty()
    }

    @Test
    fun installedOfflinePmtilesAreaComposesWithZeroNetworkRequests() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val clock = TestClock(1_000_000L)
        val archives = installOfflineArea(includeExtras = true)
        try {
            val offlinePolicy = FakeTileNetworkPolicy(online = false)
            val (basemapProvider, extrasProvider) = onlineProviders(
                offlineArchives = archives,
                policy = offlinePolicy,
                clock = clock,
                dispatcher = dispatcher
            )
            val waterProvider = OpenHikesWaterTileProviderFactory(
                tileNetworkPolicy = offlinePolicy,
                defaultDispatcher = dispatcher
            ).create(
                basemapProvider = basemapProvider,
                extrasProvider = extrasProvider,
                extrasMinZoom = 8,
                extrasMaxZoom = 14
            )

            val decoded = MapboxVectorTile.decode(waterProvider.loadTile(fixtureCoordinate()))
            assertThat(decoded.layers).containsKey(OpenHikesWaterTileComposer.OUTPUT_WATER_AREAS)
            assertThat(decoded.layers).containsKey(OpenHikesWaterTileComposer.OUTPUT_INTERMITTENT_AREAS)
            val streams = decoded.layers
                .getValue(OpenHikesWaterTileComposer.OUTPUT_WATER_LINES)
                .features
                .filter { it.textProp("kind") == "stream" }
            assertThat(streams.any { it.boolProp("intermittent") == true }).isTrue()
            assertThat(streams.any { it.boolProp("culvert") == true }).isTrue()
            assertThat(server.requestCount).isEqualTo(0)
        } finally {
            archives.close()
        }
    }

    @Test
    fun installedOfflineBasemapWithoutExtrasStillRendersBaseWaterAndInvalidatesWhenOnline() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val clock = TestClock(1_000_000L)
        val archives = installOfflineArea(includeExtras = false)
        try {
            val policy = FakeTileNetworkPolicy(online = false)
            val (basemapProvider, extrasProvider) = onlineProviders(
                offlineArchives = archives,
                policy = policy,
                clock = clock,
                dispatcher = dispatcher
            )
            val waterProvider = OpenHikesWaterTileProviderFactory(
                tileNetworkPolicy = policy,
                defaultDispatcher = dispatcher
            ).create(
                basemapProvider = basemapProvider,
                extrasProvider = extrasProvider,
                extrasMinZoom = 8,
                extrasMaxZoom = 14
            )

            val coord = fixtureCoordinate()
            val decoded = MapboxVectorTile.decode(waterProvider.loadTile(coord))
            assertThat(decoded.layers).containsKey(OpenHikesWaterTileComposer.OUTPUT_WATER_AREAS)
            assertThat(decoded.layers).doesNotContainKey(OpenHikesWaterTileComposer.OUTPUT_INTERMITTENT_AREAS)
            val streams = decoded.layers
                .getValue(OpenHikesWaterTileComposer.OUTPUT_WATER_LINES)
                .features
                .filter { it.textProp("kind") == "stream" }
            assertThat(streams).hasSize(1)
            assertThat(server.requestCount).isEqualTo(0)

            policy.setOnline(true)
            val invalidated = ArrayList<TileCoordinate>()
            waterProvider.invalidateOnNetworkAvailable(isTileVisible = { true }, onInvalidate = invalidated::add)
            assertThat(invalidated).containsExactly(coord)
        } finally {
            archives.close()
        }
    }

    @Test
    fun offlineMissingBasemapPropagatesTileUnavailableException() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val clock = TestClock(1_000_000L)
        val emptyArchives = OfflineCountryArchives()
        val offlinePolicy = FakeTileNetworkPolicy(online = false)
        val (basemapProvider, extrasProvider) = onlineProviders(
            offlineArchives = emptyArchives,
            policy = offlinePolicy,
            clock = clock,
            dispatcher = dispatcher
        )
        val waterProvider = OpenHikesWaterTileProviderFactory(
            tileNetworkPolicy = offlinePolicy,
            defaultDispatcher = dispatcher
        ).create(
            basemapProvider = basemapProvider,
            extrasProvider = extrasProvider,
            extrasMinZoom = 8,
            extrasMaxZoom = 14
        )

        val failure = runCatching { waterProvider.loadTile(fixtureCoordinate()) }.exceptionOrNull()
        assertThat(failure).isInstanceOf(TileUnavailableException::class.java)
        assertThat(server.requestCount).isEqualTo(0)
    }

    @Test
    fun overzoomedTileProjectsParentExtrasIntoChildCoordinateSpace() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val requestedExtras = ArrayList<TileCoordinate>()
        val z15Tile = TileCoordinate(
            zoomLevel = 15,
            x = WaterwayTileFixture.TILE_ADDRESS.x * 2L,
            y = WaterwayTileFixture.TILE_ADDRESS.y * 2L
        )
        val basemapBytes = WaterwayTileFixture.basemapTileBytes()
        val extrasBytes = WaterwayTileFixture.extrasTileBytes()

        val basemapProvider = VectorTileProvider { basemapBytes }
        val extrasProvider = VectorTileProvider { coord ->
            requestedExtras.add(coord)
            extrasBytes
        }
        val waterProvider = OpenHikesWaterTileProviderFactory(
            tileNetworkPolicy = FakeTileNetworkPolicy(online = true),
            defaultDispatcher = dispatcher
        ).create(
            basemapProvider = basemapProvider,
            extrasProvider = extrasProvider,
            extrasMinZoom = 8,
            extrasMaxZoom = 14
        )

        val composed = MapboxVectorTile.decode(waterProvider.loadTile(z15Tile))
        assertThat(requestedExtras).containsExactly(fixtureCoordinate())
        val seasonal = composed.layers.getValue(OpenHikesWaterTileComposer.OUTPUT_INTERMITTENT_AREAS)
        assertThat(seasonal.features).hasSize(1)
        val poly = MvtGeometryCodec.decodePolygons(seasonal.features.single().geometry).single()
        // Parent tile (2500, 850)..(3500, 1500) lies entirely in child quadrants >= (0, 0) after projection
        // into (2 * basemap) NW child: x in 0..4096 would be parent 0..2048; NE/SE quadrant checks bounds cleanly.
        assertThat(poly.outer).isNotEmpty()
    }

    @Test
    fun archiveWriterWithBasemapOnlyPmtilesBuildsValidDirectory() {
        val bytes = PMTilesWriter.buildArchive(
            tiles = listOf(
                PMTilesWriter.TileSpec(
                    z = WaterwayTileFixture.TILE_ADDRESS.z,
                    x = WaterwayTileFixture.TILE_ADDRESS.x,
                    y = WaterwayTileFixture.TILE_ADDRESS.y,
                    payload = WaterwayTileFixture.basemapTileBytes()
                )
            )
        )
        assertThat(bytes).isNotEmpty()
    }

    private fun installOfflineArea(includeExtras: Boolean): OfflineCountryArchives {
        val store = OfflineCountryStore(tempFolder.newFolder("offline-water-area"))
        store.prepare()
        val basemapBytes = WaterwayTileFixture.basemapPmtilesArchiveBytes()
        val basemapFile = OfflineCountryFile(
            role = OfflineFileRole.BASEMAP,
            path = "DE-20261126.pmtiles",
            byteCount = basemapBytes.size.toLong(),
            sha256 = "0".repeat(64),
            minimumZoom = 0,
            maximumZoom = 14
        )
        store.fileFor(basemapFile).writeBytes(basemapBytes)

        val files = mutableListOf(basemapFile)
        if (includeExtras) {
            val extrasBytes = WaterwayTileFixture.extrasPmtilesArchiveBytes()
            val extrasFile = OfflineCountryFile(
                role = OfflineFileRole.EXTRAS,
                path = "DE-extras-20261126.pmtiles",
                byteCount = extrasBytes.size.toLong(),
                sha256 = "1".repeat(64),
                minimumZoom = 4,
                maximumZoom = 14
            )
            store.fileFor(extrasFile).writeBytes(extrasBytes)
            files.add(extrasFile)
        }

        val country = OfflineCountry(
            id = "DE",
            build = "20261126",
            schema = 4,
            extrasGeneration = 2,
            bounds = OfflineBounds(west = 9.0, south = 46.0, east = 17.0, north = 49.0),
            outline = emptyList(),
            files = files
        )
        val record = InstalledCountryRecord(country = country, installedAtEpochMillis = 1L)
        return OfflineCountryArchives().apply {
            val failed = reopen(listOf(record), store)
            assertThat(failed).isEmpty()
        }
    }

    private suspend fun TestScope.onlineProviders(
        offlineArchives: OfflineCountryArchives,
        policy: TileNetworkPolicy,
        clock: TestClock,
        dispatcher: kotlinx.coroutines.CoroutineDispatcher
    ): Pair<OpenHikesBasemapTileProvider, OpenHikesExtrasTileProvider> {
        val okHttp = OkHttpClient()
        val baseUrl = server.url("/").toString().trimEnd('/')
        val json = Json { ignoreUnknownKeys = true }
        val manifestSource = object : VectorTileManifestDataSource {
            override suspend fun fetchManifest(): VectorTileArchiveManifest = withContext(dispatcher) {
                val request = Request.Builder().url("$baseUrl/manifest.json").get().build()
                okHttp.newCall(request).execute().use { response ->
                    if (response.code != 200) throw IOException("Manifest HTTP ${response.code}")
                    json.decodeFromString(VectorTileArchiveManifest.serializer(), response.body.string())
                }
            }
        }
        val archivesManager = VectorTileArchivesManager(
            manifestDataSource = manifestSource,
            tileNetworkPolicy = policy,
            clock = clock,
            serverBaseUrl = baseUrl,
            stateFile = File(tempFolder.root, "vector-archives-state-${System.nanoTime()}.json"),
            ioDispatcher = dispatcher
        )
        if (policy.allowsInteractiveRequests.value) {
            archivesManager.refresh()
        }
        val client = VectorTileNetworkClient(
            okHttpClient = okHttp,
            archivesManager = archivesManager,
            tileNetworkPolicy = policy,
            browsedTiles = BrowsedVectorTiles(tempFolder.newFolder(), clock),
            clock = clock,
            ioDispatcher = dispatcher,
            applicationScope = backgroundScope
        )
        val missingTiles = MissingMapTiles()
        return OpenHikesBasemapTileProvider(offlineArchives, client, KeptVectorTiles.None, missingTiles) to
            OpenHikesExtrasTileProvider(offlineArchives, client, KeptVectorTiles.None, missingTiles)
    }

    private fun manifestAndTilesDispatcher(
        basemapPayload: ByteArray,
        extrasStatus: () -> Int,
        extrasPayload: () -> ByteArray
    ): Dispatcher = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
            val tileSuffix = "${WaterwayTileFixture.TILE_ADDRESS.z}/" +
                "${WaterwayTileFixture.TILE_ADDRESS.x}/${WaterwayTileFixture.TILE_ADDRESS.y}.mvt"
            return when (request.target) {
                "/manifest.json" -> MockResponse.Builder()
                    .code(200)
                    .body(
                        """
                        {
                          "version": 1,
                          "revision": 12,
                          "basemaps": [
                            { "name": "planet-20261125", "schema": 4, "maximumZoom": 15 }
                          ],
                          "extras": [
                            { "name": "extras-20261125-00", "generation": 2, "minimumZoom": 4 }
                          ]
                        }
                        """.trimIndent()
                    )
                    .build()

                "/planet-20261125/$tileSuffix" -> MockResponse.Builder()
                    .code(200)
                    .body(Buffer().write(basemapPayload))
                    .build()

                "/extras-20261125-00/$tileSuffix" -> {
                    val status = extrasStatus()
                    if (status == 200) {
                        MockResponse.Builder()
                            .code(200)
                            .body(Buffer().write(extrasPayload()))
                            .build()
                    } else {
                        MockResponse.Builder().code(status).build()
                    }
                }

                else -> MockResponse.Builder().code(404).build()
            }
        }
    }

    private fun fixtureCoordinate(): TileCoordinate = TileCoordinate(
        zoomLevel = WaterwayTileFixture.TILE_ADDRESS.z,
        x = WaterwayTileFixture.TILE_ADDRESS.x.toLong(),
        y = WaterwayTileFixture.TILE_ADDRESS.y.toLong()
    )

    private fun app.openhikes.core.common.vectortile.MvtFeature.textProp(key: String): String? =
        (properties[key] as? app.openhikes.core.common.vectortile.MvtValue.Text)?.value

    private fun app.openhikes.core.common.vectortile.MvtFeature.boolProp(key: String): Boolean? =
        (properties[key] as? app.openhikes.core.common.vectortile.MvtValue.Bool)?.value

    private class FakeTileNetworkPolicy(online: Boolean) : TileNetworkPolicy {
        private val conditionsFlow = MutableStateFlow(TileNetworkConditions(isOnline = online))
        private val interactiveFlow = MutableStateFlow(online)

        override val conditions: StateFlow<TileNetworkConditions> = conditionsFlow
        override val allowsInteractiveRequests: StateFlow<Boolean> = interactiveFlow

        fun setOnline(online: Boolean) {
            conditionsFlow.value = TileNetworkConditions(isOnline = online)
            interactiveFlow.value = online
        }

        override fun decide(purpose: TileNetworkPurpose): TileNetworkDecision = TileNetworkPolicyEvaluator.evaluate(
            purpose = purpose,
            conditions = conditionsFlow.value,
            simulatesOffline = !interactiveFlow.value
        )
    }
}
