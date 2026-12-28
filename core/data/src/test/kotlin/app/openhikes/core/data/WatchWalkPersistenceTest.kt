package app.openhikes.core.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.OpenHikesLocalDatabase
import app.openhikes.core.database.RouteBlobCodec
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.PreparedRecording
import app.openhikes.core.model.RecordingPoint
import app.openhikes.core.model.RecordingPointFlags
import app.openhikes.core.model.RecordingPreparation
import app.openhikes.core.model.RecordingPreparationResult
import app.openhikes.core.model.RouteBoundary
import app.openhikes.core.testing.FakeCommonsPhotoSource
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * A walk recorded on the watch, kept in the library: an ordinary finished hike with its pause
 * break and its walk, under the id the watch gave it, however often it is saved.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class WatchWalkPersistenceTest {
    private lateinit var portableDb: OpenHikesDatabase
    private lateinit var localDb: OpenHikesLocalDatabase
    private val startMillis = 1_767_225_600_000L
    private val hikeId = HikeId("2b1f0c4e-9a7d-4c3b-8e21-5f6a7b8c9d0e")

    private val prepared: PreparedRecording by lazy {
        val points = (0 until 20).map { point(it * 5L, it * 10.0) } +
            (0 until 20).map {
                point(
                    600L + it * 5L,
                    1_200.0 + it * 10.0,
                    if (it ==
                        0
                    ) {
                        RecordingPointFlags.RESUMED
                    } else {
                        0
                    }
                )
            }
        (RecordingPreparation.prepare(points, startMillis) as RecordingPreparationResult.Success).prepared
    }

    private fun point(seconds: Long, metersNorth: Double, flags: Int = RecordingPointFlags.NONE) = RecordingPoint(
        latitude = 47.0 + metersNorth / 111_195.0,
        longitude = 19.0,
        timestampEpochMillis = startMillis + seconds * 1000L,
        horizontalAccuracyMeters = 5.0,
        elevationMeters = 500.0,
        flags = flags
    )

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
    fun aWatchWalkIsAFinishedHikeWithItsPauseBreakAndItsWalk() = runTest {
        val repository = createRepository(UnconfinedTestDispatcher(testScheduler))

        val saved = repository.saveWatchWalk(hikeId, "Watch Hike", startMillis, startMillis + 700_000L, prepared)

        assertThat(saved.getOrThrow()?.id).isEqualTo(hikeId)
        val stored = requireNotNull(portableDb.hikeDao().getHikeById(hikeId.value))
        assertThat(stored.title).isEqualTo("Watch Hike")
        assertThat(stored.isRecording).isFalse()
        assertThat(stored.dateEpochMillis).isEqualTo(startMillis)
        assertThat(stored.distanceMeters).isWithin(1e-6).of(prepared.distanceMeters)
        val route = RouteBlobCodec.decodeChunks(portableDb.hikeDao().getRouteChunks(hikeId.value).map { it.chunkBlob })
        assertThat(route.count { it.boundary == RouteBoundary.PAUSED }).isEqualTo(1)
        assertThat(portableDb.hikeWalkDao().getByHikeId(hikeId.value)).hasSize(1)
        assertThat(localDb.hikeLocalStateDao().getByHikeId(hikeId.value)).isNotNull()
    }

    @Test
    fun aSecondSaveOfTheSameWalkWritesNothing() = runTest {
        val repository = createRepository(UnconfinedTestDispatcher(testScheduler))
        repository.saveWatchWalk(hikeId, "Watch Hike", startMillis, startMillis + 700_000L, prepared)

        val again = repository.saveWatchWalk(hikeId, "Renamed", startMillis, startMillis + 700_000L, prepared)

        assertThat(again.getOrThrow()).isNull()
        assertThat(portableDb.hikeDao().getHikeCount()).isEqualTo(1)
        assertThat(portableDb.hikeDao().getHikeById(hikeId.value)?.title).isEqualTo("Watch Hike")
        assertThat(portableDb.hikeWalkDao().getByHikeId(hikeId.value)).hasSize(1)
    }

    @Test
    fun aDeletedWatchWalkStillHasItsReceiptAndCannotBeInsertedAgain() = runTest {
        val repository = createRepository(UnconfinedTestDispatcher(testScheduler))
        repository.saveWatchWalk(hikeId, "Watch Hike", startMillis, startMillis + 700_000L, prepared).getOrThrow()
        repository.deleteHike(hikeId).getOrThrow()

        val restarted = createRepository(UnconfinedTestDispatcher(testScheduler))
        assertThat(restarted.hasStoredWatchWalk(hikeId)).isTrue()
        val again = restarted.saveWatchWalk(hikeId, "Watch Hike", startMillis, startMillis + 700_000L, prepared)
        assertThat(again.getOrThrow()).isNull()
        assertThat(portableDb.hikeDao().getHikeCount()).isEqualTo(0)
    }

    @Test
    fun aFailedReceiptInsertRollsBackTheHikeAndItsWalkAndAllowsARetry() = runTest {
        val repository = createRepository(UnconfinedTestDispatcher(testScheduler))
        refuseWrites(portableDb, tables = listOf("watch_walk_receipts"))
        val failed = repository.saveWatchWalk(hikeId, "Watch Hike", startMillis, startMillis + 700_000L, prepared)

        assertThat(failed.isFailure).isTrue()
        assertThat(repository.hasStoredWatchWalk(hikeId)).isFalse()
        assertThat(portableDb.hikeDao().getHikeCount()).isEqualTo(0)
        assertThat(portableDb.hikeWalkDao().getByHikeId(hikeId.value)).isEmpty()
        allowWrites(portableDb)
        val retried = repository.saveWatchWalk(hikeId, "Watch Hike", startMillis, startMillis + 700_000L, prepared)
        assertThat(retried.getOrThrow()?.id).isEqualTo(hikeId)
    }

    @Test
    fun savesRacingEachOtherEndAsOneHike() = runTest {
        val repository = createRepository(UnconfinedTestDispatcher(testScheduler))

        val results = (0 until 3).map {
            async { repository.saveWatchWalk(hikeId, "Watch Hike", startMillis, startMillis + 700_000L, prepared) }
        }.awaitAll()

        assertThat(results.count { it.getOrThrow() != null }).isEqualTo(1)
        assertThat(portableDb.hikeDao().getHikeCount()).isEqualTo(1)
        assertThat(portableDb.hikeWalkDao().getByHikeId(hikeId.value)).hasSize(1)
    }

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
            clock = TestClock(),
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher
        )
    }
}
