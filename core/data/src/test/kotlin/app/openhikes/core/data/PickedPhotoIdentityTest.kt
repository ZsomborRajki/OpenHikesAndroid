package app.openhikes.core.data

import android.content.Context
import android.graphics.Bitmap
import androidx.core.graphics.createBitmap
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.photos.PhotoAssetIdentity
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.OpenHikesLocalDatabase
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.GpxImportResult
import app.openhikes.core.model.HikeExportFormat
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.HikePhotoSearchPlan
import app.openhikes.core.model.LibraryPhotoMatch
import app.openhikes.core.model.PhotoLibraryAsset
import app.openhikes.core.model.PhotoMatchEvidence
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.testing.FakeCommonsPhotoSource
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.TestFixtures
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.zip.ZipInputStream
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Picks read through the real [AndroidPhotoFileIo] from fake content providers into Room, checking
 * that a picture is reused only when its source proves it is the same asset or its caller stores it
 * under the same id again, and that a file Android cannot open is never kept as one.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PickedPhotoIdentityTest {
    private lateinit var portableDb: OpenHikesDatabase
    private lateinit var localDb: OpenHikesLocalDatabase
    private lateinit var photosDir: File
    private lateinit var providerDir: File

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        portableDb = Room.inMemoryDatabaseBuilder(context, OpenHikesDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        localDb = Room.inMemoryDatabaseBuilder(context, OpenHikesLocalDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        providerDir = File(context.cacheDir, "picked_identity_${UUID.randomUUID()}").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        portableDb.close()
        localDb.close()
        providerDir.deleteRecursively()
        if (::photosDir.isInitialized) photosDir.deleteRecursively()
    }

    @Test
    fun collidingIdsFromTwoProvidersKeepBothPhotosAndTheirPlaces() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val (alps, lakes) = registerCollidingProviders(rowIdQueryFails = false)
        val repo = createRepository(dispatcher)
        val hikeId = importFixtureHike(repo)
        addTwoPlaces(repo, hikeId)

        val alpsPhoto = repo.addPickedPhotoUri(hikeId, ALPS_URI, placeId = ALPS_PLACE).getOrThrow()
        val lakesPhoto = repo.addPickedPhotoUri(hikeId, LAKES_URI, placeId = LAKES_PLACE).getOrThrow()

        assertThat(lakesPhoto.id).isNotEqualTo(alpsPhoto.id)
        assertThat(alpsPhoto.assetLocalIdentifier).isNotEqualTo(lakesPhoto.assetLocalIdentifier)
        assertThat(alpsPhoto.assetLocalIdentifier).isNotEqualTo("7")
        assertDistinctOriginalsAndPlaces(repo, hikeId, alpsPhoto to alps, lakesPhoto to lakes)

        // Picking the same Alps picture again is the same asset: it resolves to the first row and
        // keeps the gallery at two photos.
        val repeat = repo.addPickedPhotoUri(hikeId, ALPS_URI, placeId = ALPS_PLACE).getOrThrow()
        assertThat(repeat.id).isEqualTo(alpsPhoto.id)
        assertThat(repo.observeHike(hikeId).first()!!.photos).hasSize(2)
    }

    @Test
    fun collidingUriIdsWithFailedRowQueriesStillKeepBothPhotosAndTheirPlaces() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val (alps, lakes) = registerCollidingProviders(rowIdQueryFails = true)
        val repo = createRepository(dispatcher)
        val hikeId = importFixtureHike(repo)
        addTwoPlaces(repo, hikeId)

        val alpsPhoto = repo.addPickedPhotoUri(hikeId, ALPS_URI, placeId = ALPS_PLACE).getOrThrow()
        val lakesPhoto = repo.addPickedPhotoUri(hikeId, LAKES_URI, placeId = LAKES_PLACE).getOrThrow()

        assertThat(alpsPhoto.assetLocalIdentifier).isNull()
        assertThat(lakesPhoto.assetLocalIdentifier).isNull()
        assertThat(lakesPhoto.id).isNotEqualTo(alpsPhoto.id)
        assertDistinctOriginalsAndPlaces(repo, hikeId, alpsPhoto to alps, lakesPhoto to lakes)
    }

    @Test
    fun mirroredCameraPhotoIsRecognizedWhenPickedOrFoundAgain() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val mediaStoreId = PhotoAssetIdentity.mediaStoreImage(42L)!!
        val mirror = TestPhotoLibraryMirror().apply { nextAssetId = mediaStoreId }
        val repo = createRepository(dispatcher, mirror)
        val hikeId = importFixtureHike(repo)
        addTwoPlaces(repo, hikeId)
        val jpeg = SeededPhotoGenerator.generateJpeg(4)
        val captured = repo.addCameraPhoto(
            hikeId = hikeId,
            rawBytes = jpeg,
            capturedAtEpochMillis = CAPTURED_AT,
            coordinate = ALPS_SPOT,
            placeId = ALPS_PLACE,
            saveToSystemLibrary = true
        ).getOrThrow()
        val pickerPath = "/picker/0/${PhotoAssetIdentity.PHOTO_PICKER_LOCAL_AUTHORITY}/media/42"
        Robolectric.setupContentProvider(TestPictureProvider::class.java, PhotoAssetIdentity.MEDIA_STORE_AUTHORITY)
            .filesByPath[pickerPath] = File(providerDir, "picker.jpeg").apply { writeBytes(jpeg) }

        val picked = repo.addPickedPhotoUri(hikeId, "content://media$pickerPath", placeId = LAKES_PLACE).getOrThrow()
        val hike = repo.observeHike(hikeId).first()!!
        val found = repo.addDiscoveredPhoto(
            hikeId = hikeId,
            bytes = jpeg,
            match = LibraryPhotoMatch(
                asset = PhotoLibraryAsset(mediaStoreId, CAPTURED_AT, null),
                coordinate = ALPS_SPOT,
                evidence = PhotoMatchEvidence.TIME_AND_PLACE,
                secondsFromFix = 0.0
            ),
            expectedPlanFingerprint = HikePhotoSearchPlan.fingerprint(hike.route, emptyList())
        ).getOrThrow()

        assertThat(picked.id).isEqualTo(captured.id)
        assertThat(found?.id).isEqualTo(captured.id)
        assertThat(repo.observeHike(hikeId).first()!!.photos.map { it.id to it.placeId })
            .containsExactly(captured.id to LAKES_PLACE)
    }

    @Test
    fun aPhotoStoredAgainUnderItsCallersIdStaysOnePhotoWithItsFile() = runTest {
        val repo = createRepository(StandardTestDispatcher(testScheduler))
        val hikeId = importFixtureHike(repo)
        val taken = UUID.randomUUID().toString()
        val picked = UUID.randomUUID().toString()

        repeat(times = 2) {
            repo.addCameraPhoto(hikeId, SeededPhotoGenerator.generateJpeg(1), photoId = taken).getOrThrow()
            repo.addPickedPhoto(hikeId, SeededPhotoGenerator.generateJpeg(2), photoId = picked).getOrThrow()

            val photos = repo.observeHike(hikeId).first()!!.photos
            assertThat(photos.map { photo -> photo.id }).containsExactly(taken, picked)
            assertThat(photos.all { photo -> repo.hasPhotoFile(photo) }).isTrue()
        }
    }

    @Test
    fun photoSavedUnderABareLegacyNumberIsNeverTakenForAMediaStorePicture() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val mediaStoreId = PhotoAssetIdentity.mediaStoreImage(7L)!!
        val mirror = TestPhotoLibraryMirror().apply { nextAssetId = mediaStoreId }
        val repo = createRepository(dispatcher, mirror)
        val hikeId = importFixtureHike(repo)
        addTwoPlaces(repo, hikeId)
        // Before the scoped rule a gallery app's picture `7` was saved under the bare key "7".
        val legacyBytes = createSizedJpeg(64, 64)
        val legacy = repo.addPickedPhoto(hikeId, legacyBytes, "7", ALPS_SPOT, ALPS_PLACE).getOrThrow()

        // A capture mirrored to MediaStore row 7 must neither merge into nor delete the legacy row.
        val cameraBytes = SeededPhotoGenerator.generateJpeg(9)
        val captured = repo.addCameraPhoto(
            hikeId = hikeId,
            rawBytes = cameraBytes,
            capturedAtEpochMillis = CAPTURED_AT,
            coordinate = LAKES_SPOT,
            placeId = null,
            saveToSystemLibrary = true
        ).getOrThrow()
        assertThat(repo.observeHike(hikeId).first()!!.importedPhotoAssetIdentifiers)
            .containsExactly("7", mediaStoreId)

        // Picking MediaStore row 7 finds the mirrored capture, never the legacy photo.
        Robolectric.setupContentProvider(TestPictureProvider::class.java, PhotoAssetIdentity.MEDIA_STORE_AUTHORITY)
            .filesByPath["/external/images/media/7"] =
            File(providerDir, "media7.jpeg").apply { writeBytes(cameraBytes) }
        val picked = repo.addPickedPhotoUri(hikeId, "content://media/external/images/media/7", placeId = LAKES_PLACE)
            .getOrThrow()

        assertThat(picked.id).isEqualTo(captured.id)
        val photos = repo.observeHike(hikeId).first()!!.photos.associateBy { it.id }
        assertThat(photos.mapValues { it.value.placeId })
            .containsExactly(legacy.id, ALPS_PLACE, captured.id, LAKES_PLACE)
        assertThat(repo.readPhotoBytes(photos.getValue(legacy.id))).isEqualTo(legacyBytes)
    }

    @Test
    fun hikePhotoPickedAgainForAPlaceThroughAnotherPickerIsRefiledOnceAndOutlivesThePlace() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val repo = createRepository(dispatcher)
        val hikeId = importFixtureHike(repo)
        addTwoPlaces(repo, hikeId)
        val jpeg = registerMediaStorePicture(42L)
        val onHike = repo.addPickedPhotoUri(hikeId, MEDIA_42_URI, fallbackCoordinate = ALPS_SPOT).getOrThrow()
        assertThat(onHike.placeId).isNull()

        // The photo picker names the same MediaStore row by another URI: one photo, now the place's,
        // still dated and pinned where it came in.
        val refiled = repo.addPickedPhotoUri(
            hikeId,
            PICKER_42_URI,
            fallbackCoordinate = LAKES_SPOT,
            placeId = LAKES_PLACE
        )
            .getOrThrow()

        assertThat(refiled.id).isEqualTo(onHike.id)
        val photo = repo.observeHike(hikeId).first()!!.photos.single()
        assertThat(photo.placeId).isEqualTo(LAKES_PLACE)
        assertThat(photo.capturedAtEpochMillis).isEqualTo(onHike.capturedAtEpochMillis)
        assertThat(photo.coordinate).isEqualTo(onHike.coordinate)
        assertThat(sharedArchivePhotoEntries(repo, hikeId)).hasSize(1)

        // Removing the place keeps the hike's photo and its file.
        repo.removePlace(hikeId, LAKES_PLACE).getOrThrow()
        val kept = repo.observeHike(hikeId).first()!!.photos.single()
        assertThat(kept.id).isEqualTo(onHike.id)
        assertThat(kept.placeId).isNull()
        assertThat(repo.readPhotoBytes(kept)).isEqualTo(jpeg)
    }

    @Test
    fun hikePhotoWhoseFileIsGoneGetsItBackWhenPickedAgainForAPlace() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val repo = createRepository(dispatcher)
        val hikeId = importFixtureHike(repo)
        addTwoPlaces(repo, hikeId)
        val jpeg = registerMediaStorePicture(42L)
        val onHike = repo.addPickedPhotoUri(hikeId, MEDIA_42_URI, fallbackCoordinate = ALPS_SPOT).getOrThrow()
        photosDir.listFiles()!!.filter { it.isFile }.forEach { it.delete() }
        assertThat(repo.hasPhotoFile(onHike)).isFalse()

        val refiled = repo.addPickedPhotoUri(hikeId, PICKER_42_URI, placeId = LAKES_PLACE).getOrThrow()

        assertThat(refiled.id).isEqualTo(onHike.id)
        val photo = repo.observeHike(hikeId).first()!!.photos.single()
        assertThat(photo.placeId).isEqualTo(LAKES_PLACE)
        assertThat(photo.capturedAtEpochMillis).isEqualTo(onHike.capturedAtEpochMillis)
        assertThat(repo.readPhotoBytes(photo)).isEqualTo(jpeg)
        assertThat(sharedArchivePhotoEntries(repo, hikeId)).hasSize(1)
    }

    @Test
    fun hikePhotoWhoseFileIsThereKeepsItsOwnBytesWhenPickedAgain() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val repo = createRepository(dispatcher)
        val hikeId = importFixtureHike(repo)
        addTwoPlaces(repo, hikeId)
        val jpeg = registerMediaStorePicture(42L)
        val onHike = repo.addPickedPhotoUri(hikeId, MEDIA_42_URI, fallbackCoordinate = ALPS_SPOT).getOrThrow()
        // The library row now serves other bytes, an edit made in the gallery after the hike took it.
        val edited = createSizedJpeg(32, 48)
        File(providerDir, "media42.jpeg").writeBytes(edited)

        val refiled = repo.addPickedPhotoUri(hikeId, PICKER_42_URI, placeId = LAKES_PLACE).getOrThrow()

        assertThat(refiled.id).isEqualTo(onHike.id)
        val photo = repo.observeHike(hikeId).first()!!.photos.single()
        assertThat(photo.pathExtension).isEqualTo(onHike.pathExtension)
        assertThat(repo.readPhotoBytes(photo)).isEqualTo(jpeg)
    }

    @Test
    fun hikePhotoWhoseFileIsGoneTakesAPictureInAnotherFormatUnderItsOwnId() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val repo = createRepository(dispatcher)
        val hikeId = importFixtureHike(repo)
        addTwoPlaces(repo, hikeId)
        registerMediaStorePicture(42L)
        val onHike = repo.addPickedPhotoUri(hikeId, MEDIA_42_URI, fallbackCoordinate = ALPS_SPOT).getOrThrow()
        photosDir.listFiles()!!.filter { it.isFile }.forEach { it.delete() }
        val png = createSizedPicture(96, 64, Bitmap.CompressFormat.PNG)
        File(providerDir, "media42.jpeg").writeBytes(png)

        repo.addPickedPhotoUri(hikeId, PICKER_42_URI, placeId = LAKES_PLACE).getOrThrow()

        val photo = repo.observeHike(hikeId).first()!!.photos.single()
        assertThat(photo).isEqualTo(onHike.copy(placeId = LAKES_PLACE, pathExtension = "png"))
        assertThat(repo.readPhotoBytes(photo)).isEqualTo(png)
        assertThat(photosDir.listFiles()!!.filter { it.isFile }.map { it.name }).containsExactly("${onHike.id}.png")
        assertThat(sharedArchivePhotoEntries(repo, hikeId)).hasSize(1)
        assertThat(sharedArchivePhotoEntries(repo, hikeId).single()).endsWith(".png")
    }

    @Test
    fun bytesThatAreNoPictureNeitherMendNorMoveTheHikePhoto() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val repo = createRepository(dispatcher)
        val hikeId = importFixtureHike(repo)
        addTwoPlaces(repo, hikeId)
        registerMediaStorePicture(42L)
        val onHike = repo.addPickedPhotoUri(hikeId, MEDIA_42_URI, fallbackCoordinate = ALPS_SPOT).getOrThrow()
        photosDir.listFiles()!!.filter { it.isFile }.forEach { it.delete() }
        File(providerDir, "media42.jpeg").writeText("not a picture")

        val result = repo.addPickedPhotoUri(hikeId, PICKER_42_URI, placeId = LAKES_PLACE)

        assertThat(result.isFailure).isTrue()
        assertThat(repo.observeHike(hikeId).first()!!.photos).containsExactly(onHike)
        assertThat(photosDir.listFiles()!!.filter { it.isFile }).isEmpty()
    }

    // Android's own decoder: Robolectric's stand-in throws its own errors on a broken file.
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test
    fun aPickedFileThatOnlyStartsLikeAPictureIsRefusedRatherThanKeptBlank() = runTest {
        val repo = createRepository(StandardTestDispatcher(testScheduler))
        val hikeId = importFixtureHike(repo)
        // The size of the picture is past the cut.
        val cut = twoByTwoBmp().copyOf(18)

        assertThat(repo.addPickedPhoto(hikeId, cut).isFailure).isTrue()
        assertThat(repo.addPickedPhoto(hikeId, twoByTwoBmp()).getOrThrow().pathExtension).isEqualTo("bmp")

        assertThat(repo.observeHike(hikeId).first()!!.photos).hasSize(1)
        assertThat(photosDir.listFiles()?.filter { it.isFile }).hasSize(1)
    }

    /** Serves MediaStore row [rowId] under both its own URI and the local photo picker's. */
    private fun registerMediaStorePicture(rowId: Long): ByteArray {
        val jpeg = createSizedJpeg(96, 64)
        val file = File(providerDir, "media$rowId.jpeg").apply { writeBytes(jpeg) }
        Robolectric.setupContentProvider(TestPictureProvider::class.java, PhotoAssetIdentity.MEDIA_STORE_AUTHORITY)
            .filesByPath.apply {
                put("/external/images/media/$rowId", file)
                put("/picker/0/${PhotoAssetIdentity.PHOTO_PICKER_LOCAL_AUTHORITY}/media/$rowId", file)
            }
        return jpeg
    }

    private suspend fun sharedArchivePhotoEntries(repo: OfflineFirstHikeRepository, hikeId: HikeId): List<String> {
        val shared = repo.prepareShareFile(hikeId, HikeExportFormat.PHOTO_ARCHIVE).getOrThrow()
        val names = mutableListOf<String>()
        ZipInputStream(shared.file.inputStream()).use { zis ->
            generateSequence { zis.nextEntry }.forEach { names.add(it.name) }
        }
        return names.filter { it.contains("/Photos/") }
    }

    private suspend fun assertDistinctOriginalsAndPlaces(
        repo: OfflineFirstHikeRepository,
        hikeId: HikeId,
        alps: Pair<HikePhoto, ByteArray>,
        lakes: Pair<HikePhoto, ByteArray>
    ) {
        val photos = repo.observeHike(hikeId).first()!!.photos.associateBy { it.id }
        assertThat(photos.keys).containsExactly(alps.first.id, lakes.first.id)
        assertThat(photos.getValue(alps.first.id).placeId).isEqualTo(ALPS_PLACE)
        assertThat(photos.getValue(lakes.first.id).placeId).isEqualTo(LAKES_PLACE)
        assertThat(repo.readPhotoBytes(photos.getValue(alps.first.id))).isEqualTo(alps.second)
        assertThat(repo.readPhotoBytes(photos.getValue(lakes.first.id))).isEqualTo(lakes.second)
    }

    private suspend fun addTwoPlaces(repo: OfflineFirstHikeRepository, hikeId: HikeId) {
        repo.addPlace(hikeId, TrailPoint(id = ALPS_PLACE, hikeId = hikeId, coordinate = ALPS_SPOT, name = "Alps"))
            .getOrThrow()
        repo.addPlace(hikeId, TrailPoint(id = LAKES_PLACE, hikeId = hikeId, coordinate = LAKES_SPOT, name = "Lakes"))
            .getOrThrow()
    }

    /** Two providers whose different pictures share the ID `7`; returns the Alps and Lakes bytes. */
    private fun registerCollidingProviders(rowIdQueryFails: Boolean): Pair<ByteArray, ByteArray> {
        val alpsBytes = createSizedJpeg(64, 64)
        val lakesBytes = createSizedJpeg(128, 64)
        assertThat(alpsBytes).isNotEqualTo(lakesBytes)
        listOf("alps.example" to alpsBytes, "lakes.example" to lakesBytes).forEach { (authority, bytes) ->
            val file = File(providerDir, "$authority.jpeg").apply { writeBytes(bytes) }
            Robolectric.setupContentProvider(TestPictureProvider::class.java, authority).apply {
                filesByPath["/pictures/7"] = file
                this.rowIdQueryFails = rowIdQueryFails
            }
        }
        return alpsBytes to lakesBytes
    }

    private fun createSizedJpeg(width: Int, height: Int): ByteArray =
        createSizedPicture(width, height, Bitmap.CompressFormat.JPEG)

    private fun createSizedPicture(width: Int, height: Int, format: Bitmap.CompressFormat): ByteArray {
        val bitmap = createBitmap(width, height)
        val out = ByteArrayOutputStream()
        bitmap.compress(format, 85, out)
        bitmap.recycle()
        return out.toByteArray()
    }

    private suspend fun importFixtureHike(repo: OfflineFirstHikeRepository): HikeId {
        val result = repo.importGpxBytes(
            bytes = TestFixtures.thumseeLoopFastGpxBytes(),
            fileName = "${TestFixtures.THUMSEE_LOOP_FAST_NAME}.gpx"
        ) as GpxImportResult.Success
        return result.importedHikes.first().id
    }

    private fun createRepository(
        dispatcher: CoroutineDispatcher,
        mirror: TestPhotoLibraryMirror = TestPhotoLibraryMirror()
    ): OfflineFirstHikeRepository {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val clock = TestClock(CAPTURED_AT)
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
            photoFileIo = AndroidPhotoFileIo(context = context, ioDispatcher = dispatcher),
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
            clock = clock,
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher,
            cameraCaptureTempStore = CameraCaptureTempStore(
                rootDir = File(context.cacheDir, CameraCaptureTempStore.DIRECTORY_NAME),
                clock = clock,
                ioDispatcher = dispatcher
            )
        )
    }

    private companion object {
        const val ALPS_URI = "content://alps.example/pictures/7"
        const val LAKES_URI = "content://lakes.example/pictures/7"
        const val MEDIA_42_URI = "content://media/external/images/media/42"
        const val PICKER_42_URI = "content://media/picker/0/${PhotoAssetIdentity.PHOTO_PICKER_LOCAL_AUTHORITY}/media/42"
        const val ALPS_PLACE = "place-alps"
        const val LAKES_PLACE = "place-lakes"
        const val CAPTURED_AT = 1_780_000_000_000L
        val ALPS_SPOT = GeoCoordinate(47.7185, 12.8318)
        val LAKES_SPOT = GeoCoordinate(47.7190, 12.8325)
    }
}
