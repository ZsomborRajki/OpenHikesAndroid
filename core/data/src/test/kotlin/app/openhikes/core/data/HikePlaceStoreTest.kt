package app.openhikes.core.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.OpenHikesLocalDatabase
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.GpxImportResult
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.PreparedRecording
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.TrailPlaceFact
import app.openhikes.core.model.TrailPlaceOsm
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.testing.FakeCommonsPhotoSource
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.TestFixtures
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class HikePlaceStoreTest {
    private lateinit var portableDb: OpenHikesDatabase
    private lateinit var localDb: OpenHikesLocalDatabase

    @Before
    fun setUp() {
        portableDb = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            OpenHikesDatabase::class.java
        ).allowMainThreadQueries().build()
        localDb = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            OpenHikesLocalDatabase::class.java
        ).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() {
        portableDb.close()
        localDb.close()
    }

    @Test
    fun importsFixturePlacesAndEditsOwnWhileRefusingOsm() = runTest {
        val repo = createRepository(UnconfinedTestDispatcher(testScheduler))
        val hikeId = importFixtureHike(repo)

        val loaded = repo.observeHike(hikeId).first()!!
        assertThat(loaded.places).hasSize(2)
        val boathouse = loaded.places.first { it.name == "Boathouse" }
        val spring = loaded.places.first { it.name == "Thumsee Spring" }
        assertThat(boathouse.isHikersOwn).isTrue()
        assertThat(spring.isHikersOwn).isFalse()
        assertThat(spring.osm).isEqualTo(TrailPlaceOsm(elementType = "node", elementId = 123456L))

        assertThat(
            repo.editPlace(hikeId, boathouse.id, "North Boathouse", TrailPlaceSymbol.VIEWPOINT, "Open May-Sep")
                .getOrThrow()
        ).isTrue()
        val afterEdit = repo.observeHike(hikeId).first()!!.places.first { it.id == boathouse.id }
        assertThat(afterEdit.name).isEqualTo("North Boathouse")
        assertThat(afterEdit.symbolKind).isEqualTo(TrailPlaceSymbol.VIEWPOINT)
        assertThat(afterEdit.note).isEqualTo("Open May-Sep")

        assertThat(
            repo.editPlace(hikeId, spring.id, "Renamed Spring", TrailPlaceSymbol.CAMP, "Nope").getOrThrow()
        ).isFalse()
        assertThat(repo.observeHike(hikeId).first()!!.places.first { it.id == spring.id }.name)
            .isEqualTo("Thumsee Spring")
    }

    @Test
    fun addsDeduplicatedOsmPlacesAndRemovesPlace() = runTest {
        val repo = createRepository(UnconfinedTestDispatcher(testScheduler))
        val hikeId = importFixtureHike(repo)
        val loaded = repo.observeHike(hikeId).first()!!
        val boathouse = loaded.places.first { it.name == "Boathouse" }
        val spring = loaded.places.first { it.name == "Thumsee Spring" }

        val duplicateOsm = TrailPoint(
            id = "dup-spring",
            hikeId = hikeId,
            coordinate = spring.coordinate,
            name = "Thumsee Spring",
            symbol = TrailPlaceSymbol.WATER.rawValue,
            osm = TrailPlaceOsm(
                elementType = "node",
                elementId = 123456L,
                facts = listOf(TrailPlaceFact(TrailPlaceFact.Kind.ELEVATION, "532"))
            )
        )
        assertThat(repo.addPlace(hikeId, duplicateOsm).getOrThrow()).isFalse()
        assertThat(repo.observeHike(hikeId).first()!!.places).hasSize(2)

        val summit = TrailPoint(
            id = "summit-1",
            hikeId = hikeId,
            coordinate = GeoCoordinate(47.7215, 12.841363),
            name = "Thumsee Kopf",
            symbol = TrailPlaceSymbol.SUMMIT.rawValue,
            osm = TrailPlaceOsm(
                elementType = "node",
                elementId = 9_100_004L,
                facts = listOf(TrailPlaceFact(TrailPlaceFact.Kind.ELEVATION, "712")),
                wikidata = "Q4115189"
            )
        )
        assertThat(repo.addPlace(hikeId, summit).getOrThrow()).isTrue()
        val persistedSummit = repo.observeHike(hikeId).first()!!.places.first { it.name == "Thumsee Kopf" }
        assertThat(persistedSummit.id).isEqualTo("${hikeId.value}:osm-node-9100004")
        assertThat(persistedSummit.osm?.wikidata).isEqualTo("Q4115189")
        assertThat(persistedSummit.osm?.facts).containsExactly(TrailPlaceFact(TrailPlaceFact.Kind.ELEVATION, "712"))

        repo.removePlace(hikeId, boathouse.id).getOrThrow()
        assertThat(repo.observeHike(hikeId).first()!!.places.map { it.name })
            .containsExactly("Thumsee Spring", "Thumsee Kopf")
    }

    @Test
    fun editingOwnPlaceWithCoordinateMovesItAndDropsHeightOfOldSpot() = runTest {
        val repo = createRepository(UnconfinedTestDispatcher(testScheduler))
        val hikeId = importFixtureHike(repo)
        val bench = TrailPoint(
            id = "bench-1",
            hikeId = hikeId,
            coordinate = GeoCoordinate(47.7190, 12.8310),
            elevationMeters = 540.0,
            name = "Bench",
            symbol = TrailPlaceSymbol.VIEWPOINT.rawValue
        )
        assertThat(repo.addPlace(hikeId, bench).getOrThrow()).isTrue()

        assertThat(repo.editPlace(hikeId, bench.id, "Lake Bench", TrailPlaceSymbol.VIEWPOINT, "").getOrThrow())
            .isTrue()
        val renamed = repo.observeHike(hikeId).first()!!.places.single { it.id == bench.id }
        assertThat(renamed.coordinate).isEqualTo(bench.coordinate)
        assertThat(renamed.elevationMeters).isEqualTo(540.0)

        val moved = GeoCoordinate(47.7201, 12.8322)
        assertThat(
            repo.editPlace(hikeId, bench.id, "Upper Bench", TrailPlaceSymbol.SHELTER, "Roofed", moved).getOrThrow()
        ).isTrue()
        val relocated = repo.observeHike(hikeId).first()!!.places.single { it.id == bench.id }
        assertThat(relocated.name).isEqualTo("Upper Bench")
        assertThat(relocated.symbolKind).isEqualTo(TrailPlaceSymbol.SHELTER)
        assertThat(relocated.note).isEqualTo("Roofed")
        assertThat(relocated.coordinate).isEqualTo(moved)
        assertThat(relocated.elevationMeters).isNull()
    }

    @Test
    fun storageErrorDuringAPlaceEditComesBackAsAFailedResult() = runTest {
        val repo = createRepository(UnconfinedTestDispatcher(testScheduler))
        val hikeId = importFixtureHike(repo)
        val bench = TrailPoint(
            id = "bench-2",
            hikeId = hikeId,
            coordinate = GeoCoordinate(47.7190, 12.8310),
            name = "Bench",
            symbol = TrailPlaceSymbol.VIEWPOINT.rawValue
        )
        assertThat(repo.addPlace(hikeId, bench).getOrThrow()).isTrue()
        portableDb.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER block_place_update BEFORE UPDATE ON trail_points " +
                "BEGIN SELECT RAISE(ABORT, 'disk I/O error'); END"
        )

        val moved = GeoCoordinate(47.7201, 12.8322)
        val result = repo.editPlace(hikeId, bench.id, "Upper Bench", TrailPlaceSymbol.SHELTER, "", moved)

        assertThat(result.isFailure).isTrue()
        assertThat(repo.observeHike(hikeId).first()!!.places.single { it.id == bench.id }.name).isEqualTo("Bench")
    }

    /** The recording's copy of its places, for a share, is set aside while one is written. */
    @Test
    fun aRefusedPlaceDuringARecordingPutsTheRecordingsCopyOfItsPlacesBack() = runTest {
        var journaled: List<String>? = null
        val store = createDraftPlaceStore { places -> journaled = places }
        store.addPlace(DRAFT, DRAFT_BENCH).getOrThrow()
        refuseWrites(portableDb)

        assertThat(store.addPlace(DRAFT, DRAFT_BENCH.copy(id = "hut", name = "Hut")).isFailure).isTrue()

        assertThat(journaled).containsExactly("Bench")
    }

    @Test
    fun leavingTheScreenWhileAPlaceIsWrittenCostsTheRecordingNoneOfItsPlaces() = runTest {
        var journaled: List<String>? = null
        lateinit var adding: Job
        val store = createDraftPlaceStore { places ->
            journaled = places
            if (places == null) adding.cancel()
        }
        adding = launch(start = CoroutineStart.LAZY) { store.addPlace(DRAFT, DRAFT_BENCH) }

        adding.start()
        adding.join()

        assertThat(adding.isCancelled).isTrue()
        assertThat(portableDb.trailPointDao().getByHikeId(DRAFT.value).map { it.name }).containsExactly("Bench")
        assertThat(journaled).containsExactly("Bench")
    }

    /** The places of the recording draft [DRAFT], whose copy for a share [onJournaled] hears by name. */
    private suspend fun TestScope.createDraftPlaceStore(onJournaled: (List<String>?) -> Unit): HikePlaceStore {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        createRepository(dispatcher).createOrClaimRecordingDraft(DRAFT, 0L, "Morning hike").getOrThrow()
        return HikePlaceStore(
            database = portableDb,
            hikeDao = portableDb.hikeDao(),
            trailPointDao = portableDb.trailPointDao(),
            hikePhotoDao = portableDb.hikePhotoDao(),
            clock = TestClock(),
            shouldFailFirstSave = { false },
            ioDispatcher = dispatcher,
            recordingJournal = { _, places ->
                onJournaled(places?.map { it.name })
                Result.success(true)
            },
            libraryStorage = LibraryStorage.Durable
        )
    }

    private suspend fun importFixtureHike(repo: OfflineFirstHikeRepository): HikeId {
        val imported = repo.importGpxBytes(
            bytes = TestFixtures.thumseeLoopPlacesGpxBytes(),
            fileName = TestFixtures.THUMSEE_LOOP_PLACES_NAME
        ) as GpxImportResult.Success
        return imported.importedHikes.single().id
    }

    @Test
    fun finalizingRecordingDraftPreservesPlacesAddedDuringRecording() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val repo = createRepository(dispatcher)
        val draftId = HikeId("rec-draft-1")

        repo.createOrClaimRecordingDraft(draftId, startedAtEpochMillis = 10_000L, title = "Morning Walk").getOrThrow()
        val addedPlace = TrailPoint(
            id = "rec-place-1",
            hikeId = draftId,
            coordinate = GeoCoordinate(47.7190, 12.8310),
            name = "Bench",
            symbol = TrailPlaceSymbol.VIEWPOINT.rawValue
        )
        assertThat(repo.addPlace(draftId, addedPlace).getOrThrow()).isTrue()

        val finalized = repo.finalizeRecordingDraft(
            hikeId = draftId,
            title = "Morning Walk",
            customName = null,
            startedAtEpochMillis = 10_000L,
            endedAtEpochMillis = 40_000L,
            prepared = PreparedRecording(
                route = listOf(
                    RouteCoordinate(47.7185, 12.8315, timestampEpochMillis = 10_000L),
                    RouteCoordinate(47.7195, 12.8305, timestampEpochMillis = 40_000L)
                ),
                distanceMeters = 140.0,
                routeLengthMeters = 140.0,
                recordedSeconds = 30.0,
                elevationGainMeters = 10.0,
                elevationLossMeters = 2.0,
                startedAtEpochMillis = 10_000L
            )
        ).getOrThrow()

        assertThat(finalized.places.map { it.name }).containsExactly("Bench")
        assertThat(repo.observeHike(draftId).first()!!.places.map { it.name }).containsExactly("Bench")
    }

    @Test
    fun savingSameOsmPlaceToTwoHikesPreservesPlaceOnBothHikesWithDistinctIds() = runTest {
        val repo = createRepository(UnconfinedTestDispatcher(testScheduler))
        val firstHikeId = importFixtureHike(repo)
        val secondHikeId = importFixtureHike(repo)

        val sharedSummit = TrailPoint(
            id = "osm-node-9100004",
            hikeId = HikeId("unassigned"),
            coordinate = GeoCoordinate(47.7215, 12.841363),
            name = "Thumsee Kopf",
            symbol = TrailPlaceSymbol.SUMMIT.rawValue,
            osm = TrailPlaceOsm(
                elementType = "node",
                elementId = 9_100_004L,
                facts = listOf(TrailPlaceFact(TrailPlaceFact.Kind.ELEVATION, "712")),
                wikidata = "Q4115189"
            )
        )

        assertThat(repo.addPlace(firstHikeId, sharedSummit).getOrThrow()).isTrue()
        assertThat(repo.addPlace(secondHikeId, sharedSummit).getOrThrow()).isTrue()

        val firstPlaces = repo.observeHike(firstHikeId).first()!!.places
        val secondPlaces = repo.observeHike(secondHikeId).first()!!.places
        val firstSummit = firstPlaces.single { it.name == "Thumsee Kopf" }
        val secondSummit = secondPlaces.single { it.name == "Thumsee Kopf" }
        assertThat(firstSummit.id).isNotEqualTo(secondSummit.id)
        assertThat(firstSummit.hikeId).isEqualTo(firstHikeId)
        assertThat(secondSummit.hikeId).isEqualTo(secondHikeId)
        assertThat(firstSummit.osm?.elementId).isEqualTo(9_100_004L)
        assertThat(secondSummit.osm?.elementId).isEqualTo(9_100_004L)
    }

    private fun createRepository(dispatcher: kotlinx.coroutines.CoroutineDispatcher): OfflineFirstHikeRepository {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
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
            launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
            clock = TestClock(1_780_000_000_000L),
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher
        )
    }

    private companion object {
        val DRAFT = HikeId("draft")
        val DRAFT_BENCH = TrailPoint(
            id = "bench-3",
            hikeId = DRAFT,
            coordinate = GeoCoordinate(47.7190, 12.8310),
            name = "Bench",
            symbol = TrailPlaceSymbol.VIEWPOINT.rawValue
        )
    }
}
