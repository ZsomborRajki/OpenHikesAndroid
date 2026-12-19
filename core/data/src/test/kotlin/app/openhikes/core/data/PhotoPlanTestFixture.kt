package app.openhikes.core.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.OpenHikesLocalDatabase
import app.openhikes.core.database.RouteBlobCodec
import app.openhikes.core.database.entity.HikeRouteChunkEntity
import app.openhikes.core.database.entity.HikeWalkEntity
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhotoSearchPlan
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.testing.FakeCommonsPhotoSource
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.time.ZoneOffset
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineDispatcher

/**
 * In-memory library for the photo placement tests that count route index builds: it counts every
 * [HikePhotoSearchPlan] the repository builds and lets a test edit the hike while an original is
 * copied ([onWriteOriginal]) or after the route was read for a build ([beforePlanBuild]).
 */
internal class PhotoPlanTestFixture {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    val portableDb: OpenHikesDatabase = Room.inMemoryDatabaseBuilder(context, OpenHikesDatabase::class.java)
        .allowMainThreadQueries()
        .build()
    private val localDb = Room.inMemoryDatabaseBuilder(context, OpenHikesLocalDatabase::class.java)
        .allowMainThreadQueries()
        .build()
    private var photosDir: File? = null
    val planBuilds = AtomicInteger(0)
    val fileIo = TestPhotoFileIo()
    var onWriteOriginal: suspend () -> Unit = {}
    var beforePlanBuild: () -> Unit = {}

    fun close() {
        portableDb.close()
        localDb.close()
        photosDir?.deleteRecursively()
    }

    fun storedFileCount(): Int = photosDir?.listFiles()?.count { it.isFile } ?: 0

    fun createRepository(dispatcher: CoroutineDispatcher): OfflineFirstHikeRepository {
        val (dir, realStore) = createTestPhotoStore(dispatcher, context)
        photosDir = dir
        val wrappedStore = object : HikePhotoStore by realStore {
            override suspend fun writeOriginal(photoId: String, bytes: ByteArray, pathExtension: String): Result<File> {
                val result = realStore.writeOriginal(photoId, bytes, pathExtension)
                if (result.isSuccess) onWriteOriginal()
                return result
            }
        }
        return OfflineFirstHikeRepository(
            context = context,
            database = portableDb,
            hikeDao = portableDb.hikeDao(),
            trailPointDao = portableDb.trailPointDao(),
            hikePhotoDao = portableDb.hikePhotoDao(),
            hikeWalkDao = portableDb.hikeWalkDao(),
            hikeLocalStateDao = localDb.hikeLocalStateDao(),
            photoStore = wrappedStore,
            photoLibraryMirror = TestPhotoLibraryMirror(),
            photoFileIo = fileIo,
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
            clock = TestClock(T0 + 1_000_000L),
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher
        ).apply {
            buildPhotoSearchPlan = { route, walks ->
                beforePlanBuild()
                planBuilds.incrementAndGet()
                HikePhotoSearchPlan.build(route = route, walks = walks, profileRoute = true)
            }
        }
    }

    suspend fun saveRouteHike(repo: OfflineFirstHikeRepository, route: List<RouteCoordinate>): HikeId =
        repo.saveDrawnTrail(
            title = "Index Reuse Hike",
            distanceMeters = 556.0,
            route = route,
            madeOnEpochMillis = T0
        ).getOrThrow().id

    suspend fun replaceRouteChunks(hikeId: HikeId, route: List<RouteCoordinate>) {
        val entities = RouteBlobCodec.encodeChunked(route).mapIndexed { index, blob ->
            HikeRouteChunkEntity(hikeId = hikeId.value, chunkIndex = index, chunkBlob = blob)
        }
        portableDb.hikeDao().deleteRouteChunks(hikeId.value)
        portableDb.hikeDao().insertRouteChunks(entities)
    }

    suspend fun insertCoveringWalk(hikeId: HikeId, id: String, routeRevision: String) {
        portableDb.hikeWalkDao().insert(
            HikeWalkEntity(
                id = id,
                hikeId = hikeId.value,
                startedAtEpochMillis = T0,
                endedAtEpochMillis = T0 + 600_000L,
                distanceMeters = 556.0,
                durationSeconds = 600.0,
                coveredIntervalsJson = "[0.0,556.0]",
                routeRevision = routeRevision
            )
        )
    }

    /** Registers [count] picked photos taken at [capturedAt] and returns their URIs. */
    fun pickPhotos(prefix: String, count: Int, capturedAt: (Int) -> Long): List<String> = (1..count).map { index ->
        val uri = "content://picker/$prefix-$index"
        fileIo.pickedByUri[uri] = PickedImagePayload(
            bytes = createExifJpeg(seed = index, capturedAtEpochMillis = capturedAt(index)),
            assetLocalIdentifier = "$prefix-asset-$index"
        )
        uri
    }

    companion object {
        const val T0 = 1_780_000_000_000L

        fun timedRoute(longitude: Double = 12.8000, elevationMeters: Double = 500.0): List<RouteCoordinate> = listOf(
            RouteCoordinate(47.7000, longitude, elevationMeters = elevationMeters, timestampEpochMillis = T0),
            RouteCoordinate(
                47.7050,
                longitude,
                elevationMeters = elevationMeters + 100.0,
                timestampEpochMillis = T0 + 300_000L
            )
        )

        fun createExifJpeg(seed: Int, capturedAtEpochMillis: Long): ByteArray {
            val temp = File.createTempFile("plan-reuse-exif-", ".jpg")
            return try {
                temp.writeBytes(SeededPhotoGenerator.generateJpeg(seed))
                assertThat(
                    PhotoMetadataCodec.stampCaptureMetadata(
                        file = temp,
                        capturedAtEpochMillis = capturedAtEpochMillis,
                        coordinate = null,
                        zone = ZoneOffset.UTC
                    )
                ).isTrue()
                temp.readBytes()
            } finally {
                temp.delete()
            }
        }
    }
}
