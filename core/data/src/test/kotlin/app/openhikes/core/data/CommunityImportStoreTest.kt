package app.openhikes.core.data

import android.content.Context
import android.database.SQLException
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.OpenHikesLocalDatabase
import app.openhikes.core.database.dao.HikePhotoDao
import app.openhikes.core.model.CommonsTrailPhoto
import app.openhikes.core.model.HikeCommonsPhotos
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.testing.CommunityTestFixtures
import app.openhikes.core.testing.FakeCommonsPhotoSource
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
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
    private val photoDirs = mutableListOf<File>()
    private val commonsSource = FakeCommonsPhotoSource()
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
        photoDirs.forEach { it.deleteRecursively() }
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
        assertThat(outcome.missingPhotoCount).isEqualTo(0)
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
    fun reportsPartialPhotoFailureAndRetriesMissingPhotosFromTheVisitsStagedCopies() = runTest {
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
        assertThat(outcome.missingPhotoCount).isEqualTo(1)
        assertThat(repo.observeMissingCommunityPhotoCount(outcome.hikeId).first()).isEqualTo(1)

        missingFile.writeBytes(SeededPhotoGenerator.generateJpeg(2))
        val retry = repo.retryCommunityPhotoImport(hikeId = outcome.hikeId, stagedPhotos = mixedPhotos).getOrThrow()

        assertThat(retry.importedCount).isEqualTo(1)
        assertThat(retry.missingCount).isEqualTo(0)
        assertThat(repo.observeHike(outcome.hikeId).first()!!.photos).hasSize(2)
        assertThat(repo.observeMissingCommunityPhotoCount(outcome.hikeId).first()).isEqualTo(0)
        assertThat(commonsSource.downloadRequests).isEmpty()
    }

    @Test
    fun savingAnAlreadySavedTrailAgainFinishesThePhotosAnEarlierSaveMissed() = runTest {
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

        missingFile.writeBytes(SeededPhotoGenerator.generateJpeg(2))
        val again = repo.importCommunityTrail(listing = listing, route = trail.route, commonsPhotos = mixedPhotos)
            .getOrThrow()

        assertThat(again.hikeId).isEqualTo(outcome.hikeId)
        assertThat(again.importedPhotoCount).isEqualTo(1)
        assertThat(again.missingPhotoCount).isEqualTo(0)
        assertThat(repo.observeHike(outcome.hikeId).first()!!.photos).hasSize(2)
        assertThat(commonsSource.downloadRequests).isEmpty()
    }

    /**
     * The hike row and the photos it is owed commit in one transaction, so a process killed
     * between the route import and the photo copy leaves exactly what a save whose downloads
     * all vanished leaves: a saved hike with every photo still owed. A fresh repository, with no
     * preview and no staged files, must finish the copy from the saved hike, and a retry that
     * runs again must not attach anything twice.
     */
    @Test
    fun photosOwedByAnInterruptedSaveAreRecoveredFromTheSavedHikeWithoutDuplicates() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val trail = CommunityTestFixtures.almbachklammTrail()
        val vanishedPhotos = CommunityTestFixtures.sampleCommonsPhotos(
            localFilePath = File(stagingDir, "never-landed.jpg").absolutePath
        )
        val hikeId = createRepository(dispatcher)
            .importCommunityTrail(listing = trail.toListing(), route = trail.route, commonsPhotos = vanishedPhotos)
            .getOrThrow()
            .hikeId

        val relaunched = createRepository(dispatcher)
        assertThat(relaunched.observeHike(hikeId).first()!!.photos).isEmpty()
        assertThat(relaunched.observeMissingCommunityPhotoCount(hikeId).first()).isEqualTo(2)

        val (first, second) = vanishedPhotos.map { it.id }
        commonsSource.downloadableBytesById = mapOf(first to SeededPhotoGenerator.generateJpeg(1))
        val partly = relaunched.retryCommunityPhotoImport(hikeId).getOrThrow()
        assertThat(partly.importedCount).isEqualTo(1)
        assertThat(partly.missingCount).isEqualTo(1)

        commonsSource.downloadableBytesById = mapOf(
            first to SeededPhotoGenerator.generateJpeg(1),
            second to SeededPhotoGenerator.generateJpeg(2)
        )
        val finished = relaunched.retryCommunityPhotoImport(hikeId).getOrThrow()
        assertThat(finished.importedCount).isEqualTo(1)
        assertThat(finished.missingCount).isEqualTo(0)

        val again = relaunched.retryCommunityPhotoImport(hikeId).getOrThrow()
        assertThat(again.importedCount).isEqualTo(0)
        assertThat(commonsSource.downloadRequests).containsExactly(first, second, second).inOrder()

        val photos = relaunched.observeHike(hikeId).first()!!.photos
        assertThat(photos).hasSize(2)
        assertThat(photos.map { it.importedAuthorName }).containsExactly("Clara Berg", "Lukas Weber")
        assertThat(photos.all { it.importedFromListingId == trail.listingId }).isTrue()
        assertThat(photos.all { relaunched.hasPhotoFile(it) }).isTrue()
        assertThat(relaunched.observeMissingCommunityPhotoCount(hikeId).first()).isEqualTo(0)
        assertThat(repairStagingDirectories()).isEmpty()
    }

    @Test
    fun overlappingRetriesAttachAnOwedPhotoOnceAndNeverBringBackOneTheHikerRemoved() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val trail = CommunityTestFixtures.almbachklammTrail()
        val vanishedPhotos = CommunityTestFixtures.sampleCommonsPhotos(
            localFilePath = File(stagingDir, "never-landed.jpg").absolutePath
        )
        val repo = createRepository(dispatcher)
        val hikeId = repo.importCommunityTrail(
            listing = trail.toListing(),
            route = trail.route,
            commonsPhotos = vanishedPhotos
        ).getOrThrow().hikeId
        val first = vanishedPhotos.first().id
        commonsSource.downloadableBytesById = mapOf(first to SeededPhotoGenerator.generateJpeg(1))
        val held = CompletableDeferred<Unit>()
        var heldOnce = false
        commonsSource.onDownloadStarted = { id ->
            if (id == first && !heldOnce) {
                heldOnce = true
                held.await()
            }
        }

        // The first retry stalls mid-download while a second retry for the same hike starts.
        val firstRetry = async(dispatcher) { repo.retryCommunityPhotoImport(hikeId).getOrThrow() }
        val secondRetry = async(dispatcher) { repo.retryCommunityPhotoImport(hikeId).getOrThrow() }
        held.complete(Unit)
        val imported = firstRetry.await().importedCount + secondRetry.await().importedCount

        assertThat(imported).isEqualTo(1)
        val attached = repo.observeHike(hikeId).first()!!.photos.single()
        assertThat(repo.hasPhotoFile(attached)).isTrue()

        repo.removePhoto(hikeId, attached.id).getOrThrow()
        assertThat(repo.retryCommunityPhotoImport(hikeId).getOrThrow().importedCount).isEqualTo(0)
        assertThat(repo.observeHike(hikeId).first()!!.photos).isEmpty()
    }

    /**
     * The hike's page asks Commons itself about a hike with no photos. Beside a retry, its answer
     * would bring back a photo the retry landed and the hiker deleted.
     */
    @Test
    fun theHikesOwnPhotoQuestionDoesNotBringBackAnOwedPhotoTheHikerDeleted() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val trail = CommunityTestFixtures.almbachklammTrail()
        val owed = CommunityTestFixtures.sampleCommonsPhotos(
            localFilePath = File(stagingDir, "never-landed.jpg").absolutePath
        )
        val repo = createRepository(dispatcher)
        val hikeId = repo.importCommunityTrail(trail.toListing(), trail.route, owed).getOrThrow().hikeId
        val photoBytes = owed.associate { it.id to SeededPhotoGenerator.generateJpeg(seed = it.pageId) }
        commonsSource.downloadableBytesById = photoBytes
        commonsSource.trailPhotos = owed
        commonsSource.stagedTrailPhotoBytes = photoBytes.values.first()
        val answer = CompletableDeferred<Unit>()
        commonsSource.beforeTrailPick = { answer.await() }

        val question = launch(dispatcher) { openHikePage(repo, hikeId, dispatcher) }
        repo.retryCommunityPhotoImport(hikeId).getOrThrow()
        for (photo in repo.observeHike(hikeId).first()!!.photos) repo.removePhoto(hikeId, photo.id).getOrThrow()
        answer.complete(Unit)
        question.join()
        assertThat(repo.observeHike(hikeId).first()!!.photos).isEmpty()

        openHikePage(repo, hikeId, dispatcher)
        assertThat(repo.observeHike(hikeId).first()!!.photos).isEmpty()
    }

    /** A trail Commons had named no photos for yet is still owed the question its page asks. */
    @Test
    fun aTrailSavedWithoutPhotosStillGetsItsPagesOwnPhotoQuestion() = runTest {
        val repo = createRepository(UnconfinedTestDispatcher(testScheduler))
        val trail = CommunityTestFixtures.almbachklammTrail()

        val hikeId = repo.importCommunityTrail(trail.toListing(), trail.route, emptyList()).getOrThrow().hikeId

        assertThat(HikeCommonsPhotos.isOwed(repo.observeHike(hikeId).first()!!)).isTrue()
    }

    /** Asks Commons about the hike as its page does: only while the hike is owed the question. */
    private suspend fun openHikePage(repo: HikeRepository, hikeId: HikeId, dispatcher: CoroutineDispatcher) {
        val hike = repo.observeHike(hikeId).first()!!
        if (!HikeCommonsPhotos.isOwed(hike)) return
        val context = ApplicationProvider.getApplicationContext<Context>()
        val (dir, photoStore) = createTestPhotoStore(dispatcher, context)
        photoDirs += dir
        DefaultHikeCommonsPhotoSearch(
            source = commonsSource,
            store = HikeCommonsPhotoStore(
                database = portableDb,
                hikeDao = portableDb.hikeDao(),
                hikePhotoDao = portableDb.hikePhotoDao(),
                photoStore = photoStore,
                clock = TestClock(),
                ioDispatcher = dispatcher
            ),
            stagingManager = createTestStagingManager(dispatcher, context),
            launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
            consent = { true },
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher
        ).search(hikeId, hike.route, keeps = { true })
    }

    @Test
    fun deletingTheSavedHikeForgetsThePhotosItWasOwed() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val repo = createRepository(dispatcher)
        val trail = CommunityTestFixtures.almbachklammTrail()
        val hikeId = repo.importCommunityTrail(
            listing = trail.toListing(),
            route = trail.route,
            commonsPhotos = CommunityTestFixtures.sampleCommonsPhotos()
        ).getOrThrow().hikeId
        assertThat(repo.observeMissingCommunityPhotoCount(hikeId).first()).isEqualTo(2)

        repo.deleteHike(hikeId).getOrThrow()

        assertThat(repo.observeMissingCommunityPhotoCount(hikeId).first()).isEqualTo(0)
    }

    /**
     * A photo that is on the hike and still owed (its row landed by other means) only needs its debt
     * cleared, a write of its own that a full disk can refuse.
     */
    @Test
    fun aRefusedWriteWhileCopyingPhotosIsAnsweredAndThePhotosStayOwed() = runTest {
        val repo = createRepository(UnconfinedTestDispatcher(testScheduler))
        val trail = CommunityTestFixtures.almbachklammTrail()
        val photos = CommunityTestFixtures.sampleCommonsPhotos(
            localFilePath = File(stagingDir, "never-landed.jpg").absolutePath
        )
        val hikeId = repo.importCommunityTrail(trail.toListing(), trail.route, photos).getOrThrow().hikeId
        for (photo in photos) {
            portableDb.hikePhotoDao().insert(
                CommonsPhotoCopy.entity(
                    photo = photo,
                    photoId = CommonsPhotoCopy.stablePhotoId(hikeId, photo.id),
                    hikeId = hikeId,
                    extension = "jpg",
                    listingId = trail.listingId,
                    nowEpochMillis = 0L
                )
            )
        }
        refuseWrites(portableDb)

        assertThat(repo.retryCommunityPhotoImport(hikeId).exceptionOrNull()).isInstanceOf(SQLException::class.java)
        // The hike itself is in the library, so saving it again is no failure: its photos are owed.
        val savedAgain = repo.importCommunityTrail(trail.toListing(), trail.route, photos).getOrThrow()

        assertThat(savedAgain.hikeId).isEqualTo(hikeId)
        assertThat(savedAgain.missingPhotoCount).isEqualTo(2)
        assertThat(repo.observeMissingCommunityPhotoCount(hikeId).first()).isEqualTo(2)

        allowWrites(portableDb)
        assertThat(repo.retryCommunityPhotoImport(hikeId).getOrThrow().missingCount).isEqualTo(0)
        assertThat(repo.observeHike(hikeId).first()!!.photos).hasSize(2)
    }

    @Test
    fun aRefusedPhotoFailsTheRetryAndStaysOwedWithNoFileLeftBehind() = runTest {
        val repo = createRepository(UnconfinedTestDispatcher(testScheduler))
        val trail = CommunityTestFixtures.almbachklammTrail()
        val staged = File(stagingDir, "gorge.jpg")
        val photos = CommunityTestFixtures.sampleCommonsPhotos(localFilePath = staged.absolutePath)
        val hikeId = repo.importCommunityTrail(trail.toListing(), trail.route, photos).getOrThrow().hikeId
        staged.writeBytes(SeededPhotoGenerator.generateJpeg(1))
        refuseWrites(portableDb, tables = listOf("hike_photos"))

        val refused = repo.retryCommunityPhotoImport(hikeId, photos)

        assertThat(refused.exceptionOrNull()).isInstanceOf(SQLException::class.java)
        assertThat(repo.observeMissingCommunityPhotoCount(hikeId).first()).isEqualTo(2)
        assertThat(photoFiles()).isEmpty()

        allowWrites(portableDb)
        assertThat(repo.retryCommunityPhotoImport(hikeId, photos).getOrThrow().importedCount).isEqualTo(2)
        assertThat(repo.observeMissingCommunityPhotoCount(hikeId).first()).isEqualTo(0)
    }

    @Test
    fun aSaveRefusedAfterItsFirstPhotoSaysWhatItKeptAndWhatItIsOwed() = runTest {
        val repo = createRepository(UnconfinedTestDispatcher(testScheduler))
        val trail = CommunityTestFixtures.almbachklammTrail()
        portableDb.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER refuse_the_second BEFORE INSERT ON hike_photos " +
                "WHEN (SELECT COUNT(*) FROM hike_photos) > 0 BEGIN SELECT RAISE(ABORT, 'database or disk is full'); END"
        )

        val saved = repo.importCommunityTrail(trail.toListing(), trail.route, stagedPhotos()).getOrThrow()

        assertThat(saved.importedPhotoCount).isEqualTo(1)
        assertThat(saved.missingPhotoCount).isEqualTo(1)
        assertThat(repo.observeMissingCommunityPhotoCount(saved.hikeId).first()).isEqualTo(1)
        assertThat(photoFiles()).hasSize(1)
    }

    /** Else the preview would keep a hike with every photo from opening, as one still owed some. */
    @Test
    fun aSaveWhosePhotosAllLandedIsWholeThoughWhatIsOwedCannotBeCounted() = runTest {
        val dao = portableDb.hikePhotoDao()
        val repo = createRepository(
            UnconfinedTestDispatcher(testScheduler),
            hikePhotoDao = object : HikePhotoDao by dao {
                override suspend fun countPendingCommonsPhotos(hikeId: String): Int =
                    throw SQLException("disk I/O error")
            }
        )
        val trail = CommunityTestFixtures.almbachklammTrail()

        val saved = repo.importCommunityTrail(trail.toListing(), trail.route, stagedPhotos()).getOrThrow()

        assertThat(saved.importedPhotoCount).isEqualTo(2)
        assertThat(saved.hasPartialPhotoFailures).isFalse()
    }

    private fun stagedPhotos(): List<CommonsTrailPhoto> {
        val staged = File(stagingDir, "gorge.jpg").apply { writeBytes(SeededPhotoGenerator.generateJpeg(1)) }
        return CommunityTestFixtures.sampleCommonsPhotos(localFilePath = staged.absolutePath)
    }

    private fun photoFiles(): List<File> = photoDirs.flatMap { it.walkTopDown().filter(File::isFile) }

    private fun repairStagingDirectories(): List<File> {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val root = File(context.cacheDir, CommunityStagingManager.STAGING_DIR_NAME)
        return root.listFiles().orEmpty().filter { it.name.startsWith("repair") }
    }

    private fun createRepository(
        dispatcher: CoroutineDispatcher,
        mirror: TestPhotoLibraryMirror = TestPhotoLibraryMirror(),
        hikePhotoDao: HikePhotoDao = portableDb.hikePhotoDao()
    ): OfflineFirstHikeRepository {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val (dir, photoStore) = createTestPhotoStore(dispatcher, context)
        photoDirs += dir
        return OfflineFirstHikeRepository(
            context = context,
            database = portableDb,
            hikeDao = portableDb.hikeDao(),
            trailPointDao = portableDb.trailPointDao(),
            hikePhotoDao = hikePhotoDao,
            hikeWalkDao = portableDb.hikeWalkDao(),
            hikeLocalStateDao = localDb.hikeLocalStateDao(),
            photoStore = photoStore,
            photoLibraryMirror = mirror,
            photoFileIo = TestPhotoFileIo(),
            commonsPhotoSource = commonsSource,
            communityStagingManager = createTestStagingManager(dispatcher, context),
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
