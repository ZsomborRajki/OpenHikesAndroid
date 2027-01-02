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
import app.openhikes.core.model.RouteBorder
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteEditOutcome
import app.openhikes.core.model.RouteHeightSamples
import app.openhikes.core.model.RouteLinePattern
import app.openhikes.core.model.RouteStep
import app.openhikes.core.model.RouteSteps
import app.openhikes.core.model.RouteStyleUpdate
import app.openhikes.core.model.RouteTrim
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.model.TrailVersion
import app.openhikes.core.model.TrailWalkCoverage
import app.openhikes.core.model.TrailWalkEndReason
import app.openhikes.core.model.TrailWalkRecord
import app.openhikes.core.testing.FakeCommonsPhotoSource
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** What [HikeRepository.trailVersions] tells apart in the stored library, and what it does not. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class TrailVersionsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var portableDb: OpenHikesDatabase
    private lateinit var localDb: OpenHikesLocalDatabase

    @Before
    fun setUp() {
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
    fun aNameAndAReversedLineMakeAnotherVersionARevertTheFirstAndADeletionNone() = runTest {
        val repo = repository()
        val id = repo.savedTrail()
        val saved = repo.version(id)
        assertThat(saved).isEqualTo(TrailVersion("Ridge", LENGTH_METERS, ROUTE.size, lineRevision = null))

        repo.renameHike(id, "Sunny Ridge").getOrThrow()
        val renamed = repo.version(id)
        assertThat(renamed).isEqualTo(saved?.copy(title = "Sunny Ridge"))

        val reversal = reversed()
        assertThat(repo.applyRouteEdit(id, ROUTE, reversal)).isInstanceOf(RouteEditOutcome.Saved::class.java)
        val turned = repo.version(id)
        assertThat(turned?.pointCount).isEqualTo(renamed?.pointCount)
        assertThat(turned?.lineRevision).isEqualTo(reversal.revision)

        assertThat(repo.revertRouteEdit(id, reversal.route)).isInstanceOf(RouteEditOutcome.Saved::class.java)
        assertThat(repo.version(id)).isEqualTo(renamed)

        repo.deleteHike(id).getOrThrow()
        assertThat(repo.trailVersions.first()).isEmpty()
    }

    @Test
    fun heightsAWalkAPlaceAndALookLeaveTheVersionAsItWas() = runTest {
        val repo = repository()
        val id = repo.savedTrail()
        val saved = repo.version(id)

        val samples = RouteHeightSamples(
            routePointCount = ROUTE.size,
            indexes = listOf(0, 2),
            coordinates = listOf(ROUTE[0], ROUTE[2]),
            heights = listOf(500.0, 700.0),
            routeRevision = TrailWalkRecord.routeRevision(ROUTE)
        )
        assertThat(repo.fillHikeElevation(id, samples).getOrThrow()).isTrue()
        val walk = TrailWalkRecord(
            hikeId = id.value,
            startedAtEpochMillis = 20_000L,
            coverage = TrailWalkCoverage().withRecordedMatch(0.0).withRecordedMatch(LENGTH_METERS),
            routeDistanceMeters = LENGTH_METERS,
            routeRevision = TrailWalkRecord.routeRevision(ROUTE)
        )
        repo.finishWalk(walk, endedAtEpochMillis = 140_000L, reason = TrailWalkEndReason.ENDED).getOrThrow()
        repo.addPlace(id, TrailPoint("place", id, GeoCoordinate(47.714, 12.83), name = "Bench")).getOrThrow()
        repo.updateRouteStyle(id, RouteStyleUpdate("#D85A17", RouteBorder.WHITE_HEX, 5.5, RouteLinePattern.DASHED))
            .getOrThrow()

        assertThat(repo.version(id)).isEqualTo(saved)
    }

    @Test
    fun anEditRecordThatCannotBeReadHasNoRevision() = runTest {
        val repo = repository()
        val id = repo.savedTrail()
        val row = checkNotNull(portableDb.hikeDao().getHikeById(id.value))

        portableDb.hikeDao().updateHike(row.copy(routeEditJson = "{\"lineRevision\":"))

        assertThat(repo.version(id)?.lineRevision).isNull()
    }

    private suspend fun HikeRepository.version(id: HikeId): TrailVersion? = trailVersions.first()[id]

    private suspend fun HikeRepository.savedTrail(): HikeId = saveDrawnTrail(
        title = "Ridge",
        distanceMeters = LENGTH_METERS,
        route = ROUTE,
        madeOnEpochMillis = 10_000L
    ).getOrThrow().id

    private fun reversed(): EditedLine {
        val applied = RouteSteps.applying(listOf(RouteStep.Reverse), ROUTE)
        return checkNotNull(
            EditedLine.build(
                whole = applied.route,
                distances = RouteTrim.distances(applied.route),
                cuts = EditedLine.Cuts(),
                replacing = ROUTE
            )
        )
    }

    private fun TestScope.repository(): HikeRepository {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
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
            launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
            clock = TestClock(),
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher
        )
    }

    private companion object {
        const val LENGTH_METERS = 445.0
        val ROUTE = listOf(
            RouteCoordinate(47.7100, 12.8300),
            RouteCoordinate(47.7120, 12.8310),
            RouteCoordinate(47.7140, 12.8300)
        )
    }
}
