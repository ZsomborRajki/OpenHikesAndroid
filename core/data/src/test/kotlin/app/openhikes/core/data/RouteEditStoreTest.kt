package app.openhikes.core.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.OpenHikesLocalDatabase
import app.openhikes.core.model.EditedLine
import app.openhikes.core.model.GpxImportResult
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeTrailBreakdowns
import app.openhikes.core.model.PreparedRecording
import app.openhikes.core.model.RouteCarriedEnds
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteEditOutcome
import app.openhikes.core.model.RouteEditRefusal
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.RouteStep
import app.openhikes.core.model.RouteSteps
import app.openhikes.core.model.RouteTrim
import app.openhikes.core.model.TrailBreakdown
import app.openhikes.core.model.TrailDifficulty
import app.openhikes.core.model.TrailSurface
import app.openhikes.core.model.TrailWalkEndReason
import app.openhikes.core.model.TrailWalkRecord
import app.openhikes.core.testing.FakeCommonsPhotoSource
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.TestFixtures
import com.google.common.truth.Truth.assertThat
import java.time.Instant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class RouteEditStoreTest {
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
    fun editSavesOriginalUpdatesRecordedWalkLeavesOtherWalksAloneAndRevertRestoresAll() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val repo = createRepository(LaunchConfig(), dispatcher)
        val hikeId = HikeId("recorded-drive")
        val route = sampleWalkThenDriveRoute(startMillis = 1_780_000_000_000L)
        val originalLength = RouteGeometry.routeLengthMeters(route)
        val otherWalk = seedRecordedHikeWithExtraWalk(repo, hikeId, route, originalLength, dispatcher)

        val distances = RouteTrim.distances(route)
        val edited = EditedLine.build(
            whole = route,
            distances = distances,
            cuts = EditedLine.Cuts(range = 0.0..distances[5]),
            replacing = route
        )!!

        val outcome = repo.applyRouteEdit(hikeId, expectedCurrentRoute = route, edited = edited)
        assertThat(outcome).isEqualTo(RouteEditOutcome.Saved(edited.route))

        val updatedHike = repo.observeHike(hikeId).first()!!
        assertThat(updatedHike.route).isEqualTo(edited.route)
        assertThat(updatedHike.distanceMeters).isWithin(1.0).of(edited.lengthMeters)

        val walksAfterEdit = repo.observeWalks(hikeId).first()
        val recordedAfterEdit = walksAfterEdit.first { it.endReason == TrailWalkEndReason.RECORDED }
        assertThat(recordedAfterEdit.routeDistanceMeters).isWithin(1.0).of(edited.lengthMeters)
        assertThat(recordedAfterEdit.routeRevision).isEqualTo(edited.revision)
        assertThat(walksAfterEdit.first { it.id == otherWalk.id }).isEqualTo(otherWalk)

        val sources = repo.loadRouteEditSources(hikeId)!!
        assertThat(sources.saved).isEqualTo(route)
        assertThat(sources.current).isEqualTo(edited.route)
        assertThat(sources.edit?.original).isNotNull()

        val reverted = repo.revertRouteEdit(hikeId, expectedCurrentRoute = edited.route)
        assertThat(reverted).isEqualTo(RouteEditOutcome.Saved(route))

        val restoredHike = repo.observeHike(hikeId).first()!!
        assertThat(restoredHike.route).isEqualTo(route)
        assertThat(restoredHike.distanceMeters).isWithin(0.1).of(originalLength)
        val recordedAfterRevert = repo.observeWalks(hikeId).first()
            .first { it.endReason == TrailWalkEndReason.RECORDED }
        assertThat(recordedAfterRevert.routeDistanceMeters).isWithin(0.1).of(originalLength)
        assertThat(recordedAfterRevert.routeRevision).isEqualTo(TrailWalkRecord.routeRevision(route))
        assertThat(repo.loadRouteEditSources(hikeId)!!.edit?.original).isNull()
    }

    private fun sampleWalkThenDriveRoute(startMillis: Long): List<RouteCoordinate> = List(12) { index ->
        RouteCoordinate(
            latitude = 47.71842 + index * 0.0009,
            longitude = 12.83177 + if (index > 5) (index - 5) * 0.004 else 0.0,
            elevationMeters = 500.0 + index * 10.0,
            timestampEpochMillis = startMillis + index * if (index <= 5) 75_000L else 20_000L
        )
    }

    private suspend fun seedRecordedHikeWithExtraWalk(
        repo: OfflineFirstHikeRepository,
        hikeId: HikeId,
        route: List<RouteCoordinate>,
        originalLength: Double,
        dispatcher: kotlinx.coroutines.CoroutineDispatcher
    ): app.openhikes.core.model.HikeWalk {
        val startMillis = route.first().timestampEpochMillis!!
        val prepared = PreparedRecording(
            route = route,
            distanceMeters = originalLength,
            routeLengthMeters = originalLength,
            recordedSeconds = RouteTrim.recordedSeconds(route),
            elevationGainMeters = 110.0,
            elevationLossMeters = 0.0,
            startedAtEpochMillis = startMillis
        )
        repo.createOrClaimRecordingDraft(hikeId, startMillis, "Morning Walk").getOrThrow()
        repo.finalizeRecordingDraft(
            hikeId = hikeId,
            title = "Morning Walk",
            customName = null,
            startedAtEpochMillis = startMillis,
            endedAtEpochMillis = route.last().timestampEpochMillis!!,
            prepared = prepared
        ).getOrThrow()
        val otherWalk = TestFixtures.halfLoopWalk(hikeId, originalLength, route)
        val walkStore = WalkPersistenceStore(
            database = portableDb,
            hikeDao = portableDb.hikeDao(),
            hikeWalkDao = portableDb.hikeWalkDao(),
            hikeLocalStateDao = localDb.hikeLocalStateDao(),
            shouldFailFirstSave = { false },
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher
        )
        walkStore.seedWalk(otherWalk)
        return otherWalk
    }

    @Test
    fun refusesStaleExpectedRouteAndSimulatedSaveFailureWithoutMutatingHike() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val repo = createRepository(LaunchConfig(failsFirstSave = true), dispatcher)
        val imported = repo.importGpxBytes(
            TestFixtures.thumseeWalkThenDriveGpxBytes(),
            "${TestFixtures.THUMSEE_WALK_THEN_DRIVE_NAME}.gpx"
        ) as GpxImportResult.Success
        val hikeId = imported.importedHikes.first().id
        val originalHike = repo.observeHike(hikeId).first()!!
        val distances = RouteTrim.distances(originalHike.route)
        val ends = RouteCarriedEnds.found(originalHike.route, distances)
        val edited = EditedLine.build(
            whole = originalHike.route,
            distances = distances,
            cuts = EditedLine.Cuts(range = 0.0..ends.trailing!!.startMeters),
            replacing = originalHike.route
        )!!

        // First save fails due to LaunchConfig(failsFirstSave = true).
        val refusedSave = repo.applyRouteEdit(hikeId, expectedCurrentRoute = originalHike.route, edited = edited)
        assertThat(refusedSave).isEqualTo(RouteEditOutcome.Refused(RouteEditRefusal.NOT_SAVED))
        assertThat(repo.observeHike(hikeId).first()!!.route).isEqualTo(originalHike.route)

        // Mismatched expected route refuses with LINE_CHANGED.
        val refusedChanged = repo.applyRouteEdit(
            hikeId = hikeId,
            expectedCurrentRoute = originalHike.route.drop(1),
            edited = edited
        )
        assertThat(refusedChanged).isEqualTo(RouteEditOutcome.Refused(RouteEditRefusal.LINE_CHANGED))

        // Unreadable route_edit_json is flagged on load and refused on write.
        val entity = portableDb.hikeDao().getHikeById(hikeId.value)!!
        portableDb.hikeDao().updateHike(entity.copy(routeEditJson = "{not-valid-json"))
        assertThat(repo.loadRouteEditSources(hikeId)!!.isUnreadable).isTrue()
        val refusedUnreadable = repo.applyRouteEdit(hikeId, expectedCurrentRoute = originalHike.route, edited = edited)
        assertThat(refusedUnreadable).isEqualTo(RouteEditOutcome.Refused(RouteEditRefusal.NOT_HERE_YET))
    }

    @Test
    fun concurrentSavesFromSameRouteAllowOnlyFirstAndRefuseSecondWithLineChanged() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val repo = createRepository(LaunchConfig(), dispatcher)
        val imported = repo.importGpxBytes(
            TestFixtures.thumseeWalkThenDriveGpxBytes(),
            "${TestFixtures.THUMSEE_WALK_THEN_DRIVE_NAME}.gpx"
        ) as GpxImportResult.Success
        val hikeId = imported.importedHikes.first().id
        val original = repo.observeHike(hikeId).first()!!
        val distances = RouteTrim.distances(original.route)
        val total = distances.last()
        val editOne = EditedLine.build(
            whole = original.route,
            distances = distances,
            cuts = EditedLine.Cuts(range = 0.0..(total * 0.7)),
            replacing = original.route
        )!!
        val editTwo = EditedLine.build(
            whole = original.route,
            distances = distances,
            cuts = EditedLine.Cuts(range = (total * 0.2)..total),
            replacing = original.route
        )!!

        val first = async(dispatcher) { repo.applyRouteEdit(hikeId, original.route, editOne) }
        val second = async(dispatcher) { repo.applyRouteEdit(hikeId, original.route, editTwo) }
        val outcomes = listOf(first.await(), second.await())

        assertThat(outcomes.count { it is RouteEditOutcome.Saved }).isEqualTo(1)
        assertThat(outcomes.count { it == RouteEditOutcome.Refused(RouteEditRefusal.LINE_CHANGED) }).isEqualTo(1)
        val winner = outcomes.filterIsInstance<RouteEditOutcome.Saved>().single().route
        assertThat(repo.observeHike(hikeId).first()!!.route).isEqualTo(winner)
    }

    @Test
    fun revertAndSaveRefuseAndNeverRecreateDeletedHike() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val repo = createRepository(LaunchConfig(), dispatcher)
        val imported = repo.importGpxBytes(
            TestFixtures.thumseeWalkThenDriveGpxBytes(),
            "${TestFixtures.THUMSEE_WALK_THEN_DRIVE_NAME}.gpx"
        ) as GpxImportResult.Success
        val hikeId = imported.importedHikes.first().id
        val original = repo.observeHike(hikeId).first()!!
        val distances = RouteTrim.distances(original.route)
        val edited = EditedLine.build(
            whole = original.route,
            distances = distances,
            cuts = EditedLine.Cuts(range = 0.0..(distances.last() * 0.6)),
            replacing = original.route
        )!!
        assertThat(repo.applyRouteEdit(hikeId, original.route, edited)).isEqualTo(RouteEditOutcome.Saved(edited.route))

        repo.deleteHike(hikeId).getOrThrow()

        assertThat(repo.revertRouteEdit(hikeId, edited.route))
            .isEqualTo(RouteEditOutcome.Refused(RouteEditRefusal.LINE_CHANGED))
        assertThat(repo.applyRouteEdit(hikeId, edited.route, edited))
            .isEqualTo(RouteEditOutcome.Refused(RouteEditRefusal.LINE_CHANGED))
        assertThat(portableDb.hikeDao().getHikeById(hikeId.value)).isNull()
    }

    @Test
    fun reversePreservesTimedHikeDurationWhileClearingPointTimestamps() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val repo = createRepository(LaunchConfig(), dispatcher)
        val imported = repo.importGpxBytes(
            TestFixtures.thumseeWalkThenDriveGpxBytes(),
            "${TestFixtures.THUMSEE_WALK_THEN_DRIVE_NAME}.gpx"
        ) as GpxImportResult.Success
        val hikeId = imported.importedHikes.first().id
        val original = repo.observeHike(hikeId).first()!!
        val originalDuration = requireNotNull(original.durationSeconds)
        assertThat(originalDuration).isGreaterThan(0.0)

        val applied = RouteSteps.applying(listOf(RouteStep.Reverse), original.route)
        val edited = EditedLine.build(
            whole = applied.route,
            distances = RouteTrim.distances(applied.route),
            cuts = EditedLine.Cuts(),
            replacing = original.route,
            steps = EditedLine.Steps(
                made = listOf(RouteStep.Reverse),
                moving = setOf(
                    app.openhikes.core.model.RouteTrimHandle.START,
                    app.openhikes.core.model.RouteTrimHandle.END
                ),
                recordedSeconds = applied.recordedSeconds,
                clockedRoute = applied.clockedRoute
            )
        )!!
        assertThat(edited.route.all { it.timestampEpochMillis == null }).isTrue()
        assertThat(edited.removedSeconds).isEqualTo(0.0)

        assertThat(repo.applyRouteEdit(hikeId, original.route, edited)).isEqualTo(RouteEditOutcome.Saved(edited.route))

        val saved = repo.observeHike(hikeId).first()!!
        assertThat(saved.durationSeconds).isWithin(0.1).of(originalDuration)
    }

    @Test
    fun trailBreakdownsPersistDropStaleRevisionsAndClearOnRouteEditAndRevert() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val repo = createRepository(LaunchConfig(), dispatcher)
        val imported = repo.importGpxBytes(
            TestFixtures.thumseeWalkThenDriveGpxBytes(),
            "${TestFixtures.THUMSEE_WALK_THEN_DRIVE_NAME}.gpx"
        ) as GpxImportResult.Success
        val hikeId = imported.importedHikes.first().id
        val original = repo.observeHike(hikeId).first()!!
        val originalRevision = TrailWalkRecord.routeRevision(original.route)

        val breakdowns = HikeTrailBreakdowns(
            surface = TrailBreakdown.fromMeters(mapOf(TrailSurface.GRAVEL to 700.0, TrailSurface.PAVED to 300.0)),
            difficulty = TrailBreakdown.fromMeters(mapOf(TrailDifficulty.HIKING to 1_000.0))
        )

        // Wrong revision is rejected without writing.
        assertThat(repo.saveTrailBreakdowns(hikeId, "stale-revision", breakdowns).getOrThrow()).isFalse()
        assertThat(repo.observeHike(hikeId).first()!!.needsTrailBreakdowns).isTrue()

        // Matching revision persists both breakdowns.
        assertThat(repo.saveTrailBreakdowns(hikeId, originalRevision, breakdowns).getOrThrow()).isTrue()
        val persisted = repo.observeHike(hikeId).first()!!
        assertThat(persisted.needsTrailBreakdowns).isFalse()
        assertThat(persisted.surfaceBreakdown?.dominant?.category).isEqualTo(TrailSurface.GRAVEL)
        assertThat(persisted.difficultyBreakdown?.dominant?.category).isEqualTo(TrailDifficulty.HIKING)

        // Editing the route wipes stored breakdowns so Hike Detail re-measures the edited line.
        val distances = RouteTrim.distances(original.route)
        val edited = EditedLine.build(
            whole = original.route,
            distances = distances,
            cuts = EditedLine.Cuts(range = 0.0..(distances.last() * 0.6)),
            replacing = original.route
        )!!
        assertThat(repo.applyRouteEdit(hikeId, original.route, edited)).isEqualTo(RouteEditOutcome.Saved(edited.route))
        val afterEdit = repo.observeHike(hikeId).first()!!
        assertThat(afterEdit.surfaceBreakdown).isNull()
        assertThat(afterEdit.difficultyBreakdown).isNull()
        assertThat(afterEdit.needsTrailBreakdowns).isTrue()

        // Saving breakdowns for the edited revision, then reverting, clears them again.
        val editedRevision = TrailWalkRecord.routeRevision(edited.route)
        assertThat(repo.saveTrailBreakdowns(hikeId, editedRevision, breakdowns).getOrThrow()).isTrue()
        assertThat(repo.revertRouteEdit(hikeId, edited.route)).isEqualTo(RouteEditOutcome.Saved(original.route))
        val afterRevert = repo.observeHike(hikeId).first()!!
        assertThat(afterRevert.surfaceBreakdown).isNull()
        assertThat(afterRevert.difficultyBreakdown).isNull()
    }

    private fun createRepository(
        config: LaunchConfig,
        dispatcher: kotlinx.coroutines.CoroutineDispatcher
    ): OfflineFirstHikeRepository {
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
            launchConfigHolder = LaunchConfigHolder(config),
            // The day after the fixture's walk, so its times are not read as still to come.
            clock = TestClock(Instant.parse("2026-07-02T08:00:00Z")),
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher
        )
    }
}
