package app.openhikes.core.data

import android.content.Context
import android.database.sqlite.SQLiteDiskIOException
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.OpenHikesLocalDatabase
import app.openhikes.core.database.RouteBlobCodec
import app.openhikes.core.database.dao.HikeDao
import app.openhikes.core.database.dao.HikeLocalStateDao
import app.openhikes.core.database.entity.HikeLocalStateEntity
import app.openhikes.core.database.entity.HikeRouteChunkEntity
import app.openhikes.core.model.EditedLine
import app.openhikes.core.model.ElevationFetchResult
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.GpxImportResult
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeTrailBreakdowns
import app.openhikes.core.model.PreparedRecording
import app.openhikes.core.model.RouteBoundary
import app.openhikes.core.model.RouteCarriedEnds
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteEditOutcome
import app.openhikes.core.model.RouteEditRefusal
import app.openhikes.core.model.RouteElevationRevision
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.RoutePath
import app.openhikes.core.model.RouteStep
import app.openhikes.core.model.RouteSteps
import app.openhikes.core.model.RouteTrim
import app.openhikes.core.model.RouteTrimHandle
import app.openhikes.core.model.TrailBreakdown
import app.openhikes.core.model.TrailDifficulty
import app.openhikes.core.model.TrailSurface
import app.openhikes.core.model.TrailWalkEndReason
import app.openhikes.core.model.TrailWalkRecord
import app.openhikes.core.model.samplesOf
import app.openhikes.core.testing.FakeCommonsPhotoSource
import app.openhikes.core.testing.FakeRouteElevationSource
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.TestFixtures
import com.google.common.truth.Truth.assertThat
import java.time.Instant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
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

    @Test
    fun damagedOriginalCannotReplaceTheEditEvenIfItWasIntactWhenTheEditorOpened() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val repo = createRepository(LaunchConfig(), dispatcher)
        val hikeId = HikeId("damaged-original")
        val dao = portableDb.hikeDao()
        val route = sampleWalkThenDriveRoute(1_780_000_000_000L)
        val length = RouteGeometry.routeLengthMeters(route)
        seedRecordedHikeWithExtraWalk(repo, hikeId, route, length, dispatcher)
        val chunks = RouteBlobCodec.encodeChunked(route, maxChunkBytes = 150).mapIndexed { index, blob ->
            HikeRouteChunkEntity(hikeId.value, index, blob)
        }
        dao.updateExistingHikeWithRoute(dao.getHikeById(hikeId.value)!!, chunks)
        val edited = saveEdit(repo, hikeId, range = 0.0..length * 0.8)
        val opened = repo.loadRouteEditSources(hikeId)!!
        assertThat(opened.saved).isEqualTo(route)
        val hike = dao.getHikeById(hikeId.value)
        val active = dao.getRouteChunks(hikeId.value)
        val walks = repo.observeWalks(hikeId).first()
        val original = dao.getOriginalRouteChunks(hikeId.value)
        assertThat(original.map { it.chunkIndex }).containsExactly(0, 1, 2).inOrder()
        val (first, middle, last) = original

        for (damaged in listOf(
            listOf(first, last),
            listOf(middle, last),
            listOf(first, middle.copy(chunkBlob = byteArrayOf(1)), last),
            // A gap is enough to refuse even when the remaining bytes still decode.
            listOf(first, middle.copy(chunkIndex = 2), last.copy(chunkIndex = 3))
        )) {
            dao.replaceOriginalRouteChunks(hikeId.value, damaged)
            val sources = repo.loadRouteEditSources(hikeId)!!
            assertThat(sources.isMissingOriginal).isTrue()
            assertThat(sources.saved).isEqualTo(edited)
            assertThat(repo.revertRouteEdit(hikeId, opened.current))
                .isEqualTo(RouteEditOutcome.Refused(RouteEditRefusal.NO_ORIGINAL))
            assertThat(dao.getHikeById(hikeId.value)).isEqualTo(hike)
            assertThat(dao.getRouteChunks(hikeId.value)).isEqualTo(active)
            assertThat(dao.getOriginalRouteChunks(hikeId.value)).isEqualTo(damaged)
            assertThat(repo.observeWalks(hikeId).first()).isEqualTo(walks)
        }

        dao.replaceOriginalRouteChunks(hikeId.value, original)
        assertThat(repo.revertRouteEdit(hikeId, opened.current)).isEqualTo(RouteEditOutcome.Saved(route))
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

    @Test
    fun heightsFilledInWhileEditingNeitherRefuseTheEditNorAreLostWithIt() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val repo = createRepository(LaunchConfig(), dispatcher)
        val hikeId = HikeId("no-heights")
        val opened = sampleWalkThenDriveRoute(1_780_000_000_000L).map { it.copy(elevationMeters = null) }
        val length = RouteGeometry.routeLengthMeters(opened)
        seedRecordedHikeWithExtraWalk(repo, hikeId, opened, length, dispatcher)
        val edited = trimmed(opened, length * 0.1..length * 0.7)

        fillHeights(repo, hikeId, opened)
        val filled = repo.observeHike(hikeId).first()!!.route
        assertThat(filled).isNotEqualTo(opened)
        val expected = trimmed(filled, length * 0.1..length * 0.7).route

        assertThat(repo.applyRouteEdit(hikeId, expectedCurrentRoute = opened, edited = edited))
            .isEqualTo(RouteEditOutcome.Saved(expected))

        assertThat(expected.all { it.elevationMeters != null }).isTrue()
        assertThat(repo.observeHike(hikeId).first()!!.route).isEqualTo(expected)
        val localState = repo.observeLocalState(hikeId).first()!!
        assertThat(localState.elevationRouteRevision).isEqualTo(RouteElevationRevision.of(expected))
        assertThat(localState.climbMeters).isGreaterThan(0.0)
        // The original kept by this first edit is the line as stored, heights included.
        assertThat(repo.loadRouteEditSources(hikeId)!!.saved).isEqualTo(filled)
        assertThat(repo.revertRouteEdit(hikeId, expected)).isEqualTo(RouteEditOutcome.Saved(filled))
    }

    @Test
    fun heightsThatCameAfterAnEarlierEditNeitherRefuseTheNextNorLeaveItAGap() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val repo = createRepository(LaunchConfig(), dispatcher)
        val hikeId = HikeId("edited-before-heights")
        val original = sampleWalkThenDriveRoute(1_780_000_000_000L).map { it.copy(elevationMeters = null) }
        val length = RouteGeometry.routeLengthMeters(original)
        seedRecordedHikeWithExtraWalk(repo, hikeId, original, length, dispatcher)
        val first = trimmed(original, 0.0..length * 0.8)
        assertThat(repo.applyRouteEdit(hikeId, original, first)).isEqualTo(RouteEditOutcome.Saved(first.route))

        // The editor opens on the first edit, then its heights land.
        fillHeights(repo, hikeId, first.route)
        val second = trimmed(original, 0.0..length * 0.5, replacing = first.route)
        val saved = repo.applyRouteEdit(hikeId, expectedCurrentRoute = first.route, edited = second)

        // It is cut from the original, which has no heights: the points it keeps bring theirs along.
        val route = (saved as RouteEditOutcome.Saved).route
        assertThat(route.map { it.coordinate }).isEqualTo(second.route.map { it.coordinate })
        assertThat(route.all { it.elevationMeters != null }).isTrue()
        assertThat(repo.observeHike(hikeId).first()!!.route).isEqualTo(route)

        // Ground the first edit cut off was never read, so the page is left to read all of it again.
        val wider = saveEdit(repo, hikeId, range = 0.0..length * 0.9)
        assertThat(wider.all { it.elevationMeters == null }).isTrue()
        fillHeights(repo, hikeId, wider)
        assertThat(repo.observeHike(hikeId).first()!!.route.all { it.elevationMeters != null }).isTrue()
        assertThat(repo.revertRouteEdit(hikeId, expectedCurrentRoute = wider))
            .isEqualTo(RouteEditOutcome.Saved(original))
    }

    @Test
    fun heightsReadForAReroutedStretchStayWhenTheHikeIsEditedAgain() = runTest {
        val repo = createRepository(LaunchConfig(), UnconfinedTestDispatcher(testScheduler))
        val hikeId = HikeId("rerouted-then-trimmed")
        rerouteWhileHeightsArrive(repo, hikeId)
        val stored = repo.observeHike(hikeId).first()!!.route
        assertThat(stored.all { it.elevationMeters != null }).isTrue()

        val saved = saveEdit(repo, hikeId, reroute, range = 0.0..RouteGeometry.routeLengthMeters(stored) - 50.0)

        assertThat(saved.all { it.elevationMeters != null }).isTrue()
        val drawn = stored.indices.filter { stored[it].coordinate in detour }
        assertThat(drawn).hasSize(detour.size)
        assertThat(drawn.map { saved[it] }).isEqualTo(drawn.map { stored[it] })
        assertThat(repo.observeHike(hikeId).first()!!.route).isEqualTo(saved)
        assertThat(repo.observeLocalState(hikeId).first()!!.elevationRouteRevision)
            .isEqualTo(RouteElevationRevision.of(saved))
    }

    @Test
    fun undoingTheRerouteOrRevertingItInTheNextVisitKeepsEveryHeight() = runTest {
        val repo = createRepository(LaunchConfig(), UnconfinedTestDispatcher(testScheduler))
        val undone = HikeId("reroute-undone")
        val filled = rerouteWhileHeightsArrive(repo, undone)
        val length = RouteGeometry.routeLengthMeters(filled)

        val saved = saveEdit(repo, undone, range = 0.0..length - 50.0)
        assertThat(saved).isEqualTo(trimmed(filled, 0.0..length - 50.0).route)
        assertThat(saved.all { it.elevationMeters != null }).isTrue()

        val reverted = HikeId("reroute-reverted")
        val original = rerouteWhileHeightsArrive(repo, reverted)
        val stored = repo.observeHike(reverted).first()!!.route
        assertThat(repo.revertRouteEdit(reverted, stored)).isEqualTo(RouteEditOutcome.Saved(original))
        assertThat(original.all { it.elevationMeters != null }).isTrue()
    }

    @Test
    fun aSecondRerouteLeavesTheWholeLineToBeReadAgain() = runTest {
        val repo = createRepository(LaunchConfig(), UnconfinedTestDispatcher(testScheduler))
        val hikeId = HikeId("rerouted-twice")
        rerouteWhileHeightsArrive(repo, hikeId)
        val along = RouteTrim.distances(repo.observeHike(hikeId).first()!!.route)
        val another = RouteStep.Replace(
            startMeters = along[8],
            endMeters = along[10],
            path = RoutePath.fromCoordinates(listOf(GeoCoordinate(47.7262, 12.8431)))
        )

        val saved = saveEdit(repo, hikeId, reroute + another)

        assertThat(saved.all { it.elevationMeters == null }).isTrue()
        fillHeights(repo, hikeId, saved)
        assertThat(repo.observeHike(hikeId).first()!!.route.all { it.elevationMeters != null }).isTrue()
    }

    @Test
    fun heightsAHikeWasRecordedWithAreNeverTakenAway() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val repo = createRepository(LaunchConfig(), dispatcher)
        val hikeId = HikeId("recorded-with-heights")
        val recorded = sampleWalkThenDriveRoute(1_780_000_000_000L)
        val length = RouteGeometry.routeLengthMeters(recorded)
        seedRecordedHikeWithExtraWalk(repo, hikeId, recorded, length, dispatcher)
        val measured = recorded.associate { it.coordinate to it.elevationMeters }

        val rerouted = saveEdit(repo, hikeId, reroute)
        val saved = saveEdit(repo, hikeId, reroute, range = 0.0..RouteTrim.distances(rerouted)[8])

        // The stretch drawn along another path has none, and nothing says where the others came from.
        for (point in rerouted + saved) {
            assertThat(point.elevationMeters).isEqualTo(measured[point.coordinate])
        }
        assertThat(saved.count { it.elevationMeters == null }).isEqualTo(detour.size)
    }

    @Test
    fun theEditorIsNeverGivenOneSavesRecordWithAnothersLine() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val hikeId = HikeId("two-saves")
        val original = sampleWalkThenDriveRoute(1_780_000_000_000L)
        val length = RouteGeometry.routeLengthMeters(original)
        val first = trimmed(original, 0.0..length * 0.8)
        val second = trimmed(original, 0.0..length * 0.5, replacing = first.route)
        val writer = createRepository(LaunchConfig(), dispatcher)
        seedRecordedHikeWithExtraWalk(writer, hikeId, original, length, dispatcher)
        assertThat(writer.applyRouteEdit(hikeId, original, first)).isEqualTo(RouteEditOutcome.Saved(first.route))

        // The second save lands between two reads wherever no transaction keeps it out.
        val stored = portableDb.hikeDao()
        var hasLanded = false
        val interrupted = object : HikeDao by stored {
            override suspend fun getRouteChunks(hikeId: String): List<HikeRouteChunkEntity> {
                if (!hasLanded && !portableDb.inTransaction()) {
                    hasLanded = true
                    writer.applyRouteEdit(HikeId(hikeId), first.route, second)
                }
                return stored.getRouteChunks(hikeId)
            }
        }
        val sources = createRepository(LaunchConfig(), dispatcher, interrupted).loadRouteEditSources(hikeId)!!

        assertThat(sources.edit?.describes(sources.current)).isTrue()
        assertThat(sources.edit?.original).isNotNull()
        assertThat(sources.saved).isEqualTo(original)
        assertThat(sources.distanceMeters).isWithin(1.0).of(RouteGeometry.routeLengthMeters(sources.current))
    }

    @Test
    fun aLineThatReallyChangedIsNeverWrittenOver() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val repo = createRepository(LaunchConfig(), dispatcher)
        val hikeId = HikeId("changed-line")
        val opened = sampleWalkThenDriveRoute(1_780_000_000_000L).map { it.copy(elevationMeters = null) }
        val length = RouteGeometry.routeLengthMeters(opened)
        seedRecordedHikeWithExtraWalk(repo, hikeId, opened, length, dispatcher)
        val edited = trimmed(opened, 0.0..length * 0.5)
        val filled = opened.map { it.copy(elevationMeters = 500.0) }
        val changedPoint = filled[3]

        for (change in listOf(
            changedPoint.copy(longitude = changedPoint.longitude + 0.0001),
            changedPoint.copy(boundary = RouteBoundary.PAUSED),
            changedPoint.copy(timestampEpochMillis = null)
        )) {
            val stored = filled.toMutableList().also { it[3] = change }
            val entity = portableDb.hikeDao().getHikeById(hikeId.value)!!
            val chunks = RouteBlobCodec.encodeChunked(stored).mapIndexed { index, blob ->
                HikeRouteChunkEntity(hikeId = hikeId.value, chunkIndex = index, chunkBlob = blob)
            }
            portableDb.hikeDao().updateExistingHikeWithRoute(entity, chunks)

            assertThat(repo.applyRouteEdit(hikeId, opened, edited))
                .isEqualTo(RouteEditOutcome.Refused(RouteEditRefusal.LINE_CHANGED))
            assertThat(repo.revertRouteEdit(hikeId, opened))
                .isEqualTo(RouteEditOutcome.Refused(RouteEditRefusal.LINE_CHANGED))
            assertThat(repo.observeHike(hikeId).first()!!.route).isEqualTo(stored)
        }
    }

    @Test
    fun anEditAndARevertThatLandedAreSavedThoughTheClimbCannotBeCached() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val hikeId = HikeId("damaged-cache")
        val route = sampleWalkThenDriveRoute(1_780_000_000_000L)
        val length = RouteGeometry.routeLengthMeters(route)
        seedRecordedHikeWithExtraWalk(createRepository(LaunchConfig(), dispatcher), hikeId, route, length, dispatcher)
        val unreadable = object : HikeLocalStateDao by localDb.hikeLocalStateDao() {
            override suspend fun getByHikeId(hikeId: String): HikeLocalStateEntity? = throw SQLiteDiskIOException()

            override suspend fun upsertElevationMetrics(
                hikeId: String,
                climbMeters: Double?,
                descentMeters: Double?,
                elevationRouteRevision: String?
            ) = throw SQLiteDiskIOException()
        }
        val repo = createRepository(LaunchConfig(), dispatcher, hikeLocalStateDao = unreadable)
        val edited = trimmed(route, 0.0..length * 0.5)

        assertThat(repo.applyRouteEdit(hikeId, route, edited)).isEqualTo(RouteEditOutcome.Saved(edited.route))
        assertThat(repo.loadRouteEditSources(hikeId)!!.current).isEqualTo(edited.route)

        assertThat(repo.revertRouteEdit(hikeId, edited.route)).isEqualTo(RouteEditOutcome.Saved(route))
        assertThat(repo.loadRouteEditSources(hikeId)!!.current).isEqualTo(route)
    }

    @Test
    fun anEditedLineWithoutHeightsKeepsNoClimbOfTheOldOneThoughTheCacheCannotBeRead() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val hikeId = HikeId("unread-cache")
        val route = sampleWalkThenDriveRoute(1_780_000_000_000L).map { it.copy(elevationMeters = null) }
        val length = RouteGeometry.routeLengthMeters(route)
        seedRecordedHikeWithExtraWalk(createRepository(LaunchConfig(), dispatcher), hikeId, route, length, dispatcher)
        localDb.hikeLocalStateDao().upsertElevationMetrics(hikeId.value, 120.0, 80.0, "old line")
        val unreadable = object : HikeLocalStateDao by localDb.hikeLocalStateDao() {
            override suspend fun getByHikeId(hikeId: String): HikeLocalStateEntity? = throw SQLiteDiskIOException()
        }
        val repo = createRepository(LaunchConfig(), dispatcher, hikeLocalStateDao = unreadable)

        val outcome = repo.applyRouteEdit(hikeId, route, trimmed(route, 0.0..length * 0.5))

        assertThat(outcome).isInstanceOf(RouteEditOutcome.Saved::class.java)
        val cached = localDb.hikeLocalStateDao().getByHikeId(hikeId.value)!!
        assertThat(cached.climbMeters).isNull()
        assertThat(cached.descentMeters).isNull()
    }

    private fun trimmed(
        whole: List<RouteCoordinate>,
        range: ClosedFloatingPointRange<Double>,
        replacing: List<RouteCoordinate> = whole
    ): EditedLine = EditedLine.build(
        whole = whole,
        distances = RouteTrim.distances(whole),
        cuts = EditedLine.Cuts(range = range),
        replacing = replacing
    )!!

    /** Another way from the third point of the sample walk to its fifth. */
    private val detour = listOf(GeoCoordinate(47.7206, 12.8325), GeoCoordinate(47.7215, 12.8326))
    private val reroute = RouteTrim.distances(sampleWalkThenDriveRoute(1_780_000_000_000L)).let { along ->
        listOf(RouteStep.Replace(along[2], along[4], RoutePath.fromCoordinates(detour)))
    }

    /** Saves [steps] and [range] as another visit to the editor would, and returns the line that was stored. */
    private suspend fun saveEdit(
        repo: OfflineFirstHikeRepository,
        hikeId: HikeId,
        steps: List<RouteStep> = emptyList(),
        range: ClosedFloatingPointRange<Double>? = null,
        beforeSaving: suspend () -> Unit = {}
    ): List<RouteCoordinate> {
        val sources = repo.loadRouteEditSources(hikeId)!!
        val applied = RouteSteps.applying(steps, sources.whole().route)
        val edited = EditedLine.build(
            whole = applied.route,
            distances = RouteTrim.distances(applied.route),
            cuts = EditedLine.Cuts(range = range),
            replacing = sources.current,
            steps = EditedLine.Steps(made = steps, recordedSeconds = applied.recordedSeconds)
        )!!
        beforeSaving()
        return (repo.applyRouteEdit(hikeId, sources.current, edited) as RouteEditOutcome.Saved).route
    }

    /**
     * A hike without heights whose first ones come while a [reroute] is made: that is saved without any,
     * and the page reads them again. Returns the original kept with the edit, which has its own.
     */
    private suspend fun TestScope.rerouteWhileHeightsArrive(
        repo: OfflineFirstHikeRepository,
        hikeId: HikeId
    ): List<RouteCoordinate> {
        val opened = sampleWalkThenDriveRoute(1_780_000_000_000L).map { it.copy(elevationMeters = null) }
        val length = RouteGeometry.routeLengthMeters(opened)
        seedRecordedHikeWithExtraWalk(repo, hikeId, opened, length, UnconfinedTestDispatcher(testScheduler))
        val saved = saveEdit(repo, hikeId, reroute, beforeSaving = { fillHeights(repo, hikeId, opened) })
        assertThat(saved.all { it.elevationMeters == null }).isTrue()
        fillHeights(repo, hikeId, saved)
        return repo.loadRouteEditSources(hikeId)!!.saved
    }

    /** Fills in heights the way the hike's page does, from readings that climb along [route]. */
    private suspend fun fillHeights(repo: OfflineFirstHikeRepository, hikeId: HikeId, route: List<RouteCoordinate>) {
        val source = FakeRouteElevationSource(
            handler = { asked -> ElevationFetchResult.Heights(asked.indices.map { 500.0 + it * 10.0 }) }
        )
        assertThat(repo.fillHikeElevation(hikeId, source.samplesOf(route)!!).getOrThrow()).isTrue()
    }

    private fun createRepository(
        config: LaunchConfig,
        dispatcher: kotlinx.coroutines.CoroutineDispatcher,
        hikeDao: HikeDao = portableDb.hikeDao(),
        hikeLocalStateDao: HikeLocalStateDao = localDb.hikeLocalStateDao()
    ): OfflineFirstHikeRepository {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val (_, photoStore) = createTestPhotoStore(dispatcher, context)
        return OfflineFirstHikeRepository(
            context = context,
            database = portableDb,
            hikeDao = hikeDao,
            trailPointDao = portableDb.trailPointDao(),
            hikePhotoDao = portableDb.hikePhotoDao(),
            hikeWalkDao = portableDb.hikeWalkDao(),
            hikeLocalStateDao = hikeLocalStateDao,
            photoStore = photoStore,
            photoLibraryMirror = TestPhotoLibraryMirror(),
            photoFileIo = TestPhotoFileIo(),
            commonsPhotoSource = FakeCommonsPhotoSource(),
            communityStagingManager = createTestStagingManager(dispatcher),
            gpxFileSource = object : GpxFileSource {
                override suspend fun read(uriString: String): GpxFilePayload? = null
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
