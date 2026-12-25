package app.openhikes.core.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.photos.HikeArchivePhotosUnavailableException
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.OpenHikesLocalDatabase
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.GpxImportResult
import app.openhikes.core.model.HikeExportFormat
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.testing.FakeCommonsPhotoSource
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.TestFixtures
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayInputStream
import java.io.File
import java.io.OutputStream
import java.util.zip.ZipInputStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * *Save Hike with Photos to Files* and *Share Hike with Photos* tell an original that is gone from
 * an intended place-only marker, refuse a partial ZIP until the hiker keeps what is there, and never
 * hand off a ZIP with no photo at all. Save writes the whole ZIP to a staging file before it opens
 * the destination, so a photo that goes while the archive is written, or while Files is open, never
 * costs the hiker a complete copy saved there earlier.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HikeArchiveSaveStagingTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private lateinit var portableDb: OpenHikesDatabase
    private lateinit var localDb: OpenHikesLocalDatabase
    private lateinit var photosDir: File
    private val fileIo = TestPhotoFileIo()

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
        if (::photosDir.isInitialized) photosDir.deleteRecursively()
    }

    @Test
    fun partialMissingOriginalsRefuseUntilApprovedAndWriteExactPartialZipWhenApproved() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val repo = createRepository(dispatcher, diskStore(dispatcher))
        val hikeId = importFixtureHike(repo)
        val (p1, p2) = addTwoPhotos(repo, hikeId)
        File(photosDir, p2.fileName).delete()

        val preflightError = repo.prepareHikeArchiveFileName(hikeId).exceptionOrNull()
            as HikeArchivePhotosUnavailableException
        assertThat(preflightError.availability.includedPhotoIds).containsExactly(p1.id)
        assertThat(preflightError.availability.missingPhotoIds).containsExactly(p2.id)

        val saveUri = "content://exports/partial.zip"
        assertThat(repo.exportHikeArchiveToUri(hikeId, saveUri).exceptionOrNull())
            .isInstanceOf(HikeArchivePhotosUnavailableException::class.java)
        assertThat(fileIo.writtenArchiveByUri).doesNotContainKey(saveUri)
        assertThat(fileIo.deletedUris).contains(saveUri)

        assertThat(repo.prepareShareFile(hikeId, HikeExportFormat.PHOTO_ARCHIVE).exceptionOrNull())
            .isInstanceOf(HikeArchivePhotosUnavailableException::class.java)

        val allowed = setOf(p2.id)
        assertThat(repo.prepareHikeArchiveFileName(hikeId, allowedMissingPhotoIds = allowed).isSuccess).isTrue()
        repo.exportHikeArchiveToUri(hikeId, saveUri, allowedMissingPhotoIds = allowed).getOrThrow()
        val savedEntries = zipEntryNames(fileIo.writtenArchiveByUri.getValue(saveUri))
        assertThat(savedEntries.count { it.contains("/Photos/") }).isEqualTo(1)
        assertThat(savedEntries.any { it.endsWith("/Photos/photo-1.jpeg") }).isTrue()

        val shared = repo.prepareShareFile(hikeId, HikeExportFormat.PHOTO_ARCHIVE, allowedMissingPhotoIds = allowed)
            .getOrThrow()
        val sharedEntries = zipEntryNames(shared.file.readBytes())
        assertThat(sharedEntries.count { it.contains("/Photos/") }).isEqualTo(1)
    }

    @Test
    fun allOriginalsMissingRefusesSaveAndShareEvenWhenAllowedWhileKeepingGpxAvailable() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val repo = createRepository(dispatcher, diskStore(dispatcher))
        val hikeId = importFixtureHike(repo)
        val p1 = repo.addCameraPhoto(
            hikeId = hikeId,
            rawBytes = SeededPhotoGenerator.generateJpeg(3),
            capturedAtEpochMillis = 1_780_000_100_000L,
            coordinate = null
        ).getOrThrow()
        File(photosDir, p1.fileName).delete()

        val allowed = setOf(p1.id)
        assertThat(repo.prepareHikeArchiveFileName(hikeId, allowedMissingPhotoIds = allowed).exceptionOrNull())
            .isInstanceOf(HikeArchivePhotosUnavailableException::class.java)
        assertThat(
            repo.exportHikeArchiveToUri(hikeId, "content://exports/empty.zip", allowedMissingPhotoIds = allowed)
                .exceptionOrNull()
        ).isInstanceOf(HikeArchivePhotosUnavailableException::class.java)
        assertThat(
            repo.prepareShareFile(hikeId, HikeExportFormat.PHOTO_ARCHIVE, allowedMissingPhotoIds = allowed)
                .exceptionOrNull()
        ).isInstanceOf(HikeArchivePhotosUnavailableException::class.java)

        // Standalone GPX remains available.
        assertThat(repo.prepareShareFile(hikeId, HikeExportFormat.GPX).isSuccess).isTrue()
    }

    @Test
    fun photoRemovedWhileFilesIsOpenRefusesWriteAndPreservesExistingCompleteCopy() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val repo = createRepository(dispatcher, diskStore(dispatcher))
        val hikeId = importFixtureHike(repo)
        val (p1, p2) = addTwoPhotos(repo, hikeId, coordinate = GeoCoordinate(47.7185, 12.8318))
        val originalCompleteZip = saveCompleteCopy(repo, hikeId)

        // Preflight sees both photos; then p2 vanishes while the file picker is open.
        assertThat(repo.prepareHikeArchiveFileName(hikeId).isSuccess).isTrue()
        val p2Bytes = File(photosDir, p2.fileName).readBytes()
        File(photosDir, p2.fileName).delete()

        val writeError = repo.exportHikeArchiveToUri(hikeId, EXISTING_URI).exceptionOrNull()
            as HikeArchivePhotosUnavailableException
        assertThat(writeError.availability.includedPhotoIds).containsExactly(p1.id)
        assertThat(writeError.availability.missingPhotoIds).containsExactly(p2.id)
        assertThat(fileIo.writtenArchiveByUri[EXISTING_URI]).isEqualTo(originalCompleteZip)
        assertThat(fileIo.deletedUris).doesNotContain(EXISTING_URI)

        // Once p2 is restored, retrying writes the complete two-photo archive.
        File(photosDir, p2.fileName).writeBytes(p2Bytes)
        repo.exportHikeArchiveToUri(hikeId, EXISTING_URI).getOrThrow()
        val retryEntries = zipEntryNames(fileIo.writtenArchiveByUri.getValue(EXISTING_URI))
        assertThat(retryEntries.count { it.contains("/Photos/") }).isEqualTo(2)
    }

    @Test
    fun placeOnlyMarkersDoNotCountAsMissingOriginals() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val repo = createRepository(dispatcher, diskStore(dispatcher))
        val hikeId = importFixtureHike(repo)
        portableDb.hikePhotoDao().insert(
            HikePhoto(
                id = "marker-only",
                hikeId = hikeId,
                capturedAtEpochMillis = 1_780_000_050_000L,
                coordinate = GeoCoordinate(47.7182, 12.8312),
                isPlaceOnly = true
            ).toEntity()
        )

        // Only a place-only marker -> no photo originals to export.
        val markersOnlyError = repo.prepareHikeArchiveFileName(hikeId).exceptionOrNull()
            as HikeArchivePhotosUnavailableException
        assertThat(markersOnlyError.availability.includedPhotoIds).isEmpty()
        assertThat(markersOnlyError.availability.missingPhotoIds).isEmpty()

        // Adding one real photo makes the archive complete without any partial warning.
        repo.addCameraPhoto(
            hikeId = hikeId,
            rawBytes = SeededPhotoGenerator.generateJpeg(6),
            capturedAtEpochMillis = 1_780_000_120_000L,
            coordinate = GeoCoordinate(47.7185, 12.8318)
        ).getOrThrow()
        assertThat(repo.prepareHikeArchiveFileName(hikeId).isSuccess).isTrue()
        val uri = "content://exports/mixed.zip"
        repo.exportHikeArchiveToUri(hikeId, uri).getOrThrow()
        val entries = zipEntryNames(fileIo.writtenArchiveByUri.getValue(uri))
        assertThat(entries.count { it.contains("/Photos/") }).isEqualTo(1)
    }

    @Test
    fun originalVanishingAfterItWasFoundLeavesTheExistingZipByteForByteAndStagesNothing() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val vanishingStore = VanishingOriginalPhotoStore(diskStore(dispatcher))
        val repo = createRepository(dispatcher, vanishingStore)
        val hikeId = importFixtureHike(repo)
        val (p1, p2) = addTwoPhotos(repo, hikeId)
        val completeZip = saveCompleteCopy(repo, hikeId)
        val plan = repo.prepareHikeArchiveFileName(hikeId).getOrThrow()
        assertThat(plan.photoIds).containsExactly(p1.id, p2.id)

        // p-2 is found on disk, then deleted before its stream is opened for the ZIP.
        vanishingStore.vanishAfterLookup = p2.id
        val error = repo.exportHikeArchiveToUri(hikeId, EXISTING_URI, requiredPhotoIds = plan.photoIds)
            .exceptionOrNull() as HikeArchivePhotosUnavailableException

        assertThat(error.availability.includedPhotoIds).containsExactly(p1.id)
        assertThat(error.availability.missingPhotoIds).containsExactly(p2.id)
        assertThat(fileIo.writtenArchiveByUri.getValue(EXISTING_URI)).isEqualTo(completeZip)
        assertThat(fileIo.deletedUris).doesNotContain(EXISTING_URI)
        assertThat(archiveStagingFiles()).isEmpty()

        // Share stages in its own folder and leaves nothing behind either.
        vanishingStore.vanishAfterLookup = p1.id
        assertThat(repo.prepareShareFile(hikeId, HikeExportFormat.PHOTO_ARCHIVE).exceptionOrNull())
            .isInstanceOf(HikeArchivePhotosUnavailableException::class.java)
        assertThat(File(context.cacheDir, ShareFileStore.HIKES_DIR).walk().filter { it.isFile }.toList()).isEmpty()
    }

    @Test
    fun photoRowRemovedWhileFilesIsOpenRefusesUntilApprovedAndKeepsTheExistingZip() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val repo = createRepository(dispatcher, diskStore(dispatcher))
        val hikeId = importFixtureHike(repo)
        val (p1, p2) = addTwoPhotos(repo, hikeId)
        val completeZip = saveCompleteCopy(repo, hikeId)
        val plan = repo.prepareHikeArchiveFileName(hikeId).getOrThrow()

        repo.removePhoto(hikeId, p2.id).getOrThrow()
        val error = repo.exportHikeArchiveToUri(hikeId, EXISTING_URI, requiredPhotoIds = plan.photoIds)
            .exceptionOrNull() as HikeArchivePhotosUnavailableException

        assertThat(error.availability.includedPhotoIds).containsExactly(p1.id)
        assertThat(error.availability.missingPhotoIds).containsExactly(p2.id)
        assertThat(fileIo.writtenArchiveByUri.getValue(EXISTING_URI)).isEqualTo(completeZip)

        repo.exportHikeArchiveToUri(
            hikeId,
            EXISTING_URI,
            allowedMissingPhotoIds = error.availability.missingPhotoIds,
            requiredPhotoIds = plan.photoIds
        ).getOrThrow()
        val entries = zipEntryNames(fileIo.writtenArchiveByUri.getValue(EXISTING_URI))
        assertThat(entries.filter { it.contains("/Photos/") }).hasSize(1)
        assertThat(archiveStagingFiles()).isEmpty()
    }

    /** Android ends the app without a word, so the save never came to delete its copy of the photos. */
    @Test
    fun whatAnEndedSaveStagedGoesAtTheNextLaunch() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val destination = HeldDestination(fileIo)
        val repo = createRepository(dispatcher, diskStore(dispatcher), destination)
        val hikeId = importFixtureHike(repo)
        addTwoPhotos(repo, hikeId)
        backgroundScope.launch { repo.exportHikeArchiveToUri(hikeId, EXISTING_URI) }
        destination.reached.await()
        assertThat(archiveStagingFiles()).hasSize(1)

        PhotoStagingManager(context, dispatcher).sweepAbandoned()

        assertThat(archiveStagingFiles()).isEmpty()
    }

    /** The launch, or a second window, can ask for its sweep while a save is copying its ZIP out. */
    @Test
    fun aSaveUnderWayClearsAnEndedOnesZipAndKeepsItsOwnThroughTheLaunchsSweep() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val destination = HeldDestination(fileIo)
        val stagingManager = PhotoStagingManager(context, dispatcher)
        val repo = createRepository(dispatcher, diskStore(dispatcher), destination, stagingManager)
        val hikeId = importFixtureHike(repo)
        addTwoPhotos(repo, hikeId)
        val leftBehind = File(archiveStagingDir, "ended.zip").apply {
            archiveStagingDir.mkdirs()
            writeText("x")
        }

        val save = async { repo.exportHikeArchiveToUri(hikeId, EXISTING_URI) }
        destination.reached.await()
        val underWay = archiveStagingFiles()
        assertThat(underWay).hasSize(1)
        assertThat(underWay).doesNotContain(leftBehind)
        stagingManager.sweepAbandoned()
        assertThat(archiveStagingFiles()).isEqualTo(underWay)
        destination.release.complete(Unit)

        save.await().getOrThrow()
        val entries = zipEntryNames(fileIo.writtenArchiveByUri.getValue(EXISTING_URI))
        assertThat(entries.filter { it.contains("/Photos/") }).hasSize(2)
        assertThat(archiveStagingFiles()).isEmpty()
    }

    private suspend fun addTwoPhotos(
        repo: OfflineFirstHikeRepository,
        hikeId: HikeId,
        coordinate: GeoCoordinate? = null
    ): Pair<HikePhoto, HikePhoto> {
        val photos = listOf(7, 8).mapIndexed { index, seed ->
            repo.addCameraPhoto(
                hikeId = hikeId,
                rawBytes = SeededPhotoGenerator.generateJpeg(seed),
                capturedAtEpochMillis = 1_780_000_100_000L + index * 100_000L,
                coordinate = coordinate
            ).getOrThrow()
        }
        return photos[0] to photos[1]
    }

    private suspend fun saveCompleteCopy(repo: OfflineFirstHikeRepository, hikeId: HikeId): ByteArray {
        repo.exportHikeArchiveToUri(hikeId, EXISTING_URI).getOrThrow()
        val zip = fileIo.writtenArchiveByUri.getValue(EXISTING_URI).copyOf()
        assertThat(zipEntryNames(zip).filter { it.contains("/Photos/") }).hasSize(2)
        return zip
    }

    private val archiveStagingDir: File
        get() = File(context.cacheDir, PhotoStagingManager.ARCHIVE_SAVES_DIR_NAME)

    private fun archiveStagingFiles(): List<File> = archiveStagingDir.listFiles()?.toList().orEmpty()

    private fun zipEntryNames(zipBytes: ByteArray): List<String> {
        val names = mutableListOf<String>()
        ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                names.add(entry.name)
                entry = zis.nextEntry
            }
        }
        return names
    }

    private suspend fun importFixtureHike(repo: OfflineFirstHikeRepository): HikeId {
        val result = repo.importGpxBytes(
            bytes = TestFixtures.thumseeLoopFastGpxBytes(),
            fileName = "${TestFixtures.THUMSEE_LOOP_FAST_NAME}.gpx"
        ) as GpxImportResult.Success
        return result.importedHikes.first().id
    }

    private fun diskStore(dispatcher: CoroutineDispatcher): HikePhotoStore {
        val (dir, store) = createTestPhotoStore(dispatcher, context)
        photosDir = dir
        return store
    }

    private fun createRepository(
        dispatcher: CoroutineDispatcher,
        photoStore: HikePhotoStore,
        photoFileIo: PhotoFileIo = fileIo,
        photoStagingManager: PhotoStagingManager = PhotoStagingManager(context, dispatcher)
    ): OfflineFirstHikeRepository {
        val clock = TestClock(1_780_000_000_000L)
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
            photoFileIo = photoFileIo,
            commonsPhotoSource = FakeCommonsPhotoSource(),
            communityStagingManager = createTestStagingManager(dispatcher),
            gpxFileSource = object : GpxFileSource {
                override suspend fun read(uriString: String): GpxFilePayload? = null
            },
            bundledGpxFixtureSource = object : BundledGpxFixtureSource {
                override suspend fun loadFixture(fixtureName: String): Pair<String, ByteArray>? = null
            },
            launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
            clock = clock,
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher,
            cameraCaptureTempStore = CameraCaptureTempStore(
                rootDir = File(context.cacheDir, CameraCaptureTempStore.DIRECTORY_NAME),
                clock = clock,
                ioDispatcher = dispatcher
            ),
            photoStagingManager = photoStagingManager
        )
    }

    /** Finds an original as the disk store does, then deletes [vanishAfterLookup]'s before it is read. */
    private class VanishingOriginalPhotoStore(private val delegate: HikePhotoStore) : HikePhotoStore by delegate {
        var vanishAfterLookup: String? = null

        override suspend fun originalFile(photo: HikePhoto): File? = delegate.originalFile(photo)?.also { file ->
            if (photo.id == vanishAfterLookup) file.delete()
        }
    }

    /** Holds a save whose ZIP is staged whole, and not yet in the document the hiker chose, until [release]. */
    private class HeldDestination(private val delegate: PhotoFileIo) : PhotoFileIo by delegate {
        val reached = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()

        override suspend fun writeStreamToUri(uriString: String, writer: (OutputStream) -> Unit): Result<Unit> {
            reached.complete(Unit)
            release.await()
            return delegate.writeStreamToUri(uriString, writer)
        }
    }

    private companion object {
        const val EXISTING_URI = "content://exports/kept-copy.zip"
    }
}
