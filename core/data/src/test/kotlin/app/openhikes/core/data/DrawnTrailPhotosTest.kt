package app.openhikes.core.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.OpenHikesLocalDatabase
import app.openhikes.core.model.CommonsPhotoCredit
import app.openhikes.core.model.CommonsPhotoLicense
import app.openhikes.core.model.CommonsTrailPhoto
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.testing.CommunityTestFixtures
import app.openhikes.core.testing.FakeCommonsPhotoSource
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.File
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

/**
 * A drawn trail saved with the Commons photos Trail Maker found along its line: each copied onto the
 * hike with its author, license and source, as a hike's first open copies them, so the hike does
 * not ask Commons again; one whose file is gone is left out rather than saved blank.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class DrawnTrailPhotosTest {
    private lateinit var portableDb: OpenHikesDatabase
    private lateinit var localDb: OpenHikesLocalDatabase
    private lateinit var stagingDir: File

    private val route = listOf(
        RouteCoordinate(47.7180, 12.8300),
        RouteCoordinate(47.7220, 12.8300)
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
        stagingDir = File(context.cacheDir, "community_staging/maker-test").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        portableDb.close()
        localDb.close()
        stagingDir.deleteRecursively()
    }

    @Test
    fun photosTheLinePassesAreCopiedOntoTheHikeWithTheirCredit() = runTest {
        val repo = createRepository(UnconfinedTestDispatcher(testScheduler))
        val lakeshore = stagedPhoto(91_001, GeoCoordinate(47.7190, 12.8300), distanceAlong = 110.0)
        val bridge = stagedPhoto(91_002, GeoCoordinate(47.7210, 12.8300), distanceAlong = 330.0)

        val saved = repo.saveDrawnTrail(
            title = "Thumsee",
            distanceMeters = 450.0,
            route = route,
            madeOnEpochMillis = MADE_ON,
            commonsPhotos = listOf(lakeshore, bridge, lakeshore)
        ).getOrThrow()

        val hike = requireNotNull(repo.observeHike(saved.id).first())
        assertThat(hike.photos).hasSize(2)
        assertThat(hike.photos.mapNotNull { it.license?.sourceUrl })
            .containsExactly(lakeshore.credit.license.sourceUrl, bridge.credit.license.sourceUrl)
        assertThat(hike.photos.map { it.importedAuthorName }).containsExactly("Clara Berg", "Clara Berg")
        assertThat(hike.photos.all { it.license?.name == "CC BY-SA 4.0" }).isTrue()
        assertThat(hike.photos.all { it.coordinate != null }).isTrue()
        assertThat(hike.commonsPhotosAsked).isTrue()
    }

    @Test
    fun aPhotoWhoseFileIsGoneIsLeftOutAndTheHikeAsksOnItsFirstOpen() = runTest {
        val repo = createRepository(UnconfinedTestDispatcher(testScheduler))
        val gone = stagedPhoto(91_003, GeoCoordinate(47.7190, 12.8300), distanceAlong = 110.0)
        File(requireNotNull(gone.localFilePath)).delete()

        val saved = repo.saveDrawnTrail("Thumsee", 450.0, route, MADE_ON, commonsPhotos = listOf(gone))
            .getOrThrow()

        val hike = requireNotNull(repo.observeHike(saved.id).first())
        assertThat(hike.photos).isEmpty()
        assertThat(hike.commonsPhotosAsked).isFalse()
    }

    @Test
    fun aTrailSavedWithoutPhotosHasNoneAndAsksOnItsFirstOpen() = runTest {
        val repo = createRepository(UnconfinedTestDispatcher(testScheduler))

        val saved = repo.saveDrawnTrail("Thumsee", 450.0, route, MADE_ON).getOrThrow()

        val hike = requireNotNull(repo.observeHike(saved.id).first())
        assertThat(hike.photos).isEmpty()
        assertThat(hike.commonsPhotosAsked).isFalse()
    }

    private fun stagedPhoto(pageId: Int, at: GeoCoordinate, distanceAlong: Double): CommonsTrailPhoto {
        val file = File(stagingDir, "area-$pageId.jpg").apply { writeBytes(CommunityTestFixtures.TINY_JPEG_BYTES) }
        return CommonsTrailPhoto(
            id = "commons-$pageId",
            pageId = pageId,
            coordinate = at,
            capturedAtEpochMillis = 1_700_000_000_000L,
            thumbnailUrl = "https://upload.wikimedia.org/thumb/$pageId.jpg",
            credit = CommonsPhotoCredit(
                author = "Clara Berg",
                license = CommonsPhotoLicense(
                    name = "CC BY-SA 4.0",
                    url = "https://creativecommons.org/licenses/by-sa/4.0/",
                    sourceUrl = "https://commons.wikimedia.org/wiki/File:IMG_$pageId.jpg"
                )
            ),
            localFilePath = file.absolutePath,
            distanceAlongRouteMeters = distanceAlong
        )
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

    private companion object {
        const val MADE_ON = 1_760_000_000_000L
    }
}
