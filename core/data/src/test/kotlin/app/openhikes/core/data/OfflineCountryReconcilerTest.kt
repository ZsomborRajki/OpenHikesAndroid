package app.openhikes.core.data

import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.offline.OfflineCountryDigest
import app.openhikes.core.common.offline.OfflineCountryStore
import app.openhikes.core.common.offline.OfflineStoreList
import app.openhikes.core.common.places.PlaceSquareFile
import app.openhikes.core.common.routing.TrailGraphSquareFile
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeListSort
import app.openhikes.core.model.InstalledCountryRecord
import app.openhikes.core.model.OfflineBounds
import app.openhikes.core.model.OfflineCountriesState
import app.openhikes.core.model.OfflineCountry
import app.openhikes.core.model.OfflineCountryDownload
import app.openhikes.core.model.OfflineCountryFile
import app.openhikes.core.model.OfflineCountryManifest
import app.openhikes.core.model.OfflineDownloadPhase
import app.openhikes.core.model.OfflineFileRole
import app.openhikes.core.model.OfflineHoldingsState
import app.openhikes.core.model.PlaceSearchBox
import app.openhikes.core.model.PlaceSquare
import app.openhikes.core.model.PlaceSquareGrid
import app.openhikes.core.model.RouteColoring
import app.openhikes.core.model.TileNetworkConditions
import app.openhikes.core.model.TileNetworkDecision
import app.openhikes.core.model.TileNetworkPolicyEvaluator
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.model.TrailGraphRegion
import app.openhikes.core.model.TrailGraphSquareGrid
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.UserSettings
import app.openhikes.core.model.WalkShareLayout
import app.openhikes.core.network.OfflineCountryServer
import app.openhikes.core.network.OfflineFileTransferStatus
import app.openhikes.core.network.TileNetworkPolicy
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.pmtiles.PMTilesWriter
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * An area's trail graph and places: files every download takes with no switch, which an area
 * installed before its build listed them brings, and only them, at the next read of the catalog.
 */
class OfflineCountryReconcilerTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val ljubljana = GeoCoordinate(latitude = 46.05, longitude = 14.5)
    private val ljubljanaRegion = TrailGraphSquareGrid.regionContaining(ljubljana)
    private val ljubljanaSquare = PlaceSquareGrid.squaresCovering(
        PlaceSearchBox(south = ljubljana.latitude, west = ljubljana.longitude, north = 46.06, east = 14.51)
    ).single()
    private val farSquare = PlaceSquare(row = ljubljanaSquare.row, column = ljubljanaSquare.column + 3)

    private val basemap = PMTilesWriter.buildArchive(
        tiles = listOf(PMTilesWriter.TileSpec(z = 14, x = 8852, y = 5824, payload = "si-z14".encodeToByteArray()))
    )
    private val detail = PMTilesWriter.buildArchive(
        tiles = listOf(PMTilesWriter.TileSpec(z = 15, x = 17_704, y = 11_648, payload = "si-z15".encodeToByteArray()))
    )
    private val pathSquare = TrailGraphSquareFile(
        ways = listOf(
            TrailGraphSquareFile.Way(
                id = 7L,
                highway = "path",
                tags = mapOf(TrailGraphSquareFile.Tag.NAME to "Pot na Rožnik"),
                nodes = listOf(
                    TrailGraphSquareFile.Node(id = 70L, latitude = 46_050_000, longitude = 14_480_000),
                    TrailGraphSquareFile.Node(id = 71L, latitude = 46_051_000, longitude = 14_481_000)
                )
            )
        )
    ).encode()
    private val placeSquare = PlaceSquareFile(
        places = listOf(
            PlaceSquareFile.Place(
                element = PlaceSquareFile.Element.NODE,
                id = 1L,
                point = PlaceSquareFile.Point(latitude = 46_053_000, longitude = 14_477_000),
                tags = mapOf("natural" to "peak", "name" to "Rožnik")
            )
        )
    ).encode()
    private val routing = routingArchive(ljubljanaRegion to pathSquare)
    private val places = placesArchive(ljubljanaSquare to placeSquare)

    @Test
    fun everyDownloadTakesTheTrailGraphAndPlacesWithBothSwitchesOff() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val slovenia = buildArea(detail = detail, routing = routing, places = places)
        val harness = createHarness(slovenia, dispatcher = dispatcher)
        val repo = harness.repository
        repo.refreshCatalog()
        repo.setIncludesDetail(false)
        repo.setIncludesElevation(false)

        repo.downloadCountry("SI")
        assertThat(repo.state.value.downloads["SI"]?.roles)
            .containsExactly(OfflineFileRole.BASEMAP, OfflineFileRole.ROUTING, OfflineFileRole.PLACES)
            .inOrder()
        assertThat(repo.runScheduledDownloadStep("SI").result).isEqualTo(OfflineDownloadExecutionResult.COMPLETED)

        assertThat(repo.state.value.installed["SI"]?.files?.map { it.role })
            .containsExactly(OfflineFileRole.BASEMAP, OfflineFileRole.ROUTING, OfflineFileRole.PLACES)
            .inOrder()
        assertThat(repo.state.value.removal("SI")).isNull()
        val trailGraph = OfflineCountryTrailGraphSquares(repo, harness.archives)
        val placeSquares = OfflineCountryPlaceSquares(repo, harness.archives)
        assertThat(trailGraph.trailGraphSquare(ljubljanaRegion)).isEqualTo(pathSquare)
        assertThat(trailGraph.trailGraphSquare(TrailGraphRegion(zoom = 12, x = 0, y = 0))).isNull()
        val found = placeSquares.placeSquares(listOf(ljubljanaSquare, farSquare))
        assertThat(found.keys).containsExactly(ljubljanaSquare)
        assertThat(found.getValue(ljubljanaSquare)).isEqualTo(placeSquare)
        harness.archives.close()
    }

    @Test
    fun installedAreaBringsItsGainedTrailGraphAndPlacesAndOnlyThemAtTheNextCatalogRead() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val mapOnly = buildArea()
        val gained = buildArea(detail = detail, routing = routing, places = places)
        val harness = createHarness(mapOnly, gained, dispatcher = dispatcher)
        harness.installOnDisk(mapOnly)

        val repo = harness.repository
        repo.start()
        repo.setIncludesDetail(true)
        repo.refreshCatalog()
        assertThat(repo.state.value.downloads).isEmpty()

        harness.server.manifest = OfflineCountryManifest(1, listOf(gained.country))
        repo.refreshCatalog()
        assertThat(repo.state.value.downloads["SI"]?.roles)
            .containsExactly(OfflineFileRole.ROUTING, OfflineFileRole.PLACES)
            .inOrder()
        assertThat(repo.state.value.isDrawn("SI")).isTrue()
        assertThat(repo.runScheduledDownloadStep("SI").result).isEqualTo(OfflineDownloadExecutionResult.COMPLETED)

        assertThat(harness.server.requestedFileNames)
            .containsExactly("SI-routing-20261117.pmtiles", "SI-places-20261117.pmtiles")
        val installed = requireNotNull(repo.state.value.installed["SI"])
        assertThat(installed.files.map { it.role })
            .containsExactly(OfflineFileRole.BASEMAP, OfflineFileRole.ROUTING, OfflineFileRole.PLACES)
            .inOrder()
        assertThat(installed.hasDetail).isFalse()
        assertThat((harness.store.readIndex() as OfflineStoreList.Holding).items.single().country)
            .isEqualTo(gained.country)
        assertThat(harness.archives.trailGraphSquare(ljubljanaRegion)).isEqualTo(pathSquare)
        assertThat(harness.archives.placeSquares(listOf(ljubljanaSquare))[ljubljanaSquare]).isEqualTo(placeSquare)
        // Extra Detail is the hiker's switch: it is only offered, never brought.
        assertThat(repo.state.value.addition("SI")?.files?.map { it.role }).containsExactly(OfflineFileRole.DETAIL)

        val relaunched = harness.newRepository()
        relaunched.start()
        relaunched.refreshCatalog()
        assertThat(relaunched.state.value.downloads).isEmpty()
        assertThat(harness.server.requestedFileNames).hasSize(2)
        harness.archives.close()
    }

    @Test
    fun gainedTrailGraphAndPlacesWaitForASettledHealthyAreaAtTheSameBuild() {
        val mapOnly = buildArea().country
        val gained = buildArea(routing = routing, places = places).country
        val reconciler = createHarness(dispatcher = StandardTestDispatcher()).reconciler
        val record = InstalledCountryRecord(country = mapOnly, installedAtEpochMillis = 1_000L)
        val ready = OfflineCountriesState(offered = listOf(gained), installed = mapOf("SI" to record))

        val brought = reconciler.findGainedMandatoryDownloads(ready).single()
        assertThat(brought.first).isEqualTo(gained)
        assertThat(brought.second.map { it.role }).containsExactly(OfflineFileRole.ROUTING, OfflineFileRole.PLACES)

        val newerBuild = buildArea(build = "20261201", routing = routing, places = places).country
        assertThat(reconciler.findGainedMandatoryDownloads(ready.copy(offered = listOf(newerBuild)))).isEmpty()
        val brokenMap = ready.copy(unopenable = mapOf("SI" to setOf(OfflineFileRole.BASEMAP)))
        assertThat(reconciler.findGainedMandatoryDownloads(brokenMap)).isEmpty()
        assertThat(reconciler.findGainedMandatoryDownloads(ready.copy(recovering = setOf("SI")))).isEmpty()
        val running = OfflineCountryDownload(
            country = gained,
            roles = listOf(OfflineFileRole.ROUTING),
            phase = OfflineDownloadPhase.DOWNLOADING
        )
        assertThat(reconciler.findGainedMandatoryDownloads(ready.copy(downloads = mapOf("SI" to running)))).isEmpty()
        val unreadable = ready.copy(holdings = OfflineHoldingsState.UNREADABLE)
        assertThat(reconciler.findGainedMandatoryDownloads(unreadable)).isEmpty()
        val alreadyHeld = ready.copy(installed = mapOf("SI" to record.copy(country = gained)))
        assertThat(reconciler.findGainedMandatoryDownloads(alreadyHeld)).isEmpty()
    }

    @Test
    fun newestBuildAnswersAndAFileHoldsSquaresPastItsAreasMapBounds() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val newerSquare = TrailGraphSquareFile(emptyList()).encode()
        val newerPlaces = PlaceSquareFile(emptyList()).encode()
        val slovenia = buildArea(routing = routing, places = places)
        val shortOfLjubljana = buildArea(
            id = "AT",
            build = "20261201",
            bounds = OfflineBounds(west = 9.5, south = 46.4, east = 17.2, north = 49.0),
            routing = routingArchive(ljubljanaRegion to newerSquare),
            places = placesArchive(ljubljanaSquare to newerPlaces)
        )
        val harness = createHarness(dispatcher = dispatcher)
        harness.installOnDisk(slovenia, shortOfLjubljana)

        harness.repository.start()

        assertThat(shortOfLjubljana.country.bounds.contains(ljubljana.longitude, ljubljana.latitude)).isFalse()
        assertThat(harness.archives.trailGraphSquare(ljubljanaRegion)).isEqualTo(newerSquare)
        assertThat(harness.archives.placeSquares(listOf(ljubljanaSquare))[ljubljanaSquare]).isEqualTo(newerPlaces)
        harness.archives.close()
    }

    private fun routingArchive(vararg squares: Pair<TrailGraphRegion, ByteArray>): ByteArray =
        PMTilesWriter.buildArchive(
            tiles = squares.map { (region, bytes) ->
                PMTilesWriter.TileSpec(z = region.zoom, x = region.x, y = region.y, payload = bytes)
            }
        )

    private fun placesArchive(vararg squares: Pair<PlaceSquare, ByteArray>): ByteArray = PMTilesWriter.buildArchive(
        tiles = squares.map { (square, bytes) ->
            PMTilesWriter.TileSpec(z = PlaceSquareGrid.ARCHIVE_ZOOM, x = square.column, y = square.row, payload = bytes)
        }
    )

    /** An area the catalog lists, with the bytes of each of its files by file name. */
    private class Area(val country: OfflineCountry, val payloads: Map<String, ByteArray>)

    @Suppress("LongParameterList")
    private fun buildArea(
        id: String = "SI",
        build: String = "20261117",
        bounds: OfflineBounds = OfflineBounds(west = 13.3, south = 45.4, east = 16.6, north = 46.9),
        detail: ByteArray? = null,
        routing: ByteArray? = null,
        places: ByteArray? = null
    ): Area {
        val archives = listOfNotNull(
            Triple(OfflineFileRole.BASEMAP, "$id-$build.pmtiles", basemap),
            detail?.let { Triple(OfflineFileRole.DETAIL, "$id-detail-$build.pmtiles", it) },
            routing?.let { Triple(OfflineFileRole.ROUTING, "$id-routing-$build.pmtiles", it) },
            places?.let { Triple(OfflineFileRole.PLACES, "$id-places-$build.pmtiles", it) }
        )
        val files = archives.map { (role, name, bytes) -> countryFile(role, name, bytes) }
        return Area(
            country = OfflineCountry(id = id, build = build, schema = 4, bounds = bounds, files = files),
            payloads = archives.associate { (_, name, bytes) -> name to bytes }
        )
    }

    private fun countryFile(role: OfflineFileRole, name: String, bytes: ByteArray): OfflineCountryFile {
        val zooms = when (role) {
            OfflineFileRole.DETAIL -> 15..15
            OfflineFileRole.ROUTING -> TrailGraphSquareGrid.REGION_ZOOM..TrailGraphSquareGrid.REGION_ZOOM
            OfflineFileRole.PLACES -> PlaceSquareGrid.ARCHIVE_ZOOM..PlaceSquareGrid.ARCHIVE_ZOOM
            else -> 0..14
        }
        return OfflineCountryFile(
            role = role,
            path = "countries/$name",
            byteCount = bytes.size.toLong(),
            sha256 = OfflineCountryDigest.sha256Hex(bytes),
            minimumZoom = zooms.first,
            maximumZoom = zooms.last
        )
    }

    /** A device whose catalog lists [listed], with a server holding the files of it and of [served]. */
    private fun createHarness(listed: Area? = null, vararg served: Area, dispatcher: CoroutineDispatcher): Harness =
        Harness(
            store = OfflineCountryStore(File(tempFolder.root, "OfflineCountries")),
            server = StubServer(
                manifest = OfflineCountryManifest(1, listOfNotNull(listed?.country)),
                payloads = (listOfNotNull(listed) + served).fold(emptyMap()) { all, area -> all + area.payloads }
            ),
            archives = OfflineCountryArchives(),
            dispatcher = dispatcher
        )

    private class Harness(
        val store: OfflineCountryStore,
        val server: StubServer,
        val archives: OfflineCountryArchives,
        val dispatcher: CoroutineDispatcher
    ) {
        private val settings = InMemorySettingsRepo()
        val reconciler = OfflineCountryReconciler(
            store = store,
            archives = archives,
            launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
            ioDispatcher = dispatcher
        )
        val repository: DefaultOfflineCountryRepository = newRepository()

        fun newRepository(): DefaultOfflineCountryRepository = DefaultOfflineCountryRepository(
            store = store,
            server = server,
            scheduler = NoOpScheduler,
            tileNetworkPolicy = OnlinePolicy,
            userSettingsRepository = settings,
            executor = OfflineCountryDownloadExecutor(store, server, OnlinePolicy, TestClock(100_000L), dispatcher),
            reconciler = reconciler,
            applicationScope = CoroutineScope(dispatcher),
            ioDispatcher = dispatcher
        )

        /** Writes [areas] into the store as installed areas holding their files, as a past launch left them. */
        fun installOnDisk(vararg areas: Area) {
            store.prepare()
            for (area in areas) {
                for (file in area.country.files) {
                    store.fileFor(file).writeBytes(area.payloads.getValue(file.fileName))
                }
            }
            store.writeInstalled(
                areas.map { InstalledCountryRecord(country = it.country, installedAtEpochMillis = 1_000L) }
            )
        }
    }

    private class StubServer(var manifest: OfflineCountryManifest, private val payloads: Map<String, ByteArray>) :
        OfflineCountryServer {
        val requestedFileNames = mutableListOf<String>()

        override suspend fun fetchManifest(): OfflineCountryManifest = manifest

        override fun fileUrl(file: OfflineCountryFile): String = "https://offline-countries.invalid/${file.fileName}"

        override suspend fun downloadFile(
            file: OfflineCountryFile,
            partialFile: File,
            destinationFile: File,
            maxBytesToTransfer: Long?,
            shouldContinue: () -> Boolean,
            onProgress: (Long) -> Unit
        ): OfflineFileTransferStatus {
            requestedFileNames.add(file.fileName)
            val bytes = payloads.getValue(file.fileName)
            destinationFile.parentFile?.mkdirs()
            destinationFile.writeBytes(bytes)
            onProgress(bytes.size.toLong())
            return OfflineFileTransferStatus.COMPLETE
        }
    }

    private object NoOpScheduler : OfflineCountryDownloadScheduler {
        override suspend fun enqueue(countryId: String) = OfflineDownloadEnqueueResult.ENQUEUED

        override suspend fun enqueueContinuation(countryId: String, delayMillis: Long, tryAtEpochMillis: Long?) =
            OfflineDownloadEnqueueResult.ENQUEUED

        override suspend fun workState(countryId: String) = OfflineDownloadWorkState.MISSING

        override suspend fun cancel(countryId: String) = Unit
    }

    private object OnlinePolicy : TileNetworkPolicy {
        private val online = TileNetworkConditions(isOnline = true)
        override val conditions: StateFlow<TileNetworkConditions> = MutableStateFlow(online)
        override val allowsInteractiveRequests: StateFlow<Boolean> = MutableStateFlow(true)
        override fun decide(purpose: TileNetworkPurpose): TileNetworkDecision =
            TileNetworkPolicyEvaluator.evaluate(purpose, online)
    }

    private class InMemorySettingsRepo : UserSettingsRepository {
        private val state = MutableStateFlow(UserSettings())
        override val userSettings: Flow<UserSettings> = state.asStateFlow()
        override suspend fun setShowsHikingRoutes(enabled: Boolean) =
            state.update { it.copy(showsHikingRoutes = enabled) }

        override suspend fun setAutoPauseEnabled(enabled: Boolean) =
            state.update { it.copy(autoPauseEnabled = enabled) }

        override suspend fun setHikeRemindersEnabled(enabled: Boolean) =
            state.update { it.copy(hikeRemindersEnabled = enabled) }

        override suspend fun setLiveUpdatesEnabled(enabled: Boolean) =
            state.update { it.copy(liveUpdatesEnabled = enabled) }

        override suspend fun setKeepScreenAwake(enabled: Boolean) = state.update { it.copy(keepScreenAwake = enabled) }
        override suspend fun setAutoSaveTilesEnabled(enabled: Boolean) =
            state.update { it.copy(autoSaveTilesEnabled = enabled) }

        override suspend fun setSavePhotosToLibrary(enabled: Boolean) =
            state.update { it.copy(savePhotosToLibrary = enabled) }

        override suspend fun setMapStyleId(styleId: String) = state.update { it.copy(mapStyleId = styleId) }
        override suspend fun useOpenHikesMap() = Unit
        override suspend fun setOfflineCountriesExtraDetail(enabled: Boolean) =
            state.update { it.copy(offlineCountriesExtraDetail = enabled) }

        override suspend fun setOfflineCountriesElevationData(enabled: Boolean) =
            state.update { it.copy(offlineCountriesElevationData = enabled) }

        override suspend fun setJunctionWarningsEnabled(enabled: Boolean) =
            state.update { it.copy(junctionWarningsEnabled = enabled) }

        override suspend fun setShowsPlacePins(enabled: Boolean) = state.update { it.copy(showsPlacePins = enabled) }
        override suspend fun setPlaceSymbolVisible(symbol: TrailPlaceSymbol, visible: Boolean) = Unit
        override suspend fun setTrailPhotosShown(shown: Boolean) = Unit

        override suspend fun setMotionAccessAsked(asked: Boolean) = Unit
        override suspend fun setMotionDisclosureAccepted(version: Int) = Unit
        override suspend fun setNotificationsDeclined(declined: Boolean) = Unit
        override suspend fun setHikeListSort(sort: HikeListSort) = state.update { it.copy(hikeListSort = sort) }
        override suspend fun setRouteColoring(coloring: RouteColoring) =
            state.update { it.copy(routeColoring = coloring) }

        override suspend fun setWalkShareLayout(layout: WalkShareLayout) =
            state.update { it.copy(walkShareLayout = layout) }

        override suspend fun setSavesHikesToHealthConnect(enabled: Boolean) =
            state.update { it.copy(savesHikesToHealthConnect = enabled) }

        override suspend fun setBackgroundTrailTrackingEnabled(enabled: Boolean) =
            state.update { it.copy(backgroundTrailTrackingEnabled = enabled) }

        override suspend fun setCommonsPhotosEnabled(enabled: Boolean) =
            state.update { it.copy(commonsPhotosEnabled = enabled) }
    }
}
