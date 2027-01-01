package app.openhikes.core.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.OpenHikesLocalDatabase
import app.openhikes.core.model.EditedLine
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.LibraryHikeFacts
import app.openhikes.core.model.PreparedRecording
import app.openhikes.core.model.RouteBoundary
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteEditOutcome
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.RouteStep
import app.openhikes.core.model.RouteTrim
import app.openhikes.core.model.RouteTrimHandle
import app.openhikes.core.model.RouteTrimLine
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.model.TrailWalkEndReason
import app.openhikes.core.testing.FakeCommonsPhotoSource
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.time.Instant
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** A stretch taken out as far as a pause: what the save writes, and what stays on the hike. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class RouteEditRemovedStretchTest {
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
    fun aRemovedStretchSavedWithItsPauseIsPutRightByTheNextEditAndRevertsToTheOriginal() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val repo = createRepository(dispatcher)
        val hikeId = HikeId("driven-home")
        val route = drivenHomeRoute(1_780_000_000_000L)
        seedRecordedHike(repo, hikeId, route)
        val distances = RouteTrim.distances(route)
        val removed = RouteStep.Pause(distances[5], distances.last())
        // Builds before this one kept the pause and the fix after it.
        val savedThen = route.take(7)
        val edited = EditedLine.build(
            whole = savedThen,
            distances = RouteTrim.distances(savedThen),
            cuts = EditedLine.Cuts(),
            replacing = route,
            steps = EditedLine.Steps(made = listOf(removed), moving = setOf(RouteTrimHandle.END))
        )!!
        assertThat(repo.applyRouteEdit(hikeId, route, edited)).isEqualTo(RouteEditOutcome.Saved(savedThen))
        assertThat(recordedWalk(repo, hikeId).endedAtEpochMillis).isEqualTo(route[6].timestampEpochMillis)

        val sources = repo.loadRouteEditSources(hikeId)!!
        assertThat(sources.current).isEqualTo(savedThen)
        val line = RouteTrimLine.measure(sources, steps = sources.edit!!.steps)
        assertThat(line.route).isEqualTo(route.take(6))
        val next = EditedLine.build(
            whole = line.route,
            distances = line.distances,
            cuts = EditedLine.Cuts(range = distances[1]..line.totalMeters),
            replacing = sources.current,
            cutBefore = line.endsMovedBySteps,
            steps = EditedLine.Steps(line.steps, line.endsMovedBySteps, line.recordedSeconds)
        )!!
        assertThat(repo.applyRouteEdit(hikeId, savedThen, next)).isEqualTo(RouteEditOutcome.Saved(next.route))

        assertThat(next.route).isEqualTo(route.subList(1, 6))
        assertThat(recordedWalk(repo, hikeId).endedAtEpochMillis).isEqualTo(route[5].timestampEpochMillis)
        assertThat(repo.revertRouteEdit(hikeId, next.route)).isEqualTo(RouteEditOutcome.Saved(route))
        assertThat(recordedWalk(repo, hikeId).endedAtEpochMillis).isEqualTo(route.last().timestampEpochMillis)
    }

    @Test
    fun photosAndPlacesOnARemovedStretchStayWhileTheFiguresLeaveItAndItsPauseOut() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val repo = createRepository(dispatcher)
        val hikeId = HikeId("photographed-at-home")
        val route = drivenHomeRoute(1_780_000_000_000L)
        seedRecordedHike(repo, hikeId, route)
        val atHome = route[9]
        repo.addCameraPhoto(
            hikeId = hikeId,
            rawBytes = SeededPhotoGenerator.generateJpeg(1),
            capturedAtEpochMillis = atHome.timestampEpochMillis,
            coordinate = atHome.coordinate
        ).getOrThrow()
        val place = TrailPoint(id = "front-door", hikeId = hikeId, coordinate = atHome.coordinate, name = "Front door")
        assertThat(repo.addPlace(hikeId, place).getOrThrow()).isTrue()
        val before = repo.observeHike(hikeId).first()!!
        assertThat(before.photos).hasSize(1)
        assertThat(before.places).hasSize(1)
        val walkBefore = recordedWalk(repo, hikeId)

        val sources = repo.loadRouteEditSources(hikeId)!!
        val distances = RouteTrim.distances(route)
        val line = RouteTrimLine.measure(sources, steps = listOf(RouteStep.Pause(distances[5], distances.last())))
        val edited = EditedLine.build(
            whole = line.route,
            distances = line.distances,
            cuts = EditedLine.Cuts(),
            replacing = sources.current,
            steps = EditedLine.Steps(line.steps, line.endsMovedBySteps, line.recordedSeconds)
        )!!
        assertThat(repo.applyRouteEdit(hikeId, route, edited)).isEqualTo(RouteEditOutcome.Saved(route.take(6)))

        val after = repo.observeHike(hikeId).first()!!
        assertThat(after.photos).isEqualTo(before.photos)
        assertThat(after.places).isEqualTo(before.places)
        assertThat(after.durationSeconds).isEqualTo(375.0)
        val walk = recordedWalk(repo, hikeId)
        assertThat(walk.endedAtEpochMillis).isEqualTo(route[5].timestampEpochMillis)
        assertThat(walk.durationSeconds).isEqualTo(375.0)
        val outing = LibraryHikeFacts.of(
            hikeId = hikeId,
            title = after.title,
            dateEpochMillis = after.dateEpochMillis,
            distanceMeters = after.distanceMeters,
            isFromCommunity = false,
            route = after.route,
            recordedWalk = walk
        )
        assertThat(outing.clockEndEpochMillis).isEqualTo(route[5].timestampEpochMillis)
        assertThat(outing.distanceMeters).isWithin(0.1).of(distances[5])

        assertThat(repo.revertRouteEdit(hikeId, edited.route)).isEqualTo(RouteEditOutcome.Saved(route))
        val reverted = repo.observeHike(hikeId).first()!!
        assertThat(reverted.photos).isEqualTo(before.photos)
        assertThat(reverted.places).isEqualTo(before.places)
        assertThat(recordedWalk(repo, hikeId)).isEqualTo(walkBefore)
    }

    /** Six points walked, then a pause of half an hour and the way home after it. */
    private fun drivenHomeRoute(startMillis: Long): List<RouteCoordinate> = List(12) { index ->
        RouteCoordinate(
            latitude = 47.71842 + index * 0.0009,
            longitude = 12.83177 + if (index > 5) (index - 5) * 0.004 else 0.0,
            elevationMeters = 500.0 + index * 10.0,
            timestampEpochMillis = startMillis + index * 75_000L + if (index > 5) 1_800_000L else 0L,
            boundary = if (index == 6) RouteBoundary.PAUSED else null
        )
    }

    private suspend fun seedRecordedHike(
        repo: OfflineFirstHikeRepository,
        hikeId: HikeId,
        route: List<RouteCoordinate>
    ) {
        val startMillis = route.first().timestampEpochMillis!!
        val length = RouteGeometry.routeLengthMeters(route)
        repo.createOrClaimRecordingDraft(hikeId, startMillis, "Morning Walk").getOrThrow()
        repo.finalizeRecordingDraft(
            hikeId = hikeId,
            title = "Morning Walk",
            customName = null,
            startedAtEpochMillis = startMillis,
            endedAtEpochMillis = route.last().timestampEpochMillis!!,
            prepared = PreparedRecording(
                route = route,
                distanceMeters = length,
                routeLengthMeters = length,
                recordedSeconds = RouteTrim.recordedSeconds(route),
                elevationGainMeters = 110.0,
                elevationLossMeters = 0.0,
                startedAtEpochMillis = startMillis
            )
        ).getOrThrow()
    }

    private suspend fun recordedWalk(repo: OfflineFirstHikeRepository, hikeId: HikeId) =
        repo.observeWalks(hikeId).first().first { it.endReason == TrailWalkEndReason.RECORDED }

    private fun createRepository(dispatcher: CoroutineDispatcher): OfflineFirstHikeRepository {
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
            bundledGpxFixtureSource = object : BundledGpxFixtureSource {
                override suspend fun loadFixture(fixtureName: String): Pair<String, ByteArray>? = null
            },
            launchConfigHolder = LaunchConfigHolder(LaunchConfig()),
            // The day after the fixture's walk, so its times are not read as still to come.
            clock = TestClock(Instant.parse("2026-07-02T08:00:00Z")),
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher
        )
    }
}
