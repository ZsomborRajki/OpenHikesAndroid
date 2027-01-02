package app.openhikes.core.data

import android.database.sqlite.SQLiteDiskIOException
import android.database.sqlite.SQLiteFullException
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.LibraryStorageState
import app.openhikes.core.common.storage.LibraryUnavailableException
import app.openhikes.core.database.OpenHikesLocalDatabase
import app.openhikes.core.database.dao.TrailDraftDao
import app.openhikes.core.database.entity.TrailDraftEntity
import app.openhikes.core.model.AssembledTrailGraph
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.StoredTrailDraft
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.model.TrailGraph
import app.openhikes.core.model.TrailGraphEdge
import app.openhikes.core.model.TrailGraphEdgeId
import app.openhikes.core.model.TrailGraphNode
import app.openhikes.core.model.TrailGraphProvider
import app.openhikes.core.model.TrailGraphRegion
import app.openhikes.core.model.TrailLegEnds
import app.openhikes.core.model.TrailLegGap
import app.openhikes.core.model.TrailLegOutage
import app.openhikes.core.model.TrailLegSnap
import app.openhikes.core.model.TrailStopRecent
import app.openhikes.core.model.TrailTravelMode
import app.openhikes.core.model.TrailWaypoint
import app.openhikes.core.network.RoutingGraphSquareDataSource
import app.openhikes.core.network.RoutingSquareReadResult
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.TestFixtures
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class TrailDraftAndRoutingRepositoryTest {
    private lateinit var localDb: OpenHikesLocalDatabase
    private lateinit var clock: TestClock
    private lateinit var repository: OfflineFirstTrailDraftRepository

    @Before
    fun setUp() {
        localDb = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            OpenHikesLocalDatabase::class.java
        ).allowMainThreadQueries().build()
        clock = TestClock(1_780_000_000_000L)
        repository = OfflineFirstTrailDraftRepository(
            trailDraftDao = localDb.trailDraftDao(),
            trailStopRecentDao = localDb.trailStopRecentDao(),
            libraryStorage = LibraryStorage.Durable,
            clock = clock,
            ioDispatcher = UnconfinedTestDispatcher()
        )
    }

    @After
    fun tearDown() {
        localDb.close()
    }

    @Test
    fun draftRoundTripsAndClearsCleanly() = runTest {
        assertThat(repository.loadDraft()).isEqualTo(TrailDraftLoadResult.Empty)

        val draft = StoredTrailDraft(
            waypoints = listOf(
                TrailWaypoint(id = "a", latitude = 47.718, longitude = 12.831, name = "Trailhead"),
                TrailWaypoint(id = "b", latitude = 47.719, longitude = 12.832, name = "Ridge", heightMeters = 1_420.5)
            ),
            snapsToPaths = false,
            travelMode = TrailTravelMode.WALKING,
            startIsOpen = false
        )
        repository.saveDraft(draft)
        assertThat(repository.loadDraft()).isEqualTo(TrailDraftLoadResult.Loaded(draft))

        repository.clearDraft()
        assertThat(repository.loadDraft()).isEqualTo(TrailDraftLoadResult.Empty)
    }

    @Test
    fun theHikeADraftWasSavedAsIsKeptWithItAndNothingIsStoredForOneNeverSaved() = runTest {
        val draft = StoredTrailDraft(waypoints = listOf(TrailWaypoint(id = "a", latitude = 47.718, longitude = 12.831)))
        repository.saveDraft(draft)
        assertThat(localDb.trailDraftDao().getDraft()?.draftJson).doesNotContain("savedAs")
        assertThat(repository.loadDraft()).isEqualTo(TrailDraftLoadResult.Loaded(draft))

        val saved = draft.copy(savedAs = HikeId("ridge"))
        repository.saveDraft(saved)
        assertThat(localDb.trailDraftDao().getDraft()?.draftJson).contains("\"savedAs\":\"ridge\"")
        assertThat(repository.loadDraft()).isEqualTo(TrailDraftLoadResult.Loaded(saved))
    }

    @Test
    fun aDraftWithAFieldOfALaterVersionStillOpens() = runTest {
        localDb.trailDraftDao().upsert(
            TrailDraftEntity(
                id = TrailDraftEntity.SINGLETON_ID,
                draftJson = """{"waypoints":[{"id":"a","latitude":47.718,"longitude":12.831}],"later":"x"}""",
                updatedAtEpochMillis = 0L
            )
        )

        val restored = (repository.loadDraft() as TrailDraftLoadResult.Loaded).draft
        assertThat(restored.waypoints.map { it.id }).containsExactly("a")
    }

    @Test
    fun aDraftSavedWithoutATravelModeOpensAsAHike() = runTest {
        localDb.trailDraftDao().upsert(
            TrailDraftEntity(
                id = TrailDraftEntity.SINGLETON_ID,
                draftJson = """{"waypoints":[{"id":"a","latitude":47.718,"longitude":12.831}]}""",
                updatedAtEpochMillis = 0L
            )
        )

        val restored = (repository.loadDraft() as TrailDraftLoadResult.Loaded).draft
        assertThat(restored.waypoints.map { it.id }).containsExactly("a")
        assertThat(restored.travelMode).isEqualTo(TrailTravelMode.HIKING)
        // Saved before stops carried a height: none is known, so the namer asks for one again.
        assertThat(restored.waypoints.single().heightMeters).isNull()
        assertThat(restored.waypoints.single().name).isEmpty()
    }

    @Test
    fun aDraftKeptInCyclingOrDrivingBeforeTheyWereHiddenIsNotLost() = runTest {
        for (hidden in listOf(TrailTravelMode.CYCLING, TrailTravelMode.DRIVING)) {
            localDb.trailDraftDao().upsert(
                TrailDraftEntity(
                    id = TrailDraftEntity.SINGLETON_ID,
                    draftJson = """{"waypoints":[{"id":"a","latitude":47.718,"longitude":12.831},""" +
                        """{"id":"b","latitude":47.719,"longitude":12.832}],"travelMode":"${hidden.name}"}""",
                    updatedAtEpochMillis = 0L
                )
            )

            // Read as it was kept; Trail Maker opens it in Walking (see TrailTravelMode.offeredMode).
            val restored = (repository.loadDraft() as TrailDraftLoadResult.Loaded).draft
            assertThat(restored.waypoints.map { it.id }).containsExactly("a", "b").inOrder()
            assertThat(restored.travelMode).isEqualTo(hidden)
        }
    }

    @Test
    fun draftWritesAndClearsReportStorageFailures() = runTest {
        val stored = TrailDraftEntity(
            id = TrailDraftEntity.SINGLETON_ID,
            draftJson = """{"waypoints":[{"id":"a","latitude":47.718,"longitude":12.831}]}""",
            updatedAtEpochMillis = 0L
        )
        val fullDisk = object : TrailDraftDao {
            override suspend fun getDraft(): TrailDraftEntity = stored

            override suspend fun upsert(entity: TrailDraftEntity) = throw SQLiteFullException(DISK_FULL)

            override suspend fun clear() = throw SQLiteFullException(DISK_FULL)
        }
        val refusing = OfflineFirstTrailDraftRepository(
            trailDraftDao = fullDisk,
            trailStopRecentDao = localDb.trailStopRecentDao(),
            libraryStorage = LibraryStorage.Durable,
            clock = clock,
            ioDispatcher = UnconfinedTestDispatcher(testScheduler)
        )
        val draft = StoredTrailDraft(
            waypoints = listOf(
                TrailWaypoint(id = "a", latitude = 47.718, longitude = 12.831),
                TrailWaypoint(id = "b", latitude = 47.719, longitude = 12.832)
            )
        )

        assertThat(refusing.saveDraft(draft).exceptionOrNull()).isInstanceOf(SQLiteFullException::class.java)
        assertThat(refusing.saveDraft(StoredTrailDraft.Empty).isFailure).isTrue()
        assertThat(refusing.clearDraft().exceptionOrNull()).isInstanceOf(SQLiteFullException::class.java)
        val loaded = refusing.loadDraft() as TrailDraftLoadResult.Loaded
        assertThat(loaded.draft.waypoints.map { it.id }).containsExactly("a")
        assertThat(repository.saveDraft(draft).isSuccess).isTrue()
        assertThat(repository.clearDraft().isSuccess).isTrue()
    }

    @Test
    fun loadDraftDistinguishesEmptyReadFailureAndMalformedWithoutOverwriting() = runTest {
        assertThat(repository.loadDraft()).isEqualTo(TrailDraftLoadResult.Empty)

        val drawingA = StoredTrailDraft(
            waypoints = listOf(
                TrailWaypoint(id = "a", latitude = 47.718, longitude = 12.831, name = "Trailhead"),
                TrailWaypoint(id = "b", latitude = 47.719, longitude = 12.832, name = "Ridge")
            )
        )
        assertThat(repository.saveDraft(drawingA).isSuccess).isTrue()

        var failNextRead = true
        val flakyDao = object : TrailDraftDao {
            override suspend fun getDraft(): TrailDraftEntity? {
                if (failNextRead) {
                    failNextRead = false
                    throw SQLiteDiskIOException("transient read error")
                }
                return localDb.trailDraftDao().getDraft()
            }

            override suspend fun upsert(entity: TrailDraftEntity) = localDb.trailDraftDao().upsert(entity)

            override suspend fun clear() = localDb.trailDraftDao().clear()
        }
        val flakyRepo = OfflineFirstTrailDraftRepository(
            trailDraftDao = flakyDao,
            trailStopRecentDao = localDb.trailStopRecentDao(),
            libraryStorage = LibraryStorage.Durable,
            clock = clock,
            ioDispatcher = UnconfinedTestDispatcher(testScheduler)
        )

        val failedRead = flakyRepo.loadDraft()
        assertThat(failedRead).isInstanceOf(TrailDraftLoadResult.ReadFailed::class.java)
        assertThat(flakyRepo.loadDraft()).isEqualTo(TrailDraftLoadResult.Loaded(drawingA))

        val malformedJson = "{not valid json"
        localDb.trailDraftDao().upsert(
            TrailDraftEntity(
                id = TrailDraftEntity.SINGLETON_ID,
                draftJson = malformedJson,
                updatedAtEpochMillis = 1L
            )
        )
        val malformed = repository.loadDraft()
        assertThat(malformed).isInstanceOf(TrailDraftLoadResult.Malformed::class.java)
        // Malformed bytes stay untouched until an explicit clear.
        assertThat(localDb.trailDraftDao().getDraft()?.draftJson).isEqualTo(malformedJson)

        assertThat(repository.clearDraft().isSuccess).isTrue()
        assertThat(repository.loadDraft()).isEqualTo(TrailDraftLoadResult.Empty)
    }

    @Test
    fun aStoredRowWithNothingRecognizableIsMalformedNotEmpty() = runTest {
        val unrecognized = """{"unexpectedStops":[{"id":"x","lat":47.7,"lon":12.8}]}"""
        localDb.trailDraftDao().upsert(
            TrailDraftEntity(id = TrailDraftEntity.SINGLETON_ID, draftJson = unrecognized, updatedAtEpochMillis = 1L)
        )

        assertThat(repository.loadDraft()).isInstanceOf(TrailDraftLoadResult.Malformed::class.java)
        assertThat(localDb.trailDraftDao().getDraft()?.draftJson).isEqualTo(unrecognized)
    }

    @Test
    fun draftOperationsPropagateCoroutineCancellation() = runTest {
        val cancellingDao = object : TrailDraftDao {
            override suspend fun getDraft(): TrailDraftEntity? = throw CancellationException("cancelled read")

            override suspend fun upsert(entity: TrailDraftEntity) = throw CancellationException("cancelled write")

            override suspend fun clear() = throw CancellationException("cancelled clear")
        }
        val cancellingRepo = OfflineFirstTrailDraftRepository(
            trailDraftDao = cancellingDao,
            trailStopRecentDao = localDb.trailStopRecentDao(),
            libraryStorage = LibraryStorage.Durable,
            clock = clock,
            ioDispatcher = UnconfinedTestDispatcher(testScheduler)
        )
        val draft = StoredTrailDraft(
            waypoints = listOf(TrailWaypoint(id = "a", latitude = 47.718, longitude = 12.831))
        )

        try {
            cancellingRepo.loadDraft()
            fail("Expected CancellationException from loadDraft")
        } catch (_: CancellationException) {
            // Expected.
        }
        try {
            cancellingRepo.saveDraft(draft)
            fail("Expected CancellationException from saveDraft")
        } catch (_: CancellationException) {
            // Expected.
        }
        try {
            cancellingRepo.clearDraft()
            fail("Expected CancellationException from clearDraft")
        } catch (_: CancellationException) {
            // Expected.
        }
    }

    @Test
    fun temporaryLaunchRefusesDraftReadsWritesAndClearsEvenWhenDaoWouldAcceptThem() = runTest {
        val existing = TrailDraftEntity(
            id = TrailDraftEntity.SINGLETON_ID,
            draftJson = """{"waypoints":[{"id":"kept","latitude":47.718,"longitude":12.831}]}""",
            updatedAtEpochMillis = 10L
        )
        localDb.trailDraftDao().upsert(existing)

        val temporaryRepo = OfflineFirstTrailDraftRepository(
            trailDraftDao = localDb.trailDraftDao(),
            trailStopRecentDao = localDb.trailStopRecentDao(),
            libraryStorage = LibraryStorage { LibraryStorageState.TEMPORARY },
            clock = clock,
            ioDispatcher = UnconfinedTestDispatcher(testScheduler)
        )
        val newDraft = StoredTrailDraft(
            waypoints = listOf(
                TrailWaypoint(id = "new", latitude = 47.720, longitude = 12.840, name = "Temp Stop")
            )
        )

        assertThat(temporaryRepo.loadDraft()).isEqualTo(TrailDraftLoadResult.TemporaryStorage)
        assertThat(temporaryRepo.saveDraft(newDraft).exceptionOrNull())
            .isInstanceOf(LibraryUnavailableException::class.java)
        assertThat(temporaryRepo.clearDraft().exceptionOrNull())
            .isInstanceOf(LibraryUnavailableException::class.java)
        // Even though the in-memory Room DAO would accept writes/clears, it was never touched.
        assertThat(localDb.trailDraftDao().getDraft()).isEqualTo(existing)
    }

    @Test
    fun recentStopsDeduplicateWithinFiftyMetersAndCapAtLimit() = runTest {
        val base =
            TrailStopRecent(id = "1", name = "Thumsee", subtitle = "Bavaria", latitude = 47.718, longitude = 12.831)
        repository.recordRecentStop(base)
        clock.advanceBy(Duration.ofSeconds(1L))
        repository.recordRecentStop(
            TrailStopRecent(id = "2", name = "Thumsee", subtitle = "Updated", latitude = 47.71801, longitude = 12.831)
        )
        assertThat(repository.recentStops.first()).hasSize(1)
        assertThat(repository.recentStops.first().first().subtitle).isEqualTo("Updated")

        for (i in 1..15) {
            clock.advanceBy(Duration.ofSeconds(1L))
            repository.recordRecentStop(
                TrailStopRecent(
                    id = "place-$i",
                    name = "Peak $i",
                    subtitle = "",
                    latitude = 47.0 + i * 0.01,
                    longitude = 12.0
                )
            )
        }
        val recents = repository.recentStops.first()
        assertThat(recents).hasSize(TrailStopRecent.LIMIT)
        assertThat(recents.first().name).isEqualTo("Peak 15")
    }

    @Test
    fun osmTrailLegRouterSnapsOverBundledFixtureAndReportsOutagesWithoutCachingRefusals() = runTest {
        val json = Json { ignoreUnknownKeys = true }
        val graph = json.decodeFromString(TrailGraph.serializer(), TestFixtures.thumseeRidgePathGraphJson())
        var shouldFail = true
        var calls = 0
        val provider = object : TrailGraphProvider {
            override suspend fun assembledGraph(covering: List<GeoCoordinate>): AssembledTrailGraph {
                calls += 1
                return if (shouldFail) {
                    AssembledTrailGraph(graph = null, outage = TrailLegOutage.OFFLINE)
                } else {
                    AssembledTrailGraph(graph = graph, outage = null)
                }
            }
        }
        val router = OsmTrailLegRouter(provider, UnconfinedTestDispatcher(testScheduler))
        val ends = TrailLegEnds(GeoCoordinate(47.71836, 12.83171), GeoCoordinate(47.71889, 12.83171))

        val refused = router.route(ends, TrailTravelMode.HIKING)
        assertThat(refused?.snap).isEqualTo(TrailLegSnap.Refused(TrailLegOutage.OFFLINE))

        shouldFail = false
        val snapped = router.route(ends, TrailTravelMode.HIKING)
        assertThat(snapped?.snap).isEqualTo(TrailLegSnap.Snapped)
        assertThat(calls).isEqualTo(2)

        // Cached after settled answer
        val cached = router.route(ends, TrailTravelMode.HIKING)
        assertThat(cached).isEqualTo(snapped)
        assertThat(calls).isEqualTo(2)
    }

    @Test
    fun aDownloadedAreaChangingCoverageDropsAnswersFoundOverTheOlderGraph() = runTest {
        val graph = Json {
            ignoreUnknownKeys = true
        }.decodeFromString(TrailGraph.serializer(), TestFixtures.thumseeRidgePathGraphJson())
        var installed = false
        var revision = 0L
        var calls = 0
        val provider = object : TrailGraphProvider {
            override val coverageRevision: Long
                get() = revision

            override suspend fun assembledGraph(covering: List<GeoCoordinate>): AssembledTrailGraph {
                calls += 1
                return AssembledTrailGraph(graph = if (installed) graph else TrailGraph.Empty, outage = null)
            }
        }
        val router = OsmTrailLegRouter(provider, UnconfinedTestDispatcher(testScheduler))
        val ends = TrailLegEnds(GeoCoordinate(47.71836, 12.83171), GeoCoordinate(47.71889, 12.83171))

        assertThat(router.route(ends, TrailTravelMode.HIKING)?.snap)
            .isEqualTo(TrailLegSnap.Unmapped(TrailLegGap.NO_PATH_BETWEEN))
        installed = true
        assertThat(router.route(ends, TrailTravelMode.HIKING)?.snap)
            .isEqualTo(TrailLegSnap.Unmapped(TrailLegGap.NO_PATH_BETWEEN))
        assertThat(calls).isEqualTo(1)

        revision = 1L
        assertThat(router.route(ends, TrailTravelMode.HIKING)?.snap).isEqualTo(TrailLegSnap.Snapped)
        assertThat(router.route(ends, TrailTravelMode.HIKING)?.snap).isEqualTo(TrailLegSnap.Snapped)
        assertThat(calls).isEqualTo(2)
    }

    @Test
    fun archiveProviderFetchesIntermediateCornerTileSoShortDiagonalLegSnaps() = runTest {
        val nw = TrailGraphRegion(zoom = 12, x = 2047, y = 2047)
        val sw = TrailGraphRegion(zoom = 12, x = 2047, y = 2048)
        val se = TrailGraphRegion(zoom = 12, x = 2048, y = 2048)
        val n1 = TrailGraphNode(1, 0.003, -0.007)
        val n2 = TrailGraphNode(2, -0.001, -0.004)
        val n3 = TrailGraphNode(3, -0.003, -0.001)
        val n4 = TrailGraphNode(4, -0.004, 0.003)
        val tileGraphs = mapOf(
            nw to TrailGraph(
                nodes = listOf(n1, n2),
                edges = listOf(trailEdge(1, 0, n1, n2))
            ),
            sw to TrailGraph(
                nodes = listOf(n2, n3),
                edges = listOf(trailEdge(1, 1, n2, n3))
            ),
            se to TrailGraph(
                nodes = listOf(n3, n4),
                edges = listOf(trailEdge(1, 2, n3, n4))
            )
        )
        val requested = mutableListOf<TrailGraphRegion>()
        val squareSource = object : RoutingGraphSquareDataSource {
            override suspend fun readRegion(
                region: TrailGraphRegion,
                purpose: TileNetworkPurpose
            ): RoutingSquareReadResult {
                requested.add(region)
                return RoutingSquareReadResult.Graph(tileGraphs[region] ?: TrailGraph.Empty)
            }
        }
        val provider = ArchiveTrailGraphProvider(
            routingSquareDataSource = squareSource,
            bundledFixtureSource = object : BundledTrailGraphFixtureSource {
                override suspend fun loadFixture(fixtureName: String): TrailGraph? = null
            },
            launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
            offlineArchives = OfflineCountryArchives(),
            defaultDispatcher = UnconfinedTestDispatcher(testScheduler)
        )
        val router = OsmTrailLegRouter(provider, UnconfinedTestDispatcher(testScheduler))
        val ends = TrailLegEnds(n1.coordinate, n4.coordinate)

        val routed = router.route(ends, TrailTravelMode.HIKING)

        assertThat(requested).containsExactly(nw, sw, se).inOrder()
        assertThat(routed?.snap).isEqualTo(TrailLegSnap.Snapped)
    }

    private fun trailEdge(wayId: Long, seg: Int, from: TrailGraphNode, to: TrailGraphNode): TrailGraphEdge =
        TrailGraphEdge(
            id = TrailGraphEdgeId(wayId, seg),
            fromNodeId = from.id,
            toNodeId = to.id,
            lengthMeters = RouteGeometry.distanceMeters(from.coordinate, to.coordinate),
            highway = "path"
        )

    private companion object {
        const val DISK_FULL = "database or disk is full"
    }
}
