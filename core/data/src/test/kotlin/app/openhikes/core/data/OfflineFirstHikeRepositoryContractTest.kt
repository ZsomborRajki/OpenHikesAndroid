package app.openhikes.core.data

import android.content.Context
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import app.cash.turbine.test
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.OpenHikesLocalDatabase
import app.openhikes.core.testing.FakeCommonsPhotoSource
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** [HikeRepositoryContract] kept by the app's own library, on databases in memory. */
@RunWith(RobolectricTestRunner::class)
class OfflineFirstHikeRepositoryContractTest : HikeRepositoryContract() {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var portableDb: OpenHikesDatabase
    private lateinit var localDb: OpenHikesLocalDatabase
    private var photosDir: File? = null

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
        photosDir?.deleteRecursively()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun replacingAndRestoringTheWalkAndHikePublishesOnlyCommittedPairs() = runTest {
        val library = emptyLibrary(UnconfinedTestDispatcher(testScheduler))
        val id = library.finishRecording().id
        val hikes = portableDb.hikeDao()
        val walks = portableDb.hikeWalkDao()
        val hike = checkNotNull(hikes.getHikeById(id.value))
        val walk = walks.getByHikeId(id.value).single()
        library.observeWalkWithHike(id, walk.id).test {
            val original = checkNotNull(awaitItem())
            portableDb.withTransaction {
                hikes.updateHike(hike.copy(customName = "Upper Ridge"))
                walks.insert(walk.copy(durationSeconds = 600.0))
            }
            val replacement = checkNotNull(awaitItem())
            assertThat(replacement.hike.displayTitle).isEqualTo("Upper Ridge")
            assertThat(replacement.walk.durationSeconds).isEqualTo(600.0)

            portableDb.withTransaction {
                walks.insert(walk)
                hikes.updateHike(hike)
            }
            assertThat(awaitItem()).isEqualTo(original)
            walks.deleteById(walk.id)
            assertThat(awaitItem()).isNull()
        }
    }

    override fun emptyLibrary(dispatcher: CoroutineDispatcher): HikeRepository {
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
