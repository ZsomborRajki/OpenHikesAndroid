package app.openhikes.core.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.OpenHikesLocalDatabase
import app.openhikes.core.model.EditedLine
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.PreparedRecording
import app.openhikes.core.model.RecordingPoint
import app.openhikes.core.model.RecordingPointFlags
import app.openhikes.core.model.RecordingPreparation
import app.openhikes.core.model.RecordingPreparationResult
import app.openhikes.core.model.RouteCheck
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteEditOutcome
import app.openhikes.core.model.RouteEditRefusal
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.RouteIndexRange
import app.openhikes.core.model.RouteTrimLine
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.model.TrailGraph
import app.openhikes.core.model.TrailGraphEdge
import app.openhikes.core.model.TrailGraphEdgeId
import app.openhikes.core.model.TrailGraphNode
import app.openhikes.core.model.TrailGraphRegion
import app.openhikes.core.model.TrailGraphSquareGrid
import app.openhikes.core.model.TrailLegOutage
import app.openhikes.core.model.toTrailRuns
import app.openhikes.core.network.RoutingGraphSquareDataSource
import app.openhikes.core.network.RoutingSquareReadResult
import app.openhikes.core.testing.FakeCommonsPhotoSource
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.TestFixtures
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class RecordingTrailMatchingPersistenceTest {
    private val fixtureJson = Json { ignoreUnknownKeys = true }
    private lateinit var portableDb: OpenHikesDatabase
    private lateinit var localDb: OpenHikesLocalDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        portableDb = Room.inMemoryDatabaseBuilder(context, OpenHikesDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        localDb = Room.inMemoryDatabaseBuilder(context, OpenHikesLocalDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        portableDb.close()
        localDb.close()
    }

    @Test
    fun finalizePersistsRawRouteAndAssemblyAndSupportsEditRevertAndLooksGood() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val repo = createRepository(dispatcher)
        val hikeId = HikeId("matched-recording-1")
        val baseMillis = 1_780_000_000_000L
        val prepared = prepareMatchedFixture(baseMillis)

        repo.createOrClaimRecordingDraft(hikeId, baseMillis, "Draft").getOrThrow()
        val finalized = repo.finalizeRecordingDraft(
            hikeId = hikeId,
            title = "Thumsee Ridge Path",
            customName = null,
            startedAtEpochMillis = baseMillis,
            endedAtEpochMillis = baseMillis + 20_000L,
            prepared = prepared
        ).getOrThrow()

        assertThat(finalized.routeEdit?.isOwedALook).isTrue()
        assertThat(finalized.routeEdit?.uncheckedCount).isEqualTo(1)

        val sources = repo.loadRouteEditSources(hikeId)!!
        assertThat(sources.raw).hasSize(3)
        assertThat(sources.raw.map { it.coordinate }).isEqualTo(TestFixtures.REVIEWABLE_TRACE)
        assertThat(sources.edit?.assembly?.checks).hasSize(1)

        val originalAssembly = sources.edit!!.assembly!!
        val gpsAssembly = originalAssembly.copy(
            checks = originalAssembly.checks.map { it.copy(choice = RouteCheck.Choice.Gps) }
        )
        val gpsLine = RouteTrimLine.measure(sources, assembly = gpsAssembly)
        val edited = EditedLine.build(
            whole = gpsLine.route,
            distances = gpsLine.distances,
            cuts = EditedLine.Cuts(),
            replacing = sources.current,
            assembly = gpsAssembly.looked
        )!!
        assertThat(repo.applyRouteEdit(hikeId, sources.current, edited)).isEqualTo(RouteEditOutcome.Saved(edited.route))

        val afterEdit = repo.observeHike(hikeId).first()!!
        assertThat(afterEdit.routeEdit?.isOwedALook).isFalse()
        assertThat(afterEdit.route.map { it.coordinate }).isEqualTo(TestFixtures.REVIEWABLE_TRACE)

        assertThat(repo.revertRouteEdit(hikeId, afterEdit.route)).isEqualTo(RouteEditOutcome.Saved(prepared.route))
        val afterRevert = repo.observeHike(hikeId).first()!!
        assertThat(afterRevert.routeEdit?.isOwedALook).isFalse()
        assertThat(afterRevert.routeEdit?.assembly?.isAsSaved).isTrue()
        assertThat(afterRevert.routeEdit?.assembly?.checks?.single()?.isChecked).isTrue()
    }

    @Test
    fun markRouteChecksLookedClearsNoticeAndRefusesStaleEdit() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val repo = createRepository(dispatcher)
        val hikeId = HikeId("matched-recording-2")
        val baseMillis = 1_780_000_000_000L
        val prepared = prepareMatchedFixture(baseMillis)

        repo.createOrClaimRecordingDraft(hikeId, baseMillis, "Draft").getOrThrow()
        val finalized = repo.finalizeRecordingDraft(
            hikeId = hikeId,
            title = "Thumsee Ridge Path",
            customName = null,
            startedAtEpochMillis = baseMillis,
            endedAtEpochMillis = baseMillis + 20_000L,
            prepared = prepared
        ).getOrThrow()
        val initialEdit = finalized.routeEdit!!

        val lookedOutcome = repo.markRouteChecksLooked(hikeId, finalized.route, initialEdit)
        assertThat(lookedOutcome).isEqualTo(RouteEditOutcome.Saved(finalized.route))

        val afterLook = repo.observeHike(hikeId).first()!!
        assertThat(afterLook.routeEdit?.isOwedALook).isFalse()
        assertThat(afterLook.route).isEqualTo(finalized.route)

        val staleOutcome = repo.markRouteChecksLooked(hikeId, finalized.route, initialEdit)
        assertThat(staleOutcome).isEqualTo(RouteEditOutcome.Refused(RouteEditRefusal.LINE_CHANGED))
    }

    @Test
    fun revertRouteEditRestoresOriginalMeasuredWalkDistanceDistinctFromRouteLength() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val repo = createRepository(dispatcher)
        val hikeId = HikeId("matched-recording-revert-distance")
        val baseMillis = 1_780_000_000_000L
        val prepared = prepareStationaryDriftMatchedFixture(baseMillis)
        assertThat(prepared.distanceMeters).isLessThan(prepared.routeLengthMeters - 5.0)

        repo.createOrClaimRecordingDraft(hikeId, baseMillis, "Draft").getOrThrow()
        repo.finalizeRecordingDraft(
            hikeId = hikeId,
            title = "Thumsee Ridge Path",
            customName = null,
            startedAtEpochMillis = baseMillis,
            endedAtEpochMillis = baseMillis + 30_000L,
            prepared = prepared
        ).getOrThrow()

        val initialWalk = repo.observeWalks(hikeId).first().single()
        assertThat(initialWalk.distanceMeters).isWithin(1e-6).of(prepared.distanceMeters)
        assertThat(initialWalk.routeDistanceMeters).isWithin(1e-6).of(prepared.routeLengthMeters)

        val sources = repo.loadRouteEditSources(hikeId)!!
        val gpsAssembly = sources.edit!!.assembly!!.let { assembly ->
            assembly.copy(checks = assembly.checks.map { it.copy(choice = RouteCheck.Choice.Gps) })
        }
        val gpsLine = RouteTrimLine.measure(sources, assembly = gpsAssembly)
        val edited = EditedLine.build(
            whole = gpsLine.route,
            distances = gpsLine.distances,
            cuts = EditedLine.Cuts(),
            replacing = sources.current,
            assembly = gpsAssembly.looked
        )!!
        assertThat(repo.applyRouteEdit(hikeId, sources.current, edited)).isEqualTo(RouteEditOutcome.Saved(edited.route))

        val afterRevert = repo.revertRouteEdit(hikeId, edited.route)
        assertThat(afterRevert).isEqualTo(RouteEditOutcome.Saved(prepared.route))

        val restoredWalk = repo.observeWalks(hikeId).first().single()
        assertThat(restoredWalk.distanceMeters).isWithin(1e-6).of(prepared.distanceMeters)
        assertThat(restoredWalk.routeDistanceMeters).isWithin(1e-6).of(prepared.routeLengthMeters)
    }

    @Test
    fun pausedMatchTogglesGpsAfterPausePersistsReopensAndRevertsWithoutPauseBridge() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val repo = createRepository(dispatcher)
        val hikeId = HikeId("paused-match-edit-revert")
        val baseMillis = 1_780_000_000_000L
        val prepared = preparePausedMatchedFixture(baseMillis)

        repo.createOrClaimRecordingDraft(hikeId, baseMillis, "Draft").getOrThrow()
        repo.finalizeRecordingDraft(
            hikeId = hikeId,
            title = "Thumsee Ridge Path",
            customName = null,
            startedAtEpochMillis = baseMillis,
            endedAtEpochMillis = baseMillis + 130_000L,
            prepared = prepared
        ).getOrThrow()

        val initialSources = repo.loadRouteEditSources(hikeId)!!
        val afterGpsAssembly = initialSources.edit!!.assembly!!.let { assembly ->
            assembly.copy(
                checks = assembly.checks.map { check ->
                    if (check.id == 1) check.copy(choice = RouteCheck.Choice.Gps) else check
                }
            )
        }
        val measured = RouteTrimLine.measure(initialSources, assembly = afterGpsAssembly)
        assertThat(measured.checkRanges).containsExactly(0, RouteIndexRange(0, 1), 1, RouteIndexRange(2, 3))
        val edited = EditedLine.build(
            whole = measured.route,
            distances = measured.distances,
            cuts = EditedLine.Cuts(),
            replacing = initialSources.current,
            assembly = afterGpsAssembly.looked
        )!!
        assertThat(repo.applyRouteEdit(hikeId, initialSources.current, edited)).isEqualTo(
            RouteEditOutcome.Saved(edited.route)
        )

        verifyPersistedAndReopenedAfterPauseEdit(repo, hikeId, prepared, edited)
        verifyRevertedPausedMatch(repo, hikeId, prepared, edited.route)
    }

    private suspend fun verifyPersistedAndReopenedAfterPauseEdit(
        repo: OfflineFirstHikeRepository,
        hikeId: HikeId,
        prepared: PreparedRecording,
        edited: EditedLine
    ) {
        val saved = repo.observeHike(hikeId).first()!!
        assertThat(saved.route.map { it.longitude }).containsExactly(12.8317, 12.8317, 12.8318, 12.8318).inOrder()
        assertThat(saved.route.map { it.timestampEpochMillis }).isEqualTo(
            prepared.rawRoute.map { it.timestampEpochMillis }
        )
        assertThat(saved.route.count { it.isPauseBoundary }).isEqualTo(1)
        assertThat(saved.route[2].isPauseBoundary).isTrue()
        assertThat(saved.route.toTrailRuns().walkedRuns).containsExactly(0..1, 2..3).inOrder()
        assertThat(saved.distanceMeters).isWithin(0.05).of(22.24)
        assertThat(RouteGeometry.routeLengthMeters(saved.route)).isWithin(0.05).of(22.24)

        val reopened = repo.loadRouteEditSources(hikeId)!!
        assertThat(reopened.current).isEqualTo(edited.route)
        assertThat(reopened.saved).isEqualTo(prepared.route)
        assertThat(reopened.raw).isEqualTo(prepared.rawRoute)
        val rebuilt = reopened.edit!!.assembly!!.line(saved = reopened.saved, raw = reopened.raw)
        assertThat(rebuilt.route).isEqualTo(edited.route)
        assertThat(rebuilt.checkRanges).containsExactly(0, RouteIndexRange(0, 1), 1, RouteIndexRange(2, 3))
    }

    private suspend fun verifyRevertedPausedMatch(
        repo: OfflineFirstHikeRepository,
        hikeId: HikeId,
        prepared: PreparedRecording,
        currentRoute: List<RouteCoordinate>
    ) {
        assertThat(repo.revertRouteEdit(hikeId, currentRoute)).isEqualTo(RouteEditOutcome.Saved(prepared.route))
        val reverted = repo.observeHike(hikeId).first()!!
        assertThat(reverted.route).isEqualTo(prepared.route)
        assertThat(reverted.distanceMeters).isWithin(1e-6).of(prepared.distanceMeters)
        val reopened = repo.loadRouteEditSources(hikeId)!!
        assertThat(reopened.current).isEqualTo(prepared.route)
        assertThat(reopened.saved).isEqualTo(prepared.route)
        assertThat(reopened.raw).isEqualTo(prepared.rawRoute)
        assertThat(reopened.edit?.original).isNull()
        assertThat(reopened.edit?.assembly?.isAsSaved).isTrue()
        assertThat(reopened.edit?.isOwedALook).isFalse()
    }

    @Test
    fun archiveTrailGraphProviderPrefetchForwardsSpeculativePolicyAndReportsCacheOutcome() = runTest {
        val observedPurposes = mutableListOf<TileNetworkPurpose>()
        var cachedGraph: TrailGraph? = null
        val squareSource = object : RoutingGraphSquareDataSource {
            override suspend fun readRegion(
                region: TrailGraphRegion,
                purpose: TileNetworkPurpose
            ): RoutingSquareReadResult {
                observedPurposes.add(purpose)
                return if (purpose == TileNetworkPurpose.SPECULATIVE) {
                    RoutingSquareReadResult.Failed(TrailLegOutage.OFFLINE)
                } else {
                    cachedGraph = TrailGraph.Empty
                    RoutingSquareReadResult.Graph(TrailGraph.Empty)
                }
            }

            override suspend fun readCachedRegion(region: TrailGraphRegion): TrailGraph? = cachedGraph
        }
        val provider = ArchiveTrailGraphProvider(
            routingSquareDataSource = squareSource,
            bundledFixtureSource = object : BundledTrailGraphFixtureSource {
                override suspend fun loadFixture(fixtureName: String): TrailGraph? = null
            },
            launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
            offlineArchives = OfflineCountryArchives(),
            defaultDispatcher = StandardTestDispatcher(testScheduler)
        )
        val coord = GeoCoordinate(47.7185, 12.8317)

        assertThat(provider.prefetchAround(coord, speculative = true)).isFalse()
        assertThat(provider.prefetchAround(coord, speculative = false)).isTrue()
        assertThat(provider.prefetchAround(coord, speculative = true)).isTrue()
        assertThat(observedPurposes).containsExactly(
            TileNetworkPurpose.SPECULATIVE,
            TileNetworkPurpose.INTERACTIVE
        ).inOrder()
    }

    @Test
    fun archiveTrailGraphProviderCachedGraphOnlyForRunsOmitsPauseTransferAndMatchesBothLegs() = runTest {
        val westStart = GeoCoordinate(47.000, 12.01)
        val westEnd = GeoCoordinate(47.001, 12.01)
        val eastStart = GeoCoordinate(47.000, 15.01)
        val eastEnd = GeoCoordinate(47.001, 15.01)
        val westTile = TrailGraphSquareGrid.regionContaining(westStart)
        val eastTile = TrailGraphSquareGrid.regionContaining(eastStart)
        val graphsByTile = mapOf(
            westTile to TrailGraph(
                nodes = listOf(
                    TrailGraphNode(1L, 46.9999, 12.0101),
                    TrailGraphNode(2L, 47.0011, 12.0101)
                ),
                edges = listOf(TrailGraphEdge(TrailGraphEdgeId(1L, 0), 1L, 2L, 133.0, name = "West Path"))
            ),
            eastTile to TrailGraph(
                nodes = listOf(
                    TrailGraphNode(3L, 46.9999, 15.0101),
                    TrailGraphNode(4L, 47.0011, 15.0101)
                ),
                edges = listOf(TrailGraphEdge(TrailGraphEdgeId(2L, 0), 3L, 4L, 133.0, name = "East Path"))
            )
        )
        val cacheConsulted = mutableListOf<TrailGraphRegion>()
        val networkConsulted = mutableListOf<TrailGraphRegion>()
        val squareSource = object : RoutingGraphSquareDataSource {
            override suspend fun readRegion(
                region: TrailGraphRegion,
                purpose: TileNetworkPurpose
            ): RoutingSquareReadResult {
                networkConsulted.add(region)
                return RoutingSquareReadResult.Failed(TrailLegOutage.OFFLINE)
            }

            override suspend fun readCachedRegion(region: TrailGraphRegion): TrailGraph? {
                cacheConsulted.add(region)
                return graphsByTile[region]
            }
        }
        val provider = ArchiveTrailGraphProvider(
            routingSquareDataSource = squareSource,
            bundledFixtureSource = object : BundledTrailGraphFixtureSource {
                override suspend fun loadFixture(fixtureName: String): TrailGraph? = null
            },
            launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
            offlineArchives = OfflineCountryArchives(),
            defaultDispatcher = StandardTestDispatcher(testScheduler)
        )

        val graph = provider.cachedGraphOnlyForRuns(
            listOf(
                listOf(westStart, westEnd),
                listOf(eastStart, eastEnd)
            )
        )

        assertThat(cacheConsulted).containsExactly(westTile, eastTile).inOrder()
        assertThat(networkConsulted).isEmpty()
        assertThat(graph?.edges?.map { it.name }).containsExactly("West Path", "East Path")
    }

    private fun preparePausedMatchedFixture(baseMillis: Long) = (
        RecordingPreparation.prepareForSave(
            points = listOf(
                RecordingPoint(47.71840, 12.83180, baseMillis, 5.0, 540.0),
                RecordingPoint(47.71850, 12.83180, baseMillis + 10_000L, 5.0, 542.0),
                RecordingPoint(
                    latitude = 47.71875,
                    longitude = 12.83180,
                    timestampEpochMillis = baseMillis + 120_000L,
                    horizontalAccuracyMeters = 5.0,
                    elevationMeters = 546.0,
                    flags = RecordingPointFlags.RESUMED
                ),
                RecordingPoint(47.71885, 12.83180, baseMillis + 130_000L, 5.0, 548.0)
            ),
            startedAtEpochMillis = baseMillis,
            graph = fixtureJson.decodeFromString(
                TrailGraph.serializer(),
                TestFixtures.thumseeRidgePathGraphJson()
            )
        ) as RecordingPreparationResult.Success
        ).prepared

    private fun prepareStationaryDriftMatchedFixture(baseMillis: Long) = (
        RecordingPreparation.prepareForSave(
            points = listOf(
                RecordingPoint(
                    latitude = 47.71840,
                    longitude = 12.83180,
                    timestampEpochMillis = baseMillis,
                    horizontalAccuracyMeters = 5.0,
                    elevationMeters = 540.0,
                    flags = RecordingPointFlags.MOTION_STATIONARY
                ),
                RecordingPoint(
                    latitude = 47.71850,
                    longitude = 12.83180,
                    timestampEpochMillis = baseMillis + 15_000L,
                    horizontalAccuracyMeters = 5.0,
                    elevationMeters = 540.0,
                    flags = RecordingPointFlags.MOTION_STATIONARY
                ),
                RecordingPoint(
                    latitude = 47.71842,
                    longitude = 12.83180,
                    timestampEpochMillis = baseMillis + 35_000L,
                    horizontalAccuracyMeters = 5.0,
                    elevationMeters = 540.0,
                    flags = RecordingPointFlags.MOTION_STATIONARY
                ),
                RecordingPoint(47.71888, 12.83180, baseMillis + 50_000L, 5.0, 546.0)
            ),
            startedAtEpochMillis = baseMillis,
            graph = fixtureJson.decodeFromString(
                TrailGraph.serializer(),
                TestFixtures.thumseeRidgePathGraphJson()
            )
        ) as RecordingPreparationResult.Success
        ).prepared

    private fun prepareMatchedFixture(baseMillis: Long) = (
        RecordingPreparation.prepareForSave(
            points = TestFixtures.REVIEWABLE_TRACE.mapIndexed { idx, coord ->
                RecordingPoint(
                    latitude = coord.latitude,
                    longitude = coord.longitude,
                    timestampEpochMillis = baseMillis + idx * 10_000L,
                    horizontalAccuracyMeters = 5.0,
                    elevationMeters = 540.0 + idx * 2.0
                )
            },
            startedAtEpochMillis = baseMillis,
            graph = fixtureJson.decodeFromString(
                TrailGraph.serializer(),
                TestFixtures.thumseeRidgePathGraphJson()
            )
        ) as RecordingPreparationResult.Success
        ).prepared

    private fun createRepository(dispatcher: kotlinx.coroutines.CoroutineDispatcher): OfflineFirstHikeRepository {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val (_, photoStore) = createTestPhotoStore(dispatcher, context)
        return OfflineFirstHikeRepository(
            context = context,
            database = portableDb,
            hikeDao = portableDb.hikeDao(),
            trailPointDao = portableDb.trailPointDao(),
            hikePhotoDao = portableDb.hikePhotoDao(),
            hikeWalkDao = portableDb.hikeWalkDao(),
            hikeLocalStateDao = localDb.hikeLocalStateDao(),
            photoStore = photoStore,
            photoLibraryMirror = TestPhotoLibraryMirror(),
            photoFileIo = TestPhotoFileIo(),
            commonsPhotoSource = FakeCommonsPhotoSource(),
            communityStagingManager = createTestStagingManager(dispatcher),
            gpxFileSource = object : GpxFileSource {
                override suspend fun read(uriString: String): GpxFilePayload? = null
            },
            gpxFileSink = object : GpxFileSink {
                override suspend fun write(uriString: String, xml: String): Result<Unit> = Result.success(Unit)
            },
            bundledGpxFixtureSource = object : BundledGpxFixtureSource {
                override suspend fun loadFixture(fixtureName: String): Pair<String, ByteArray>? = null
            },
            launchConfigHolder = LaunchConfigHolder(LaunchConfig()),
            clock = TestClock(),
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher
        )
    }
}
