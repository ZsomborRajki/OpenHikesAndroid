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
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhotoSearchPlan
import app.openhikes.core.model.LibraryPhotoMatch
import app.openhikes.core.model.PhotoLibraryAsset
import app.openhikes.core.model.PhotoMatchEvidence
import app.openhikes.core.model.RouteBoundary
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.model.TrailWalkRecord
import app.openhikes.core.testing.FakeCommonsPhotoSource
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.time.ZoneOffset
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PickedPhotoPlanReuseTest {
    private lateinit var portableDb: OpenHikesDatabase
    private lateinit var localDb: OpenHikesLocalDatabase
    private lateinit var photosDir: File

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
        if (::photosDir.isInitialized) {
            photosDir.deleteRecursively()
        }
    }

    @Test
    fun tenPickedPhotosOnUnchangedHikeBuildOneIndexAndScopeIsNotAPermanentCache() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fileIo = TestPhotoFileIo()
        val builds = AtomicInteger(0)
        val repo = createRepository(dispatcher, photoFileIo = fileIo, planBuildCounter = builds)
        val hikeId = saveRouteHike(repo, timedRoute())
        val uris = (1..10).map { index ->
            val uri = "content://picker/photo-$index"
            fileIo.pickedByUri[uri] = PickedImagePayload(
                bytes = createExifJpeg(seed = index, capturedAtEpochMillis = T0 + index * 10_000L),
                assetLocalIdentifier = "asset-$index"
            )
            uri
        }

        val results = repo.addPickedPhotoUris(hikeId = hikeId, uriStrings = uris)

        assertThat(results).hasSize(10)
        assertThat(results.all { it.isSuccess }).isTrue()
        assertThat(results.map { it.getOrThrow().matchEvidence }).containsExactlyElementsIn(
            List(10) { PhotoMatchEvidence.TIME }
        )
        assertThat(builds.get()).isEqualTo(1)

        // A later selection builds its own plan rather than reading a permanent cache.
        val nextUri = "content://picker/photo-11"
        fileIo.pickedByUri[nextUri] = PickedImagePayload(
            bytes = createExifJpeg(seed = 11, capturedAtEpochMillis = T0 + 110_000L),
            assetLocalIdentifier = "asset-11"
        )
        val secondSelection = repo.addPickedPhotoUris(hikeId = hikeId, uriStrings = listOf(nextUri))

        assertThat(secondSelection.single().isSuccess).isTrue()
        assertThat(builds.get()).isEqualTo(2)
    }

    @Test
    fun placeOnlySelectionBuildsNoIndex() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fileIo = TestPhotoFileIo()
        val builds = AtomicInteger(0)
        val repo = createRepository(dispatcher, photoFileIo = fileIo, planBuildCounter = builds)
        val hikeId = saveRouteHike(repo, timedRoute())
        val placeSpot = GeoCoordinate(47.7010, 12.8010)
        repo.addPlace(
            hikeId,
            TrailPoint(id = "place-1", hikeId = hikeId, coordinate = placeSpot, name = "Hut")
        ).getOrThrow()
        val uris = (1..5).map { index ->
            val uri = "content://picker/place-photo-$index"
            fileIo.pickedByUri[uri] = PickedImagePayload(
                bytes = createExifJpeg(seed = index, capturedAtEpochMillis = T0 + index * 10_000L),
                assetLocalIdentifier = "place-asset-$index"
            )
            uri
        }

        val results = repo.addPickedPhotoUris(
            hikeId = hikeId,
            uriStrings = uris,
            placeId = "place-1",
            fallbackCoordinate = { placeSpot }
        )

        assertThat(results).hasSize(5)
        assertThat(results.all { it.isSuccess }).isTrue()
        assertThat(results.map { it.getOrThrow().placeId }).containsExactlyElementsIn(List(5) { "place-1" })
        assertThat(builds.get()).isEqualTo(0)
    }

    @Test
    fun geometryChangeDuringCopyRebuildsPlanAndPinsNextPhotoOnNewRoute() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fileIo = TestPhotoFileIo()
        val builds = AtomicInteger(0)
        val writes = AtomicInteger(0)
        var hikeId: HikeId? = null
        val shiftedRoute = timedRoute(longitude = 12.9000)
        val repo = createRepository(
            dispatcher = dispatcher,
            photoFileIo = fileIo,
            planBuildCounter = builds,
            onWriteOriginal = {
                if (writes.incrementAndGet() == 2) {
                    replaceRouteChunks(requireNotNull(hikeId), shiftedRoute)
                }
            }
        )
        hikeId = saveRouteHike(repo, timedRoute(longitude = 12.8000))
        val uris = (1..3).map { index ->
            val uri = "content://picker/geom-$index"
            fileIo.pickedByUri[uri] = PickedImagePayload(
                bytes = createExifJpeg(seed = index, capturedAtEpochMillis = T0 + 150_000L),
                assetLocalIdentifier = "geom-asset-$index"
            )
            uri
        }

        val results = repo.addPickedPhotoUris(hikeId = requireNotNull(hikeId), uriStrings = uris)

        val photos = results.map { it.getOrThrow() }
        assertThat(photos[0].coordinate!!.longitude).isWithin(1e-4).of(12.8000)
        assertThat(photos[1].coordinate!!.longitude).isWithin(1e-4).of(12.9000)
        assertThat(photos[2].coordinate!!.longitude).isWithin(1e-4).of(12.9000)
        assertThat(builds.get()).isEqualTo(2)
    }

    @Test
    fun pauseBoundaryChangeDuringCopyRebuildsPlanAndRespectsPauseGap() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fileIo = TestPhotoFileIo()
        val builds = AtomicInteger(0)
        val writes = AtomicInteger(0)
        var hikeId: HikeId? = null
        val unpaused = listOf(
            RouteCoordinate(47.7000, 12.8000, elevationMeters = 500.0, timestampEpochMillis = T0),
            RouteCoordinate(47.7010, 12.8000, elevationMeters = 520.0, timestampEpochMillis = T0 + 60_000L),
            RouteCoordinate(47.7050, 12.8000, elevationMeters = 600.0, timestampEpochMillis = T0 + 180_000L)
        )
        val paused = listOf(
            unpaused[0],
            unpaused[1],
            unpaused[2].copy(boundary = RouteBoundary.PAUSED)
        )
        val repo = createRepository(
            dispatcher = dispatcher,
            photoFileIo = fileIo,
            planBuildCounter = builds,
            onWriteOriginal = {
                if (writes.incrementAndGet() == 2) {
                    replaceRouteChunks(requireNotNull(hikeId), paused)
                }
            }
        )
        hikeId = saveRouteHike(repo, unpaused)
        val uris = (1..2).map { index ->
            val uri = "content://picker/pause-$index"
            fileIo.pickedByUri[uri] = PickedImagePayload(
                bytes = createExifJpeg(seed = index, capturedAtEpochMillis = T0 + 110_000L),
                assetLocalIdentifier = "pause-asset-$index"
            )
            uri
        }

        val results = repo.addPickedPhotoUris(hikeId = requireNotNull(hikeId), uriStrings = uris)

        val photos = results.map { it.getOrThrow() }
        // Without a pause, T0 + 110s interpolates between 47.7010 and 47.7050 (~47.7027).
        assertThat(photos[0].coordinate!!.latitude).isWithin(1e-4).of(47.70267)
        // With PAUSED on the third fix, placement refuses to interpolate across the pause and snaps to 47.7010.
        assertThat(photos[1].coordinate!!.latitude).isWithin(1e-6).of(47.7010)
        assertThat(builds.get()).isEqualTo(2)
    }

    @Test
    fun walkCoverageChangeDuringCopyRebuildsPlanAndPinsNextPhotoViaWalk() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fileIo = TestPhotoFileIo()
        val builds = AtomicInteger(0)
        val writes = AtomicInteger(0)
        var hikeId: HikeId? = null
        val untimedRoute = listOf(
            RouteCoordinate(47.7000, 12.8000),
            RouteCoordinate(47.7050, 12.8000)
        )
        val revision = TrailWalkRecord.routeRevision(untimedRoute)
        val repo = createRepository(
            dispatcher = dispatcher,
            photoFileIo = fileIo,
            planBuildCounter = builds,
            onWriteOriginal = {
                if (writes.incrementAndGet() == 2) {
                    portableDb.hikeWalkDao().insert(
                        HikeWalkEntity(
                            id = "walk-mid-copy",
                            hikeId = requireNotNull(hikeId).value,
                            startedAtEpochMillis = T0,
                            endedAtEpochMillis = T0 + 600_000L,
                            distanceMeters = 556.0,
                            durationSeconds = 600.0,
                            coveredIntervalsJson = "[0.0,556.0]",
                            routeRevision = revision
                        )
                    )
                }
            }
        )
        hikeId = saveRouteHike(repo, untimedRoute)
        val fallback = GeoCoordinate(47.6900, 12.7900)
        val uris = (1..2).map { index ->
            val uri = "content://picker/walk-$index"
            fileIo.pickedByUri[uri] = PickedImagePayload(
                bytes = createExifJpeg(seed = index, capturedAtEpochMillis = T0 + 300_000L),
                assetLocalIdentifier = "walk-asset-$index"
            )
            uri
        }

        val results = repo.addPickedPhotoUris(
            hikeId = requireNotNull(hikeId),
            uriStrings = uris,
            fallbackCoordinate = { fallback }
        )

        val photos = results.map { it.getOrThrow() }
        assertThat(photos[0].matchEvidence).isNull()
        assertThat(photos[0].coordinate).isEqualTo(fallback)
        assertThat(photos[1].matchEvidence).isEqualTo(PhotoMatchEvidence.WALK)
        assertThat(photos[1].coordinate!!.latitude).isWithin(1e-3).of(47.7025)
        assertThat(builds.get()).isEqualTo(2)
    }

    @Test
    fun elevationOnlyChangeDuringCopyDoesNotRebuildPlan() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fileIo = TestPhotoFileIo()
        val builds = AtomicInteger(0)
        val writes = AtomicInteger(0)
        var hikeId: HikeId? = null
        val original = timedRoute(elevationMeters = 500.0)
        val higherElevation = timedRoute(elevationMeters = 900.0)
        val repo = createRepository(
            dispatcher = dispatcher,
            photoFileIo = fileIo,
            planBuildCounter = builds,
            onWriteOriginal = {
                if (writes.incrementAndGet() == 2) {
                    replaceRouteChunks(requireNotNull(hikeId), higherElevation)
                }
            }
        )
        hikeId = saveRouteHike(repo, original)
        val uris = (1..3).map { index ->
            val uri = "content://picker/elev-$index"
            fileIo.pickedByUri[uri] = PickedImagePayload(
                bytes = createExifJpeg(seed = index, capturedAtEpochMillis = T0 + index * 30_000L),
                assetLocalIdentifier = "elev-asset-$index"
            )
            uri
        }

        val results = repo.addPickedPhotoUris(hikeId = requireNotNull(hikeId), uriStrings = uris)

        assertThat(results).hasSize(3)
        assertThat(results.all { it.isSuccess }).isTrue()
        assertThat(builds.get()).isEqualTo(1)
    }

    @Test
    fun selectionPreservesCancellationAndDeduplication() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fileIo = TestPhotoFileIo()
        val builds = AtomicInteger(0)
        val repo = createRepository(dispatcher, photoFileIo = fileIo, planBuildCounter = builds)
        val hikeId = saveRouteHike(repo, timedRoute())
        val specs = listOf(
            "content://picker/c-1" to "dup-asset-1",
            "content://picker/c-2" to "dup-asset-1",
            "content://picker/c-3" to "unique-asset-2",
            "content://picker/c-4" to "cancelled-asset-3",
            "content://picker/c-5" to "cancelled-asset-4"
        )
        specs.forEachIndexed { index, (uri, assetId) ->
            fileIo.pickedByUri[uri] = PickedImagePayload(
                bytes = createExifJpeg(seed = index + 1, capturedAtEpochMillis = T0 + (index + 1) * 10_000L),
                assetLocalIdentifier = assetId
            )
        }
        var seen = 0

        val results = repo.addPickedPhotoUris(
            hikeId = hikeId,
            uriStrings = specs.map { it.first },
            shouldContinue = { seen++ < 3 }
        )

        assertThat(results).hasSize(3)
        assertThat(results[0].getOrThrow().id).isEqualTo(results[1].getOrThrow().id)
        assertThat(repo.observeHike(hikeId).first()!!.photos.map { it.assetLocalIdentifier })
            .containsExactly("dup-asset-1", "unique-asset-2")
        assertThat(builds.get()).isEqualTo(1)
    }

    @Test
    fun discoveryComparesFingerprintWithoutBuildingPlanAndRejectsMidCopyChanges() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val builds = AtomicInteger(0)
        val writes = AtomicInteger(0)
        var hikeId: HikeId? = null
        val initialRoute = timedRoute(longitude = 12.8000, elevationMeters = 500.0)
        val elevationOnly = timedRoute(longitude = 12.8000, elevationMeters = 900.0)
        val shifted = timedRoute(longitude = 12.9000, elevationMeters = 900.0)
        val paused = listOf(shifted[0], shifted[1].copy(boundary = RouteBoundary.PAUSED))
        val repo = createRepository(
            dispatcher = dispatcher,
            planBuildCounter = builds,
            onWriteOriginal = {
                val targetId = requireNotNull(hikeId)
                when (writes.incrementAndGet()) {
                    1 -> replaceRouteChunks(targetId, elevationOnly)
                    2 -> replaceRouteChunks(targetId, shifted)
                    3 -> replaceRouteChunks(targetId, paused)
                    4 -> portableDb.hikeWalkDao().insert(
                        HikeWalkEntity(
                            id = "walk-discovery",
                            hikeId = targetId.value,
                            startedAtEpochMillis = T0,
                            endedAtEpochMillis = T0 + 300_000L,
                            distanceMeters = 556.0,
                            durationSeconds = 300.0,
                            coveredIntervalsJson = "[0.0,556.0]",
                            routeRevision = TrailWalkRecord.routeRevision(paused)
                        )
                    )
                }
            }
        )
        hikeId = saveRouteHike(repo, initialRoute)
        val targetId = requireNotNull(hikeId)
        val jpeg = SeededPhotoGenerator.generateJpeg(1)

        // 1) Elevation-only change during copy keeps the fingerprint valid and never builds a plan.
        val elevAccepted = repo.addDiscoveredPhoto(
            hikeId = targetId,
            bytes = jpeg,
            match = discoveryMatch("disc-1"),
            expectedPlanFingerprint = HikePhotoSearchPlan.fingerprint(initialRoute, emptyList())
        ).getOrThrow()
        assertThat(elevAccepted).isNotNull()

        // 2) Geometry change during copy rejects without leaving an orphan file or building a plan.
        val geomRejected = repo.addDiscoveredPhoto(
            hikeId = targetId,
            bytes = jpeg,
            match = discoveryMatch("disc-2"),
            expectedPlanFingerprint = HikePhotoSearchPlan.fingerprint(elevationOnly, emptyList())
        ).getOrThrow()
        assertThat(geomRejected).isNull()

        // 3) Pause boundary change during copy rejects so discovery asks again.
        val pauseRejected = repo.addDiscoveredPhoto(
            hikeId = targetId,
            bytes = jpeg,
            match = discoveryMatch("disc-3"),
            expectedPlanFingerprint = HikePhotoSearchPlan.fingerprint(shifted, emptyList())
        ).getOrThrow()
        assertThat(pauseRejected).isNull()

        // 4) Walk coverage change during copy rejects so discovery asks again.
        val walkRejected = repo.addDiscoveredPhoto(
            hikeId = targetId,
            bytes = jpeg,
            match = discoveryMatch("disc-4"),
            expectedPlanFingerprint = HikePhotoSearchPlan.fingerprint(paused, emptyList())
        ).getOrThrow()
        assertThat(walkRejected).isNull()

        assertThat(builds.get()).isEqualTo(0)
        assertThat(repo.observeHike(targetId).first()!!.photos.map { it.assetLocalIdentifier })
            .containsExactly("disc-1")
        assertThat(photosDir.listFiles()?.filter { it.isFile }).hasSize(1)
    }

    private fun timedRoute(longitude: Double = 12.8000, elevationMeters: Double = 500.0): List<RouteCoordinate> =
        listOf(
            RouteCoordinate(47.7000, longitude, elevationMeters = elevationMeters, timestampEpochMillis = T0),
            RouteCoordinate(
                47.7050,
                longitude,
                elevationMeters = elevationMeters + 100.0,
                timestampEpochMillis =
                T0 + 300_000L
            )
        )

    private fun discoveryMatch(assetId: String): LibraryPhotoMatch = LibraryPhotoMatch(
        asset = PhotoLibraryAsset(assetId, T0 + 150_000L, GeoCoordinate(47.7025, 12.8000)),
        coordinate = GeoCoordinate(47.7025, 12.8000),
        evidence = PhotoMatchEvidence.TIME_AND_PLACE,
        secondsFromFix = 0.0
    )

    private suspend fun saveRouteHike(repo: OfflineFirstHikeRepository, route: List<RouteCoordinate>): HikeId =
        repo.saveDrawnTrail(
            title = "Index Reuse Hike",
            distanceMeters = 556.0,
            route = route,
            madeOnEpochMillis = T0
        ).getOrThrow().id

    private suspend fun replaceRouteChunks(hikeId: HikeId, route: List<RouteCoordinate>) {
        val blobs = RouteBlobCodec.encodeChunked(route)
        val entities = blobs.mapIndexed { index, blob ->
            HikeRouteChunkEntity(hikeId = hikeId.value, chunkIndex = index, chunkBlob = blob)
        }
        portableDb.hikeDao().deleteRouteChunks(hikeId.value)
        portableDb.hikeDao().insertRouteChunks(entities)
    }

    private fun createExifJpeg(seed: Int, capturedAtEpochMillis: Long): ByteArray {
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

    private fun createRepository(
        dispatcher: CoroutineDispatcher,
        photoFileIo: PhotoFileIo = TestPhotoFileIo(),
        planBuildCounter: AtomicInteger = AtomicInteger(0),
        onWriteOriginal: suspend () -> Unit = {}
    ): OfflineFirstHikeRepository {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val (dir, realStore) = createTestPhotoStore(dispatcher, context)
        if (!::photosDir.isInitialized) photosDir = dir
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
            photoFileIo = photoFileIo,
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
                planBuildCounter.incrementAndGet()
                HikePhotoSearchPlan.build(route = route, walks = walks, profileRoute = true)
            }
        }
    }

    private companion object {
        const val T0 = 1_780_000_000_000L
    }
}
