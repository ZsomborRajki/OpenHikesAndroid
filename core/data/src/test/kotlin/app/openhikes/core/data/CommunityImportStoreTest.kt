package app.openhikes.core.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.OpenHikesLocalDatabase
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.testing.CommunityTestFixtures
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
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
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CommunityImportStoreTest {
    private lateinit var portableDb: OpenHikesDatabase
    private lateinit var localDb: OpenHikesLocalDatabase
    private lateinit var photosDir: File
    private lateinit var stagingDir: File

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        portableDb = Room.inMemoryDatabaseBuilder(context, OpenHikesDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        localDb = Room.inMemoryDatabaseBuilder(context, OpenHikesLocalDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        stagingDir = File(context.cacheDir, "community_import_test_${UUID.randomUUID()}").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        portableDb.close()
        localDb.close()
        if (::photosDir.isInitialized) photosDir.deleteRecursively()
        stagingDir.deleteRecursively()
    }

    @Test
    fun importsTrailWithRecomputedDistanceCommonsPhotosZeroMediaStoreMirrorAndExcludesFromTotals() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val mirror = TestPhotoLibraryMirror()
        val repo = createRepository(dispatcher, mirror = mirror)
        val trail = CommunityTestFixtures.almbachklammTrail()
        val listing = trail.toListing().copy(distanceMeters = 99_999.0)
        val stagedFile = File(stagingDir, "gorge.jpg").apply { writeBytes(SeededPhotoGenerator.generateJpeg(1)) }
        val photos = CommunityTestFixtures.sampleCommonsPhotos(localFilePath = stagedFile.absolutePath)

        val outcome = repo.importCommunityTrail(listing = listing, route = trail.route, commonsPhotos = photos)
            .getOrThrow()

        assertThat(outcome.importedPhotoCount).isEqualTo(2)
        assertThat(outcome.failedPhotoIndices).isEmpty()
        assertThat(mirror.savedCalls).isEmpty()

        val saved = repo.observeHike(outcome.hikeId).first()!!
        assertThat(saved.title).isEqualTo(listing.title)
        assertThat(saved.tintHex).isEqualTo(listing.tintHex)
        assertThat(saved.importedFromListingId).isEqualTo(listing.id)
        assertThat(saved.distanceMeters).isWithin(0.1).of(RouteGeometry.routeLengthMeters(trail.route))
        assertThat(saved.photos).hasSize(2)
        assertThat(saved.photos.first().importedAuthorName).isEqualTo("Clara Berg")
        assertThat(saved.photos.first().license?.name).isEqualTo("CC BY-SA 4.0")
        assertThat(repo.hasPhotoFile(saved.photos.first())).isTrue()

        // Atomic duplicate check returns existing hikeId without duplicating rows.
        val duplicate = repo.importCommunityTrail(listing = listing, route = trail.route, commonsPhotos = photos)
            .getOrThrow()
        assertThat(duplicate.hikeId).isEqualTo(outcome.hikeId)
        assertThat(repo.hikes.first()).hasSize(1)

        // Imported community trail is excluded from LibraryTotals until walked.
        val totals = repo.computeLibraryTotals(asOfEpochMillis = 1_780_000_000_000L, zoneId = ZoneOffset.UTC)
            .getOrThrow()
        assertThat(totals.allTime.outings).isEqualTo(0)
        assertThat(totals.allTime.trails).isEqualTo(0)
        assertThat(totals.allTime.distanceMeters).isEqualTo(0.0)
    }

    @Test
    fun reportsPartialPhotoFailureAndRetriesMissingPhotosCleanly() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val repo = createRepository(dispatcher)
        val trail = CommunityTestFixtures.almbachklammTrail()
        val listing = trail.toListing()
        val validFile = File(stagingDir, "ok.jpg").apply { writeBytes(SeededPhotoGenerator.generateJpeg(1)) }
        val missingFile = File(stagingDir, "missing.jpg")
        val rawPhotos = CommunityTestFixtures.sampleCommonsPhotos()
        val mixedPhotos = listOf(
            rawPhotos[0].copy(localFilePath = validFile.absolutePath),
            rawPhotos[1].copy(localFilePath = missingFile.absolutePath)
        )

        val outcome = repo.importCommunityTrail(listing = listing, route = trail.route, commonsPhotos = mixedPhotos)
            .getOrThrow()
        assertThat(outcome.importedPhotoCount).isEqualTo(1)
        assertThat(outcome.failedPhotoIndices).containsExactly(1)

        // Write the missing file and retry only index 1.
        missingFile.writeBytes(SeededPhotoGenerator.generateJpeg(2))
        val retry = repo.retryCommunityPhotoImport(
            hikeId = outcome.hikeId,
            listingId = listing.id,
            commonsPhotos = mixedPhotos,
            failedIndices = outcome.failedPhotoIndices
        ).getOrThrow()
        assertThat(retry.importedCount).isEqualTo(1)
        assertThat(retry.failedIndices).isEmpty()
        assertThat(repo.observeHike(outcome.hikeId).first()!!.photos).hasSize(2)
    }

    private fun createRepository(
        dispatcher: CoroutineDispatcher,
        mirror: TestPhotoLibraryMirror = TestPhotoLibraryMirror()
    ): OfflineFirstHikeRepository {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val (dir, photoStore) = createTestPhotoStore(dispatcher, context)
        photosDir = dir
        return OfflineFirstHikeRepository(
            context = context,
            database = portableDb,
            hikeDao = portableDb.hikeDao(),
            trailPointDao = portableDb.trailPointDao(),
            hikePhotoDao = portableDb.hikePhotoDao(),
            hikeWalkDao = portableDb.hikeWalkDao(),
            hikeLocalStateDao = localDb.hikeLocalStateDao(),
            photoStore = photoStore,
            photoLibraryMirror = mirror,
            photoFileIo = TestPhotoFileIo(),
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
            clock = TestClock(Instant.parse("2026-06-01T12:00:00Z")),
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher
        )
    }
}
