package app.openhikes.core.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.OpenHikesLocalDatabase
import app.openhikes.core.model.EditedLine
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.PreparedRecording
import app.openhikes.core.model.RouteBoundary
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.RouteTrim
import app.openhikes.core.testing.FakeCommonsPhotoSource
import app.openhikes.core.testing.TestClock
import kotlinx.coroutines.CoroutineDispatcher

internal val HIKE = HikeId("recorded-hike")
internal const val CLIMB_METERS = 70.0
internal val HEIGHTS = List(8) { index -> 500.0 + index * 10.0 }
internal const val STOP_AFTER_MILLIS = 60_000L

/** The repository screens use, the export it files with, and the library underneath both. */
internal data class Wiring(
    val repository: HikeRepository,
    val export: HealthConnectHikeExport,
    val library: OfflineFirstHikeRepository
)

/**
 * Records a walk with two pauses: a ten-minute stop in the middle of the line, and the minute
 * between the last fix and Stop.
 */
internal suspend fun recordTestHike(
    repository: HikeRepository,
    hikeId: HikeId,
    startMillis: Long,
    withHeights: Boolean = true
): List<RouteCoordinate> {
    val route = List(8) { index ->
        RouteCoordinate(
            latitude = 47.71842 + index * 0.0009,
            longitude = 12.83177,
            elevationMeters = HEIGHTS[index].takeIf { withHeights },
            timestampEpochMillis = startMillis + index * 60_000L + if (index >= 4) 600_000L else 0L,
            boundary = if (index == 4) RouteBoundary.PAUSED else null
        )
    }
    val length = RouteGeometry.routeLengthMeters(route)
    repository.createOrClaimRecordingDraft(hikeId, startMillis, "Morning hike").getOrThrow()
    repository.finalizeRecordingDraft(
        hikeId = hikeId,
        title = "Morning hike",
        customName = null,
        startedAtEpochMillis = startMillis,
        endedAtEpochMillis = route.last().timestampEpochMillis!! + STOP_AFTER_MILLIS,
        prepared = PreparedRecording(
            route = route,
            distanceMeters = length,
            routeLengthMeters = length,
            recordedSeconds = RouteTrim.recordedSeconds(route),
            elevationGainMeters = CLIMB_METERS.takeIf { withHeights },
            elevationLossMeters = 0.0.takeIf { withHeights },
            startedAtEpochMillis = startMillis
        )
    ).getOrThrow()
    return route
}

internal fun trimmedEdit(route: List<RouteCoordinate>, endIndex: Int = 3): EditedLine {
    val distances = RouteTrim.distances(route)
    return EditedLine.build(
        whole = route,
        distances = distances,
        cuts = EditedLine.Cuts(range = 0.0..distances[endIndex]),
        replacing = route
    )!!
}

internal fun createTestLibrary(
    portableDb: OpenHikesDatabase,
    localDb: OpenHikesLocalDatabase,
    clock: TestClock,
    dispatcher: CoroutineDispatcher
): OfflineFirstHikeRepository {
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
        clock = clock,
        ioDispatcher = dispatcher,
        defaultDispatcher = dispatcher
    )
}
