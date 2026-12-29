package app.openhikes.core.data

import android.content.Context
import android.database.SQLException
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.links.SharedHikeDocument
import app.openhikes.core.common.links.SharedHikeDocumentRead
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.OpenHikesLocalDatabase
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.GpxImportResult
import app.openhikes.core.model.HealthConnectDataType
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.KeptTileKey
import app.openhikes.core.model.KeptTileSource
import app.openhikes.core.model.PreparedRecording
import app.openhikes.core.model.RouteBorder
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteEditOutcome
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.RouteLinePattern
import app.openhikes.core.model.RouteStyleUpdate
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.model.TrailWalkCoverage
import app.openhikes.core.model.TrailWalkEndReason
import app.openhikes.core.model.TrailWalkRecord
import app.openhikes.core.testing.CommunityTestFixtures
import app.openhikes.core.testing.SharedHikeFixtures
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.testing.android.FakeHealthConnectGateway
import app.openhikes.core.testing.android.FakeKeptTileStore
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * What a change a hiker makes to a hike comes to when the database refuses to write it, as it does
 * on a full disk: the repository the screens use answers the refusal, so the screen can say it,
 * nothing about the hike is changed, and the same change goes through once there is room again.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class RefusedHikeWriteTest {
    private lateinit var portableDb: OpenHikesDatabase
    private lateinit var localDb: OpenHikesLocalDatabase
    private lateinit var photosDir: File
    private lateinit var healthExport: HealthConnectHikeExport
    private val applicationJob = SupervisorJob()
    private val gateway = FakeHealthConnectGateway()
    private val settings = FakeUserSettingsRepository()
    private val tiles = FakeKeptTileStore()
    private val clock = TestClock()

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
        applicationJob.cancel()
        portableDb.close()
        localDb.close()
        photosDir.deleteRecursively()
    }

    @Test
    fun aRefusedRouteStyleIsAnsweredAndLeavesTheHikeAsItWas() = runTest {
        val repository = createRepository()
        recordTestHike(repository, HIKE, clock.nowEpochMillis())
        val before = repository.observeHike(HIKE).first()
        refuseWrites(portableDb)

        val refused = repository.updateRouteStyle(HIKE, STYLE)

        assertThat(refused.exceptionOrNull()).isInstanceOf(SQLException::class.java)
        assertThat(repository.observeHike(HIKE).first()).isEqualTo(before)

        allowWrites(portableDb)
        assertThat(repository.updateRouteStyle(HIKE, STYLE).isSuccess).isTrue()
        assertThat(repository.observeHike(HIKE).first()?.tintHex).isEqualTo(STYLE.tintHex)
    }

    @Test
    fun aRefusedNameIsAnsweredAndLeavesTheHikeAsItWas() = runTest {
        val repository = createRepository()
        recordTestHike(repository, HIKE, clock.nowEpochMillis())
        val before = repository.observeHike(HIKE).first()
        refuseWrites(portableDb)

        val refused = repository.renameHike(HIKE, "Lake Loop")

        assertThat(refused.exceptionOrNull()).isInstanceOf(SQLException::class.java)
        assertThat(repository.observeHike(HIKE).first()).isEqualTo(before)

        allowWrites(portableDb)
        assertThat(repository.renameHike(HIKE, "Lake Loop").isSuccess).isTrue()
        assertThat(repository.observeHike(HIKE).first()?.displayTitle).isEqualTo("Lake Loop")
    }

    @Test
    fun aRefusedFollowThisTrailIsAnsweredAndLeavesTheHikeAsItWas() = runTest {
        val repository = createRepository()
        recordTestHike(repository, HIKE, clock.nowEpochMillis())
        refuseWrites(portableDb)

        val refused = repository.setAutoFollowEnabled(HIKE, enabled = false)

        assertThat(refused.exceptionOrNull()).isInstanceOf(SQLException::class.java)
        assertThat(repository.observeHike(HIKE).first()?.autoFollowEnabled).isTrue()

        allowWrites(portableDb)
        assertThat(repository.setAutoFollowEnabled(HIKE, enabled = false).isSuccess).isTrue()
        assertThat(repository.observeHike(HIKE).first()?.autoFollowEnabled).isFalse()
    }

    @Test
    fun aRefusedRecordingSettlesWithHealthConnectOnlyWhenTheRetrySavesIt() = runTest {
        val repository = createRepository()
        val route = recordTestHike(repository, HIKE, clock.nowEpochMillis())
        settings.setSavesHikesToHealthConnect(true)
        gateway.grantedTypes = HealthConnectDataType.entries.toSet()
        repository.createOrClaimRecordingDraft(DRAFT, clock.nowEpochMillis(), "Evening hike").getOrThrow()
        refuseWrites(portableDb)
        assertThat(repository.saveDraft(route).exceptionOrNull()).isInstanceOf(SQLException::class.java)
        awaitHealthConnect()
        assertThat(gateway.writeCount).isEqualTo(0)
        assertThat(repository.observeHike(DRAFT).first()?.isRecording).isTrue()

        allowWrites(portableDb)
        repository.saveDraft(route).getOrThrow()
        awaitHealthConnect()
        assertThat(gateway.writeCount).isEqualTo(1)
        assertThat(gateway.sessions.value.keys).containsExactly(DRAFT)
        assertThat(localDb.healthConnectExportDao().getByHikeId(DRAFT.value)?.isOwed).isFalse()
    }

    @Test
    fun aRefusedDeletionKeepsTheHikeWithItsPhotosItsMapTilesAndItsHealthConnectSession() = runTest {
        val repository = createRepository()
        settings.setSavesHikesToHealthConnect(true)
        gateway.grantedTypes = HealthConnectDataType.entries.toSet()
        recordTestHike(repository, HIKE, clock.nowEpochMillis())
        repository.addCameraPhoto(HIKE, SeededPhotoGenerator.generateJpeg(1)).getOrThrow()
        tiles.keep(HIKE, TILE, byteArrayOf(1))
        awaitHealthConnect()
        val before = repository.observeHike(HIKE).first()!!
        val localBefore = localDb.hikeLocalStateDao().getByHikeId(HIKE.value)
        val session = gateway.sessions.value.getValue(HIKE).session
        refuseWrites(portableDb)

        val refused = repository.deleteHike(HIKE)
        awaitHealthConnect()
        healthExport.onAppForegrounded().join()

        assertThat(refused.exceptionOrNull()).isInstanceOf(SQLException::class.java)
        assertThat(repository.observeHike(HIKE).first()).isEqualTo(before)
        assertThat(localDb.hikeLocalStateDao().getByHikeId(HIKE.value)).isEqualTo(localBefore)
        assertThat(repository.hasPhotoFile(before.photos.single())).isTrue()
        assertThat(tiles.releasedHikes).isEmpty()
        assertThat(gateway.sessions.value.getValue(HIKE).session).isEqualTo(session)
        assertThat(gateway.deleteCount).isEqualTo(0)

        allowWrites(portableDb)
        assertThat(repository.deleteHike(HIKE).isSuccess).isTrue()
        awaitHealthConnect()
        assertThat(repository.observeHike(HIKE).first()).isNull()
        assertThat(repository.hasPhotoFile(before.photos.single())).isFalse()
        assertThat(tiles.releasedHikes).containsExactly(HIKE)
        assertThat(gateway.sessions.value).isEmpty()
    }

    /** Once the row is gone the hike is deleted: what is left behind is never said as "not deleted". */
    @Test
    fun aDeletionWhoseDeviceLocalCleanupIsRefusedIsStillADeletion() = runTest {
        val repository = createRepository()
        recordTestHike(repository, HIKE, clock.nowEpochMillis())
        repository.addCameraPhoto(HIKE, SeededPhotoGenerator.generateJpeg(1)).getOrThrow()
        val photo = repository.observeHike(HIKE).first()!!.photos.single()
        refuseWrites(localDb)

        assertThat(repository.deleteHike(HIKE).isSuccess).isTrue()

        assertThat(repository.observeHike(HIKE).first()).isNull()
        assertThat(repository.hasPhotoFile(photo)).isFalse()
        assertThat(tiles.releasedHikes).containsExactly(HIKE)
    }

    @Test
    fun aClaimLeftByARefusedStartIsSweptAndTheClaimOfTheSessionBeingRecoveredStays() = runTest {
        val repository = createRepository()
        val recovering = HikeId("recovering")
        refuseWrites(portableDb)
        refuseWrites(localDb, operations = listOf("DELETE"))
        for (id in listOf(DRAFT, recovering)) {
            assertThat(repository.createOrClaimRecordingDraft(id, clock.nowEpochMillis(), "Hike").isFailure).isTrue()
        }
        val local = localDb.hikeLocalStateDao()
        assertThat(local.getOwnedRecordingDraftIds()).containsExactly(DRAFT.value, recovering.value)
        allowWrites(portableDb)
        allowWrites(localDb)

        repository.deleteOwnedOrphanedRecordingDrafts(exceptHikeId = recovering).getOrThrow()

        assertThat(local.getOwnedRecordingDraftIds()).containsExactly(recovering.value)
    }

    /** A draft its device does not own is never swept, so one whose claim was refused may not stay. */
    @Test
    fun aRecordingWhoseDraftCannotBeClaimedLeavesNoDraftInTheLibrary() = runTest {
        val repository = createRepository()
        refuseWrites(localDb)

        val refused = repository.createOrClaimRecordingDraft(DRAFT, clock.nowEpochMillis(), "Morning hike")

        assertThat(refused.exceptionOrNull()).isInstanceOf(SQLException::class.java)
        assertThat(portableDb.hikeDao().getHikeById(DRAFT.value)).isNull()

        allowWrites(localDb)
        refuseWrites(portableDb)
        assertThat(repository.createOrClaimRecordingDraft(DRAFT, clock.nowEpochMillis(), "Morning hike").isFailure)
            .isTrue()
        assertThat(localDb.hikeLocalStateDao().getByHikeId(DRAFT.value)).isNull()

        allowWrites(portableDb)
        repository.createOrClaimRecordingDraft(DRAFT, clock.nowEpochMillis(), "Morning hike").getOrThrow()
        assertThat(localDb.hikeLocalStateDao().getOwnedRecordingDraftIds()).containsExactly(DRAFT.value)
    }

    /** The next launch claims an interrupted recording's draft again: on a full phone, with nothing to write. */
    @Test
    fun aDraftThisDeviceOwnsIsClaimedAgainWhileNothingCanBeWritten() = runTest {
        val repository = createRepository()
        repository.createOrClaimRecordingDraft(DRAFT, clock.nowEpochMillis(), "Morning hike").getOrThrow()
        refuseWrites(portableDb)
        refuseWrites(localDb)

        val claimed = repository.createOrClaimRecordingDraft(DRAFT, clock.nowEpochMillis(), "Morning hike")

        assertThat(claimed.getOrNull()?.id).isEqualTo(DRAFT)
        assertThat(localDb.hikeLocalStateDao().getOwnedRecordingDraftIds()).containsExactly(DRAFT.value)
    }

    /** The draft is read first to know whether its tiles go too, and a library that fails the read has no say. */
    @Test
    fun aDraftTheLibraryCannotReadIsDiscardedAndItsMapTilesStay() = runTest {
        val library = createRepository()
        library.createOrClaimRecordingDraft(DRAFT, clock.nowEpochMillis(), "Morning hike").getOrThrow()
        val keptTiles = FakeKeptTileStore()
        keptTiles.keep(DRAFT, TILE, byteArrayOf(1))
        val unreadable = object : HikeRepository by library {
            override fun observeHike(hikeId: HikeId): Flow<Hike?> = flow { throw SQLException("disk I/O error") }
        }
        val repository = KeptTileAwareHikeRepository(unreadable, keptTiles, LibraryStorage.Durable)

        val discarded = repository.deleteRecordingDraft(DRAFT)

        assertThat(discarded.isSuccess).isTrue()
        assertThat(portableDb.hikeDao().getHikeById(DRAFT.value)).isNull()
        assertThat(keptTiles.releasedHikes).isEmpty()
    }

    @Test
    fun everyChangeAHikerMakesAnswersARefusalAndChangesNothing() = runTest {
        val repository = createRepository()
        val recorded = recordTestHike(repository, HIKE, clock.nowEpochMillis())
        repository.applyRouteEdit(HIKE, recorded, trimmedEdit(recorded))
        repository.addPlace(HIKE, BENCH).getOrThrow()
        val photo = repository.addCameraPhoto(HIKE, SeededPhotoGenerator.generateJpeg(1)).getOrThrow()
        repository.createOrClaimRecordingDraft(DRAFT, clock.nowEpochMillis(), "Evening hike").getOrThrow()
        repository.saveCustomHikeOrder(listOf(HIKE)).getOrThrow()
        val route = repository.observeHike(HIKE).first()!!.route
        val changes = tappedChanges(repository, route, photoId = photo.id)
        val before = storedState(repository)
        refuseWrites(portableDb)
        refuseWrites(localDb)

        val answers = changes.mapValues { (_, change) ->
            try {
                change()
            } catch (thrown: SQLException) {
                thrown
            }
        }

        assertThat(answers.filterValues { !it.isRefusal() }).isEmpty()
        assertThat(storedState(repository)).isEqualTo(before)
    }

    private fun Any?.isRefusal(): Boolean = when (this) {
        is Result<*> -> isFailure
        is GpxImportResult -> this is GpxImportResult.Failure
        is RouteEditOutcome -> this is RouteEditOutcome.Refused
        else -> false
    }

    /** Every write of a hike a tap starts, by what the hiker does. */
    private fun tappedChanges(
        repository: HikeRepository,
        route: List<RouteCoordinate>,
        photoId: String
    ): Map<String, suspend () -> Any?> = mapOf(
        "names a hike" to { repository.renameHike(HIKE, "Lake Loop") },
        "styles its line" to { repository.updateRouteStyle(HIKE, STYLE) },
        "turns Follow This Trail off" to { repository.setAutoFollowEnabled(HIKE, enabled = false) },
        "deletes it" to { repository.deleteHike(HIKE) },
        "edits its line" to { repository.applyRouteEdit(HIKE, route, trimmedEdit(route, endIndex = 2)) },
        "puts its line back" to { repository.revertRouteEdit(HIKE, route) },
        "adds a place" to { repository.addPlace(HIKE, BENCH.copy(id = "hut", name = "Hut")) },
        "edits a place" to {
            repository.editPlace(HIKE, BENCH.id, "Upper Bench", TrailPlaceSymbol.VIEWPOINT, note = "")
        },
        "removes a place" to { repository.removePlace(HIKE, BENCH.id) },
        "takes a photo" to { repository.addCameraPhoto(HIKE, SeededPhotoGenerator.generateJpeg(2)) },
        "picks a photo" to { repository.addPickedPhoto(HIKE, SeededPhotoGenerator.generateJpeg(3)) },
        "deletes a photo" to { repository.removePhoto(HIKE, photoId) },
        "imports a GPX file" to {
            repository.importGpxBytes(TestFixtures.thumseeLoopFastGpxBytes(), "thumsee.gpx")
        },
        "adds a shared hike" to {
            val read = SharedHikeDocument.read(SharedHikeFixtures.goldenText(SharedHikeFixtures.THUMSEE_WALK))
            repository.saveSharedHike((read as SharedHikeDocumentRead.Read).hike, HikeId("shared"), 0L)
        },
        "saves a drawn trail" to {
            repository.saveDrawnTrail("Ridge", RouteGeometry.routeLengthMeters(route), route, madeOnEpochMillis = 0L)
        },
        "adds a community trail" to {
            val trail = CommunityTestFixtures.almbachklammTrail()
            repository.importCommunityTrail(trail.toListing(), trail.route)
        },
        "starts a recording" to {
            repository.createOrClaimRecordingDraft(HikeId("next"), clock.nowEpochMillis(), "Next hike")
        },
        "saves a recording" to { repository.saveDraft(route) },
        "discards a recording" to { repository.deleteRecordingDraft(DRAFT) },
        "starts a walk" to { repository.saveWalkInProgress(HIKE, walkAlong(route)) },
        "ends a walk" to { repository.finishWalk(walkAlong(route), clock.nowEpochMillis(), TrailWalkEndReason.ENDED) },
        "moves a hike in the list" to { repository.saveCustomHikeOrder(listOf(HIKE)) },
        "sorts the list" to { repository.clearCustomHikeOrder() }
    )

    private suspend fun HikeRepository.saveDraft(route: List<RouteCoordinate>) = finalizeRecordingDraft(
        hikeId = DRAFT,
        title = "Evening hike",
        customName = null,
        startedAtEpochMillis = clock.nowEpochMillis(),
        endedAtEpochMillis = clock.nowEpochMillis() + STOP_AFTER_MILLIS,
        prepared = PreparedRecording(
            route = route,
            distanceMeters = RouteGeometry.routeLengthMeters(route),
            routeLengthMeters = RouteGeometry.routeLengthMeters(route),
            recordedSeconds = 60.0,
            elevationGainMeters = null,
            elevationLossMeters = null,
            startedAtEpochMillis = clock.nowEpochMillis()
        )
    )

    private fun walkAlong(route: List<RouteCoordinate>) = TrailWalkRecord(
        hikeId = HIKE.value,
        startedAtEpochMillis = clock.nowEpochMillis(),
        coverage = TrailWalkCoverage().withRecordedMatch(0.0).withRecordedMatch(250.0),
        routeDistanceMeters = RouteGeometry.routeLengthMeters(route),
        routeRevision = TrailWalkRecord.routeRevision(route)
    )

    /** The hikes, draft included, with their lines, places and photos, their walks and their files. */
    private suspend fun storedState(repository: HikeRepository): List<Any?> = listOf(
        portableDb.hikeDao().getHikeCount(),
        repository.observeHike(HIKE).first(),
        repository.observeHike(DRAFT).first(),
        repository.observeWalks(HIKE).first(),
        localDb.hikeLocalStateDao().observeAll().first(),
        photosDir.walkTopDown().filter { it.isFile }.map { it.name }.toSet()
    )

    /** Waits for every write or removal the repository handed to the application scope. */
    private suspend fun awaitHealthConnect() {
        while (true) {
            val running = applicationJob.children.toList()
            if (running.isEmpty()) return
            running.joinAll()
        }
    }

    /** The repository screens use: the library, with what it does for Health Connect and kept tiles. */
    private fun TestScope.createRepository(): HikeRepository {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val (directory, photoStore) = createTestPhotoStore(dispatcher)
        photosDir = directory
        val library = createTestHikeRepository(
            context = ApplicationProvider.getApplicationContext(),
            portableDb = portableDb,
            localDb = localDb,
            photoStore = photoStore,
            dispatcher = dispatcher,
            clock = clock
        )
        healthExport = HealthConnectHikeExport(
            gateway = gateway,
            exportDao = localDb.healthConnectExportDao(),
            hikes = library,
            userSettingsRepository = settings,
            clock = clock,
            applicationScope = CoroutineScope(applicationJob + dispatcher),
            ioDispatcher = dispatcher
        )
        val synced: HikeRepository = HealthConnectAwareHikeRepository(library, healthExport)
        return KeptTileAwareHikeRepository(synced, tiles, LibraryStorage.Durable)
    }

    private companion object {
        val DRAFT = HikeId("draft")
        val STYLE = RouteStyleUpdate("#D85A17", RouteBorder.WHITE_HEX, 5.5, RouteLinePattern.DASHED)
        val TILE = KeptTileKey(KeptTileSource.OPENHIKES_BASEMAP, 14, 8775, 5725)
        val BENCH = TrailPoint(
            id = "bench",
            hikeId = HIKE,
            coordinate = GeoCoordinate(47.7190, 12.8317),
            name = "Bench",
            symbol = TrailPlaceSymbol.VIEWPOINT.rawValue
        )
    }
}
