package app.openhikes.core.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.RouteBlobCodec
import app.openhikes.core.database.entity.HikeEntity
import app.openhikes.core.database.entity.HikeRouteChunkEntity
import app.openhikes.core.database.entity.PendingCommonsPhotoEntity
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeCommonsPhotos
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.testing.CommunityTestFixtures
import app.openhikes.core.testing.FakeCommonsPhotoSource
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.isOwn
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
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
class HikeCommonsPhotoSearchTest {
    private lateinit var database: OpenHikesDatabase
    private lateinit var photosDir: File
    private lateinit var downloadsDir: File
    private lateinit var photoStore: HikePhotoStore
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val hikeId = HikeId("drawn-trail")
    private val line = CommunityTestFixtures.almbachklammTrail().route
    private val source = FakeCommonsPhotoSource()
    private val hikeStagingDirectories: List<File>
        get() = File(context.cacheDir, CommunityStagingManager.STAGING_DIR_NAME)
            .listFiles().orEmpty().filter { it.name.startsWith("hike_") }

    /** The stored switch, as each write asks it; a test can turn it off between asks. */
    private var consentAnswers: suspend () -> Boolean = { true }

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(context, OpenHikesDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        downloadsDir = File(context.cacheDir, "commons_downloads_${UUID.randomUUID()}").apply { mkdirs() }
        val staged = File(downloadsDir, "gorge.jpg").apply { writeBytes(SeededPhotoGenerator.generateJpeg(1)) }
        source.trailPhotos = CommunityTestFixtures.sampleCommonsPhotos(localFilePath = staged.absolutePath)
    }

    @After
    fun tearDown() {
        database.close()
        if (::photosDir.isInitialized) photosDir.deleteRecursively()
        downloadsDir.deleteRecursively()
    }

    @Test
    fun copiesEachPhotoWithItsCreditAsItLandsAndAsksOnlyOnce() = runTest {
        val search = createSearch()
        insertHike(line)
        source.reportsLandings = true

        assertThat(search.search(hikeId, line, keeps = { true })).isTrue()

        val hike = loadHike()
        assertThat(hike.photos.map { it.importedAuthorName }).containsExactly("Clara Berg", "Lukas Weber")
        assertThat(hike.photos.map { it.license?.name }).containsExactly("CC BY-SA 4.0", "CC BY 4.0")
        // Licensed copies are never the hiker's own, so nothing publishes them.
        assertThat(hike.photos.none { it.isOwn }).isTrue()
        assertThat(hike.photos.all { it.importedFromListingId == null }).isTrue()
        assertThat(hike.photos.all { photoStore.hasOriginalFile(it) }).isTrue()
        assertThat(hike.commonsPhotosAsked).isTrue()
        assertThat(HikeCommonsPhotos.isOwed(hike)).isFalse()
        // Each download directory goes with its question.
        assertThat(hikeStagingDirectories).isEmpty()
    }

    @Test
    fun leavingBeforeTheLastDownloadKeepsTheAlreadyCommittedPhoto() = runTest {
        val search = createSearch()
        insertHike(line)
        val firstLanding = CompletableDeferred<Unit>()
        source.reportsLandings = true
        source.afterLanding = {
            firstLanding.complete(Unit)
            awaitCancellation()
        }

        val question = launch { search.search(hikeId, line, keeps = { true }) }
        firstLanding.await()
        assertThat(question.isActive).isTrue()
        assertThat(loadHike().photos.map { it.importedAuthorName }).containsExactly("Clara Berg")
        val staging = hikeStagingDirectories.single()
        File(staging, "unclaimed.jpg").writeBytes(CommunityTestFixtures.TINY_JPEG_BYTES)

        question.cancelAndJoin()

        val hike = loadHike()
        assertThat(hike.photos.map { it.importedAuthorName }).containsExactly("Clara Berg")
        assertThat(photoStore.hasOriginalFile(hike.photos.single())).isTrue()
        assertThat(HikeCommonsPhotos.isOwed(hike)).isFalse()
        assertThat(hikeStagingDirectories).isEmpty()
    }

    @Test
    fun aPhotoFoundHereIsNoLongerOwedByTheCommunitySaveThatMissedIt() = runTest {
        val search = createSearch()
        insertHike(line)
        val photos = source.trailPhotos
        val owedElsewhere = photos.last().copy(id = "commons:7", pageId = 7)
        database.hikePhotoDao().insertPendingCommonsPhotos(
            (photos + owedElsewhere).map { photo ->
                PendingCommonsPhotoEntity(
                    hikeId = hikeId.value,
                    commonsId = photo.id,
                    pageId = photo.pageId,
                    latitude = photo.coordinate.latitude,
                    longitude = photo.coordinate.longitude,
                    capturedAtEpochMillis = photo.capturedAtEpochMillis,
                    thumbnailUrl = photo.thumbnailUrl,
                    creditJson = "{}",
                    distanceAlongRouteMeters = photo.distanceAlongRouteMeters
                )
            }
        )

        assertThat(search.search(hikeId, line, keeps = { true })).isTrue()

        assertThat(loadHike().photos).hasSize(2)
        assertThat(database.hikePhotoDao().getPendingCommonsPhotos(hikeId.value).map { it.commonsId })
            .containsExactly(owedElsewhere.id)
    }

    @Test
    fun cancellationDuringAWriteDiscardsTheUncommittedCopy() = runTest {
        val search = createSearch()
        insertHike(line)
        source.reportsLandings = true
        val checkingCommit = CompletableDeferred<Unit>()
        val finishCheck = CompletableDeferred<Unit>()
        var asks = 0
        consentAnswers = {
            if (++asks == 3) {
                checkingCommit.complete(Unit)
                finishCheck.await()
            }
            true
        }

        val question = launch { search.search(hikeId, line, keeps = { true }) }
        checkingCommit.await()
        question.cancel()
        finishCheck.complete(Unit)
        question.join()

        assertThat(loadHike().photos).isEmpty()
        assertThat(HikeCommonsPhotos.isOwed(loadHike())).isTrue()
        assertThat(photosDir.walkTopDown().filter { it.isFile }.toList()).isEmpty()
        assertThat(hikeStagingDirectories).isEmpty()
    }

    @Test
    fun anOfflineOpenIsNotAnAnswerSoTheNextOpenAsksAgain() = runTest {
        val search = createSearch()
        insertHike(line)
        source.answersRoutes = false

        assertThat(search.search(hikeId, line, keeps = { true })).isFalse()
        assertThat(loadHike().photos).isEmpty()
        assertThat(HikeCommonsPhotos.isOwed(loadHike())).isTrue()

        source.answersRoutes = true
        assertThat(search.search(hikeId, line, keeps = { true })).isTrue()
        assertThat(loadHike().photos).hasSize(2)
        assertThat(HikeCommonsPhotos.isOwed(loadHike())).isFalse()
    }

    @Test
    fun anAnswerOfNoneIsKept() = runTest {
        val search = createSearch()
        insertHike(line)
        source.trailPhotos = emptyList()

        assertThat(search.search(hikeId, line, keeps = { true })).isTrue()

        assertThat(loadHike().photos).isEmpty()
        assertThat(loadHike().commonsPhotosAsked).isTrue()
    }

    @Test
    fun keepsNothingOnceTheSwitchIsOff() = runTest {
        val search = createSearch()
        insertHike(line)
        var isOn = true
        source.reportsLandings = true
        source.afterLanding = { isOn = false }

        search.search(hikeId, line, keeps = { isOn })

        // The first photo landed before the switch went off; nothing after it is kept.
        assertThat(loadHike().photos.map { it.importedAuthorName }).containsExactly("Clara Berg")

        insertHike(line, id = HikeId("second"))
        search.search(HikeId("second"), line, keeps = { false })
        val untouched = loadHike(HikeId("second"))
        assertThat(untouched.photos).isEmpty()
        assertThat(HikeCommonsPhotos.isOwed(untouched)).isTrue()
    }

    @Test
    fun aSwitchTurnedOffAsAPhotoCommitsKeepsNothingAndLeavesTheHikeUnanswered() = runTest {
        val search = createSearch()
        insertHike(line)
        var asks = 0
        // On before the search and as the first photo is staged; off by the time its row would commit.
        consentAnswers = { asks++ < 2 }

        search.search(hikeId, line, keeps = { true })

        val hike = loadHike()
        assertThat(hike.photos).isEmpty()
        assertThat(photosDir.walkTopDown().filter { it.isFile }.toList()).isEmpty()
        assertThat(HikeCommonsPhotos.isOwed(hike)).isTrue()
    }

    @Test
    fun aStoredSwitchThatIsOffAnswersNothingEvenForANoneFound() = runTest {
        val search = createSearch()
        insertHike(line)
        source.trailPhotos = emptyList()
        consentAnswers = { false }

        assertThat(search.search(hikeId, line, keeps = { true })).isFalse()

        assertThat(source.trailRequests).isEmpty()
        assertThat(HikeCommonsPhotos.isOwed(loadHike())).isTrue()
    }

    @Test
    fun aPhotoDeletedWhileTheRestLandStaysDeleted() = runTest {
        val search = createSearch()
        insertHike(line)
        source.reportsLandings = true
        val dao = database.hikePhotoDao()
        source.afterLanding = { landed ->
            if (landed.pageId == source.trailPhotos.first().pageId) {
                dao.getByHikeId(hikeId.value).forEach { dao.deleteById(hikeId.value, it.id) }
            }
        }

        search.search(hikeId, line, keeps = { true })

        // The final answer reports the deleted photo again, and it is not copied back.
        val hike = loadHike()
        assertThat(hike.photos.map { it.importedAuthorName }).containsExactly("Lukas Weber")

        // Deleting the rest leaves a hike with no photos that is not asked again.
        dao.getByHikeId(hikeId.value).forEach { dao.deleteById(hikeId.value, it.id) }
        assertThat(loadHike().photos).isEmpty()
        assertThat(HikeCommonsPhotos.isOwed(loadHike())).isFalse()
    }

    @Test
    fun anAnswerAboutALineTheHikeNoLongerHasIsNotKept() = runTest {
        val search = createSearch()
        insertHike(line)
        val editedAway = line.dropLast(1)

        search.search(hikeId, editedAway, keeps = { true })
        assertThat(loadHike().photos).isEmpty()

        source.trailPhotos = emptyList()
        search.search(hikeId, editedAway, keeps = { true })
        assertThat(HikeCommonsPhotos.isOwed(loadHike())).isTrue()
    }

    @Test
    fun asksWikimediaFromAnAutomatedTestOnlyWhenItOptsIntoSeededPhotos() = runTest {
        fun availability(config: LaunchConfig) = createSearch(config).isAvailable

        assertThat(availability(LaunchConfig.Production)).isTrue()
        assertThat(availability(LaunchConfig(isUiTesting = true))).isFalse()
        assertThat(availability(LaunchConfig(isUiTesting = true, seedsHikeCommonsPhotos = true))).isTrue()
    }

    private fun TestScope.createSearch(config: LaunchConfig = LaunchConfig.Production): HikeCommonsPhotoSearch {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val (dir, store) = createTestPhotoStore(dispatcher, context)
        if (::photosDir.isInitialized) photosDir.deleteRecursively()
        photosDir = dir
        photoStore = store
        val clock = TestClock()
        return DefaultHikeCommonsPhotoSearch(
            source = source,
            store = HikeCommonsPhotoStore(
                database = database,
                hikeDao = database.hikeDao(),
                hikePhotoDao = database.hikePhotoDao(),
                photoStore = store,
                clock = clock,
                ioDispatcher = dispatcher
            ),
            stagingManager = CommunityStagingManager(context, dispatcher),
            launchConfigHolder = LaunchConfigHolder(config),
            consent = { consentAnswers() },
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher
        )
    }

    private suspend fun insertHike(route: List<RouteCoordinate>, id: HikeId = hikeId) {
        val entity = HikeEntity(
            id = id.value,
            title = "Drawn Trail",
            customName = null,
            distanceMeters = 1_800.0,
            durationSeconds = null,
            dateEpochMillis = 0L,
            tintHex = "#2E7D32",
            routeWidthDp = 3.0,
            routeLinePatternId = "solid",
            routeBorderHex = "",
            isRecording = false,
            autoFollowEnabled = true,
            trackDescription = null,
            author = null,
            keywords = null,
            routePointCount = route.size
        )
        val chunks = RouteBlobCodec.encodeChunked(route).mapIndexed { index, blob ->
            HikeRouteChunkEntity(hikeId = id.value, chunkIndex = index, chunkBlob = blob)
        }
        database.hikeDao().insertHikeWithRoute(entity, chunks)
    }

    private suspend fun loadHike(id: HikeId = hikeId): Hike {
        val dao = database.hikeDao()
        val entity = requireNotNull(dao.getHikeById(id.value))
        return entity.toDomain(
            routeChunks = dao.getRouteChunks(id.value),
            trailPoints = emptyList(),
            photos = database.hikePhotoDao().getByHikeId(id.value)
        )
    }
}
