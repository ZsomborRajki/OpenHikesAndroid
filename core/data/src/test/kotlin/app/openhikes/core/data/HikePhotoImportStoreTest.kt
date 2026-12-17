package app.openhikes.core.data

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.core.graphics.createBitmap
import androidx.exifinterface.media.ExifInterface
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.photos.HikeArchiveLimits
import app.openhikes.core.common.photos.HikeArchiveTooLargeException
import app.openhikes.core.common.photos.HikePhotoArchiveBuilder
import app.openhikes.core.common.photos.PhotoCreditXmp
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.OpenHikesLocalDatabase
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.GpxImportResult
import app.openhikes.core.model.HikeExportFormat
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.HikePhotoLicense
import app.openhikes.core.model.HikePhotoSearchPlan
import app.openhikes.core.model.LibraryPhotoMatch
import app.openhikes.core.model.PhotoLibraryAsset
import app.openhikes.core.model.PhotoMatchEvidence
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.testing.FakeCommonsPhotoSource
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.TestFixtures
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayInputStream
import java.io.File
import java.io.RandomAccessFile
import java.time.ZoneOffset
import java.util.UUID
import java.util.zip.ZipInputStream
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
class HikePhotoImportStoreTest {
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
    fun cameraCaptureMirrorsOptInDeduplicatesAndRemovesPlaceWithoutDeletingPhotos() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val mirror = TestPhotoLibraryMirror()
        val repo = createRepository(dispatcher, mirror = mirror)
        val hikeId = importFixtureHike(repo)
        val spot = GeoCoordinate(47.7185, 12.8318)
        val place = TrailPoint(id = "place-1", hikeId = hikeId, coordinate = spot, name = "Lake View")
        repo.addPlace(hikeId, place).getOrThrow()

        val jpeg = SeededPhotoGenerator.generateJpeg(1)
        val captured = repo.addCameraPhoto(
            hikeId = hikeId,
            rawBytes = jpeg,
            capturedAtEpochMillis = 1_780_000_000_000L,
            coordinate = spot,
            placeId = "place-1",
            saveToSystemLibrary = true
        ).getOrThrow()

        assertThat(mirror.savedCalls).hasSize(1)
        assertThat(repo.hasPhotoFile(captured)).isTrue()
        assertThat(repo.readPhotoThumbnailBytes(captured)).isNotEmpty()
        assertThat(repo.measurePhotoStorageBytes()).isGreaterThan(0L)

        // Picking the mirrored asset again deduplicates instead of creating a second row.
        val deduped = repo.addPickedPhoto(
            hikeId = hikeId,
            bytes = jpeg,
            assetLocalIdentifier = mirror.nextAssetId,
            fallbackCoordinate = spot,
            placeId = "place-1"
        ).getOrThrow()
        assertThat(deduped.id).isEqualTo(captured.id)

        // Removing the place unfiles its photos back to the hike gallery rather than deleting them.
        repo.removePlace(hikeId, "place-1").getOrThrow()
        val updatedHike = repo.observeHike(hikeId).first()!!
        assertThat(updatedHike.places).isEmpty()
        assertThat(updatedHike.photos).hasSize(1)
        assertThat(updatedHike.photos.single().placeId).isNull()
        assertThat(repo.hasPhotoFile(updatedHike.photos.single())).isTrue()
    }

    @Test
    fun deletingPhotoAndDeletingHikeRemoveFilesAndReclaimOrphansHonorsGracePeriod() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val clock = TestClock(1_780_000_600_000L)
        val repo = createRepository(dispatcher, clock = clock)
        val hikeId = importFixtureHike(repo)

        val p1 = repo.addCameraPhoto(
            hikeId = hikeId,
            rawBytes = SeededPhotoGenerator.generateJpeg(1),
            capturedAtEpochMillis = 1_780_000_100_000L,
            coordinate = GeoCoordinate(47.7185, 12.8318)
        ).getOrThrow()
        val p2 = repo.addCameraPhoto(
            hikeId = hikeId,
            rawBytes = SeededPhotoGenerator.generateJpeg(2),
            capturedAtEpochMillis = 1_780_000_200_000L,
            coordinate = GeoCoordinate(47.7190, 12.8325)
        ).getOrThrow()

        repo.removePhoto(hikeId, p1.id).getOrThrow()
        assertThat(repo.hasPhotoFile(p1)).isFalse()
        assertThat(repo.hasPhotoFile(p2)).isTrue()

        // Drop one stale orphan (10 min old) and one fresh orphan (10 sec old) on disk.
        val staleOrphan = File(photosDir, "orphan-old.jpeg").apply {
            writeBytes(SeededPhotoGenerator.generateJpeg(9))
            setLastModified(clock.now().toEpochMilli() - 600_000L)
        }
        val freshOrphan = File(photosDir, "orphan-fresh.jpeg").apply {
            writeBytes(SeededPhotoGenerator.generateJpeg(10))
            setLastModified(clock.now().toEpochMilli() - 10_000L)
        }

        val reclaimed = repo.reclaimOrphanedPhotos().getOrThrow()
        assertThat(reclaimed).isEqualTo(1)
        assertThat(staleOrphan.exists()).isFalse()
        assertThat(freshOrphan.exists()).isTrue()

        // Deleting the hike removes p2's disk file after DB delete.
        repo.deleteHike(hikeId).getOrThrow()
        assertThat(repo.hasPhotoFile(p2)).isFalse()
    }

    @Test
    fun discoveredPhotoRejectsStaleFingerprintWithoutLeavingOrphanFile() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val repo = createRepository(dispatcher)
        val hikeId = importFixtureHike(repo)
        val hike = repo.observeHike(hikeId).first()!!
        val realFingerprint = HikePhotoSearchPlan.fingerprint(hike.route, emptyList())
        val match = LibraryPhotoMatch(
            asset = PhotoLibraryAsset("lib-1", 1_780_000_100_000L, GeoCoordinate(47.7185, 12.8318)),
            coordinate = GeoCoordinate(47.7185, 12.8318),
            evidence = PhotoMatchEvidence.TIME_AND_PLACE,
            secondsFromFix = 0.0
        )

        val staleResult = repo.addDiscoveredPhoto(
            hikeId = hikeId,
            bytes = SeededPhotoGenerator.generateJpeg(3),
            match = match,
            expectedPlanFingerprint = realFingerprint xor 0xFFL
        ).getOrThrow()
        assertThat(staleResult).isNull()
        assertThat(repo.observeHike(hikeId).first()!!.photos).isEmpty()
        assertThat(photosDir.listFiles()?.filter { it.isFile }).isEmpty()

        val validResult = repo.addDiscoveredPhoto(
            hikeId = hikeId,
            bytes = SeededPhotoGenerator.generateJpeg(3),
            match = match,
            expectedPlanFingerprint = realFingerprint
        ).getOrThrow()
        assertThat(validResult).isNotNull()
        assertThat(repo.observeHike(hikeId).first()!!.photos).hasSize(1)
    }

    @Test
    fun prepareSharePhotoFileCreatesUniqueImmutableFilesWithReadableDisplayName() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val repo = createRepository(dispatcher)
        val hikeIdA = importFixtureHike(repo)
        val hikeIdB = importFixtureHike(repo)
        val jpegA = createSizedJpeg(width = 32, height = 24)
        val jpegB = createSizedJpeg(width = 24, height = 32)

        val photoA = repo.addCameraPhoto(
            hikeId = hikeIdA,
            rawBytes = jpegA,
            capturedAtEpochMillis = 1_780_000_100_000L,
            coordinate = GeoCoordinate(47.7185, 12.8318)
        ).getOrThrow()
        val photoB = repo.addCameraPhoto(
            hikeId = hikeIdB,
            rawBytes = jpegB,
            capturedAtEpochMillis = 1_780_000_200_000L,
            coordinate = GeoCoordinate(47.7190, 12.8325)
        ).getOrThrow()

        val preparedA = repo.prepareSharePhotoFile("Thumsee Loop", 1, photoA).getOrThrow()
        val snapshotA = preparedA.file.readBytes()
        val preparedB = repo.prepareSharePhotoFile("Thumsee Loop", 1, photoB).getOrThrow()

        assertThat(preparedA.file.absolutePath).isNotEqualTo(preparedB.file.absolutePath)
        assertThat(preparedA.displayName).isEqualTo("Thumsee Loop-1.jpeg")
        assertThat(preparedA.file.name).isEqualTo(preparedA.displayName)
        assertThat(preparedA.mimeType).isEqualTo("image/jpeg")
        assertThat(preparedA.file.canWrite()).isFalse()
        assertThat(preparedB.displayName).isEqualTo("Thumsee Loop-1.jpeg")
        assertThat(preparedA.file.readBytes()).isEqualTo(snapshotA)
        assertThat(preparedB.file.readBytes()).isNotEqualTo(snapshotA)
    }

    @Test
    fun aSharedCommonsCopyCarriesItsCreditAndTheHikersOwnPhotoGoesWithout() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val repo = createRepository(dispatcher)
        val hikeId = importFixtureHike(repo)
        val own = repo.addCameraPhoto(
            hikeId = hikeId,
            rawBytes = createSizedJpeg(width = 16, height = 12),
            capturedAtEpochMillis = 1_780_000_100_000L,
            coordinate = GeoCoordinate(47.7185, 12.8318)
        ).getOrThrow()
        val licensed = insertLicensedPhoto(hikeId, "commons-zsofia", author = "Zsófia \u05D3\u05E0\u05D4")
        val unnamed = insertLicensedPhoto(hikeId, "commons-unnamed", author = null, licenseUrl = null)
        val originalBytes = File(photosDir, licensed.fileName).readBytes()

        val ownShare = repo.prepareSharePhotoFile("Thumsee Loop", 1, own).getOrThrow()
        val licensedShare = repo.prepareSharePhotoFile("Thumsee Loop", 2, licensed).getOrThrow()
        val unnamedShare = repo.prepareSharePhotoFile("Thumsee Loop", 3, unnamed).getOrThrow()

        // The hiker's own photo goes byte for byte, with no Commons text.
        assertThat(ownShare.creditText).isNull()
        assertThat(ownShare.file.readBytes()).isEqualTo(repo.readPhotoBytes(own))
        val expected = "Photo by \u2068Zsófia \u05D3\u05E0\u05D4\u2069 · CC BY-SA 4.0\n" +
            "https://commons.wikimedia.org/wiki/File:Sample.jpg\n" +
            "https://creativecommons.org/licenses/by-sa/4.0/"
        assertThat(licensedShare.creditText).isEqualTo(expected)
        assertThat(unnamedShare.creditText)
            .isEqualTo("Photo · CC BY-SA 4.0\nhttps://commons.wikimedia.org/wiki/File:Sample.jpg")

        val exif = ExifInterface(licensedShare.file)
        // EXIF holds ASCII only: a name it can't hold is left out, never turned into question marks.
        assertThat(exif.getAttribute(ExifInterface.TAG_ARTIST)).isNull()
        assertThat(exif.getAttribute(ExifInterface.TAG_COPYRIGHT)).isEqualTo(
            "CC BY-SA 4.0 https://commons.wikimedia.org/wiki/File:Sample.jpg " +
                "https://creativecommons.org/licenses/by-sa/4.0/"
        )
        val xmp = checkNotNull(exif.getAttributeBytes(ExifInterface.TAG_XMP)).toString(Charsets.US_ASCII)
        assertThat(xmp).contains("<rdf:li>Zs&#xF3;fia &#x5D3;&#x5E0;&#x5D4;</rdf:li>")
        assertThat(xmp).contains(PhotoCreditXmp.escaped(expected))
        assertThat(ExifInterface(unnamedShare.file).getAttribute(ExifInterface.TAG_COPYRIGHT))
            .isEqualTo("CC BY-SA 4.0 https://commons.wikimedia.org/wiki/File:Sample.jpg")
        // The original in the hike is never stamped.
        assertThat(File(photosDir, licensed.fileName).readBytes()).isEqualTo(originalBytes)
    }

    private suspend fun insertLicensedPhoto(
        hikeId: HikeId,
        id: String,
        author: String?,
        licenseUrl: String? = "https://creativecommons.org/licenses/by-sa/4.0/"
    ): HikePhoto {
        val photo = HikePhoto(
            id = id,
            hikeId = hikeId,
            capturedAtEpochMillis = 1_780_000_180_000L,
            importedAuthorName = author,
            license = HikePhotoLicense(
                name = "CC BY-SA 4.0",
                url = licenseUrl,
                sourceUrl = "https://commons.wikimedia.org/wiki/File:Sample.jpg"
            )
        )
        File(photosDir, photo.fileName).writeBytes(createSizedJpeg(width = 12, height = 16))
        portableDb.hikePhotoDao().insert(photo.toEntity())
        return photo
    }

    @Test
    fun cameraCapturePrefersExifTimestampBeforeFallbackMillis() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val repo = createRepository(dispatcher)
        val hikeId = importFixtureHike(repo)
        val exifMillis = 1_780_000_060_000L
        val callbackFallbackMillis = 1_780_000_360_000L

        val stampedFile = File.createTempFile("exif-camera-", ".jpg")
        try {
            stampedFile.writeBytes(SeededPhotoGenerator.generateJpeg(4))
            assertThat(
                PhotoMetadataCodec.stampCaptureMetadata(
                    file = stampedFile,
                    capturedAtEpochMillis = exifMillis,
                    coordinate = GeoCoordinate(47.7185, 12.8318),
                    zone = ZoneOffset.UTC
                )
            ).isTrue()
            val stampedBytes = stampedFile.readBytes()

            val fromExif = repo.addCameraPhoto(
                hikeId = hikeId,
                rawBytes = stampedBytes,
                capturedAtEpochMillis = callbackFallbackMillis,
                coordinate = GeoCoordinate(47.7185, 12.8318)
            ).getOrThrow()
            assertThat(fromExif.capturedAtEpochMillis).isEqualTo(exifMillis)
        } finally {
            stampedFile.delete()
        }

        val withoutExif = repo.addCameraPhoto(
            hikeId = hikeId,
            rawBytes = SeededPhotoGenerator.generateJpeg(5),
            capturedAtEpochMillis = callbackFallbackMillis,
            coordinate = GeoCoordinate(47.7190, 12.8325)
        ).getOrThrow()
        assertThat(withoutExif.capturedAtEpochMillis).isEqualTo(callbackFallbackMillis)
    }

    @Test
    fun exportHikeArchiveToUriStreamsValidZipToDestination() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fileIo = TestPhotoFileIo()
        val repo = createRepository(dispatcher, photoFileIo = fileIo)
        val hikeId = importFixtureHike(repo)
        val jpeg = SeededPhotoGenerator.generateJpeg(6)
        repo.addCameraPhoto(
            hikeId = hikeId,
            rawBytes = jpeg,
            capturedAtEpochMillis = 1_780_000_120_000L,
            coordinate = GeoCoordinate(47.7185, 12.8318)
        ).getOrThrow()

        repo.exportHikeArchiveToUri(hikeId, "content://exports/thumsee.zip").getOrThrow()

        val zipBytes = requireNotNull(fileIo.writtenArchiveByUri["content://exports/thumsee.zip"])
        val entryNames = mutableListOf<String>()
        ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                entryNames.add(entry.name)
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        assertThat(entryNames.any { it.endsWith(".gpx") }).isTrue()
        assertThat(entryNames.any { it.endsWith("/Photos/photo-1.jpeg") }).isTrue()
    }

    @Test
    fun sharingAHikeWithPhotosZipsItIntoTheShareCacheUnderItsArchiveName() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val repo = createRepository(dispatcher)
        val hikeId = importFixtureHike(repo)
        repo.addCameraPhoto(
            hikeId = hikeId,
            rawBytes = SeededPhotoGenerator.generateJpeg(6),
            capturedAtEpochMillis = 1_780_000_120_000L,
            coordinate = GeoCoordinate(47.7185, 12.8318)
        ).getOrThrow()
        val hike = repo.observeHike(hikeId).first()!!

        val shared = repo.prepareShareFile(hikeId, HikeExportFormat.PHOTO_ARCHIVE).getOrThrow()

        assertThat(shared.displayName).isEqualTo(HikePhotoArchiveBuilder.fileName(hike))
        assertThat(shared.file.name).isEqualTo(shared.displayName)
        assertThat(shared.mimeType).isEqualTo("application/zip")
        val entryNames = mutableListOf<String>()
        ZipInputStream(shared.file.inputStream()).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                entryNames.add(entry.name)
                entry = zis.nextEntry
            }
        }
        val stem = HikePhotoArchiveBuilder.archiveStem(hike)
        assertThat(entryNames).containsAtLeast("$stem/$stem.gpx", "$stem/Photos/photo-1.jpeg")
    }

    @Test
    fun aHikeWhosePhotoOriginalsAreGoneSharesNoArchiveOfItsGpxAlone() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val repo = createRepository(dispatcher)
        val hikeId = importFixtureHike(repo)
        repo.addCameraPhoto(
            hikeId = hikeId,
            rawBytes = SeededPhotoGenerator.generateJpeg(7),
            capturedAtEpochMillis = 1_780_000_120_000L,
            coordinate = GeoCoordinate(47.7185, 12.8318)
        ).getOrThrow()
        photosDir.listFiles()!!.filter { it.isFile }.forEach { it.delete() }

        val shared = repo.prepareShareFile(hikeId, HikeExportFormat.PHOTO_ARCHIVE)

        assertThat(shared.isFailure).isTrue()
        val cacheDir = ApplicationProvider.getApplicationContext<Context>().cacheDir
        assertThat(File(cacheDir, ShareFileStore.HIKES_DIR).walk().filter { it.isFile }.toList())
            .isEmpty()
    }

    @Test
    fun storageUpkeepAlsoSweepsSharedFilesPastTheirRetention() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val clock = TestClock(1_780_000_000_000L)
        val repo = createRepository(dispatcher, clock = clock)
        val hikeId = importFixtureHike(repo)
        val shared = repo.prepareShareFile(hikeId, HikeExportFormat.GPX).getOrThrow()
        clock.advanceBy(java.time.Duration.ofMillis(ShareFileStore.RETENTION_MILLIS))

        repo.reclaimOrphanedPhotos().getOrThrow()

        assertThat(shared.file.exists()).isFalse()
    }

    @Test
    fun storageUpkeepRetiresSharedPhotoCopiesAndLeftoversButNeverTheOriginals() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val clock = TestClock(1_780_000_000_000L)
        val repo = createRepository(dispatcher, clock = clock)
        val hikeId = importFixtureHike(repo)
        val photo = repo.addCameraPhoto(
            hikeId = hikeId,
            rawBytes = SeededPhotoGenerator.generateJpeg(5),
            capturedAtEpochMillis = 1_780_000_100_000L,
            coordinate = GeoCoordinate(47.7185, 12.8318)
        ).getOrThrow()
        val sharedPhotos = File(ApplicationProvider.getApplicationContext<Context>().cacheDir, "shared_photos")
        // What earlier versions left straight in the folder: a gallery copy and a walk card.
        val leftovers = listOf("share-${UUID.randomUUID()}.jpeg", "walk-share-${UUID.randomUUID()}.jpeg")
            .map { name -> File(sharedPhotos.apply { mkdirs() }, name).apply { writeBytes(byteArrayOf(1, 2, 3)) } }
        val sharedPhoto = repo.prepareSharePhotoFile("Thumsee Loop", 1, photo).getOrThrow()
        val sharedGpx = repo.prepareShareFile(hikeId, HikeExportFormat.GPX).getOrThrow()

        clock.advanceBy(java.time.Duration.ofMinutes(30))
        repo.reclaimOrphanedPhotos().getOrThrow()
        assertThat(sharedPhoto.file.isFile).isTrue()
        assertThat(sharedGpx.file.isFile).isTrue()

        clock.advanceBy(java.time.Duration.ofDays(30))
        repo.reclaimOrphanedPhotos().getOrThrow()

        assertThat(sharedPhoto.file.exists()).isFalse()
        assertThat(sharedGpx.file.exists()).isFalse()
        leftovers.forEach { leftover -> assertThat(leftover.exists()).isFalse() }
        assertThat(sharedPhotos.walk().filter { it.isFile }.toList()).isEmpty()
        assertThat(repo.hasPhotoFile(photo)).isTrue()
        assertThat(repo.readPhotoBytes(photo)).isNotEmpty()
    }

    @Test
    fun storageUpkeepSweepsAbandonedCameraFilesWithoutTouchingActiveCapture() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val clock = TestClock(1_780_000_000_000L)
        val captureDir = File(context.cacheDir, CameraCaptureTempStore.DIRECTORY_NAME).apply { deleteRecursively() }
        val tempStore = CameraCaptureTempStore(rootDir = captureDir, clock = clock, ioDispatcher = dispatcher)
        val repo = createRepository(dispatcher, clock = clock, cameraCaptureTempStore = tempStore)
        val activeFile = tempStore.createCaptureFile("capture").apply {
            writeBytes(SeededPhotoGenerator.generateJpeg(1))
            setLastModified(clock.now().toEpochMilli())
        }
        val abandonedFile = File(captureDir, "abandoned-capture.jpg").apply {
            writeBytes(SeededPhotoGenerator.generateJpeg(2))
            setLastModified(clock.now().toEpochMilli())
        }
        clock.advanceBy(java.time.Duration.ofMillis(CameraCaptureTempStore.ABANDONED_GRACE_PERIOD_MILLIS))

        repo.reclaimOrphanedPhotos().getOrThrow()

        assertThat(activeFile.exists()).isTrue()
        assertThat(abandonedFile.exists()).isFalse()
    }

    @Test
    fun uniqueAssetIndexAllowsMultipleNullCameraPhotosAndRejectsDuplicateAssetRows() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val repo = createRepository(dispatcher)
        val hikeId = importFixtureHike(repo)

        val cam1 = repo.addCameraPhoto(
            hikeId = hikeId,
            rawBytes = SeededPhotoGenerator.generateJpeg(1),
            capturedAtEpochMillis = 1_780_000_100_000L,
            coordinate = GeoCoordinate(47.7185, 12.8318)
        ).getOrThrow()
        val cam2 = repo.addCameraPhoto(
            hikeId = hikeId,
            rawBytes = SeededPhotoGenerator.generateJpeg(2),
            capturedAtEpochMillis = 1_780_000_200_000L,
            coordinate = GeoCoordinate(47.7190, 12.8325)
        ).getOrThrow()
        assertThat(cam1.id).isNotEqualTo(cam2.id)

        val picked = repo.addPickedPhoto(
            hikeId = hikeId,
            bytes = SeededPhotoGenerator.generateJpeg(3),
            assetLocalIdentifier = "asset-unique-42",
            fallbackCoordinate = GeoCoordinate(47.7188, 12.8320)
        ).getOrThrow()
        val conflictingRowId = portableDb.hikePhotoDao().insert(
            picked.copy(id = "conflicting-duplicate-id").toEntity()
        )
        assertThat(conflictingRowId).isEqualTo(-1L)
        assertThat(portableDb.hikePhotoDao().getByHikeId(hikeId.value)).hasSize(3)
    }

    @Test
    fun rejects260kTimestampedAndElevationPointsOnEverySingleHikeZipExportPathWithoutLeavingFiles() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fileIo = TestPhotoFileIo()
        val repo = createRepository(dispatcher, photoFileIo = fileIo)
        val route = List(260_000) { index ->
            RouteCoordinate(
                latitude = 47.7180 + index * 0.000001,
                longitude = 12.8310 + index * 0.000001,
                elevationMeters = 530.0 + (index % 50),
                timestampEpochMillis = 1_780_000_000_000L + index * 1_000L
            )
        }
        val saved = repo.saveDrawnTrail(
            title = "Huge Recorded Hike",
            distanceMeters = 50_000.0,
            route = route,
            madeOnEpochMillis = 1_780_000_000_000L
        ).getOrThrow()
        val photo = repo.addCameraPhoto(
            hikeId = saved.id,
            rawBytes = SeededPhotoGenerator.generateJpeg(8),
            capturedAtEpochMillis = 1_780_000_060_000L,
            coordinate = GeoCoordinate(47.7185, 12.8318)
        ).getOrThrow()

        val uri = "content://exports/too-many-points.zip"
        val preflight = repo.prepareHikeArchiveFileName(saved.id)
        val toUri = repo.exportHikeArchiveToUri(saved.id, uri)
        val inMemory = repo.exportHikeArchive(saved.id)
        val share = repo.prepareShareFile(saved.id, HikeExportFormat.PHOTO_ARCHIVE)

        assertThat(preflight.exceptionOrNull()).isInstanceOf(HikeArchiveTooLargeException::class.java)
        assertThat(toUri.exceptionOrNull()).isInstanceOf(HikeArchiveTooLargeException::class.java)
        assertThat(inMemory.exceptionOrNull()).isInstanceOf(HikeArchiveTooLargeException::class.java)
        assertThat(share.exceptionOrNull()).isInstanceOf(HikeArchiveTooLargeException::class.java)

        assertThat(fileIo.writtenArchiveByUri).doesNotContainKey(uri)
        assertThat(fileIo.deletedUris).contains(uri)
        val cacheDir = ApplicationProvider.getApplicationContext<Context>().cacheDir
        assertThat(File(cacheDir, ShareFileStore.HIKES_DIR).walk().filter { it.isFile }.toList())
            .isEmpty()

        val preserved = repo.observeHike(saved.id).first()!!
        assertThat(preserved.route).hasSize(260_000)
        assertThat(preserved.photos.map { it.id }).containsExactly(photo.id)
        assertThat(repo.hasPhotoFile(photo)).isTrue()
    }

    @Test
    fun enforces64MiBPerPhotoBoundAcrossAllExportPaths() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fileIo = TestPhotoFileIo()
        val repo = createRepository(dispatcher, photoFileIo = fileIo)
        val hikeId = importFixtureHike(repo)
        val photo = repo.addCameraPhoto(
            hikeId = hikeId,
            rawBytes = SeededPhotoGenerator.generateJpeg(9),
            capturedAtEpochMillis = 1_780_000_120_000L,
            coordinate = GeoCoordinate(47.7185, 12.8318)
        ).getOrThrow()
        val photoFile = File(photosDir, photo.fileName)

        RandomAccessFile(photoFile, "rw").use { it.setLength(HikeArchiveLimits.STANDARD_MAX_PHOTO_BYTES) }
        assertThat(repo.prepareHikeArchiveFileName(hikeId).isSuccess).isTrue()
        assertThat(repo.prepareShareFile(hikeId, HikeExportFormat.PHOTO_ARCHIVE).isSuccess).isTrue()
        assertThat(repo.exportHikeArchiveToUri(hikeId, "content://exports/exact-64m.zip").isSuccess).isTrue()

        RandomAccessFile(photoFile, "rw").use { it.setLength(HikeArchiveLimits.STANDARD_MAX_PHOTO_BYTES + 1L) }
        val cacheDir = ApplicationProvider.getApplicationContext<Context>().cacheDir
        File(cacheDir, ShareFileStore.HIKES_DIR).deleteRecursively()
        val overUri = "content://exports/over-64m.zip"

        assertRejectsTooLarge(repo, hikeId, overUri, includeInMemory = true)
        assertThat(fileIo.writtenArchiveByUri).doesNotContainKey(overUri)
        assertThat(fileIo.deletedUris).contains(overUri)
        assertThat(File(cacheDir, ShareFileStore.HIKES_DIR).walk().filter { it.isFile }.toList())
            .isEmpty()
        assertThat(repo.hasPhotoFile(photo)).isTrue()
    }

    @Test
    fun includesCreditsInAggregateArchiveLimitAcrossSaveAndShare() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fileIo = TestPhotoFileIo()
        val repo = createRepository(dispatcher, photoFileIo = fileIo)
        val hikeId = importFixtureHike(repo)
        val licensed = HikePhoto(
            id = "commons-credit-1",
            hikeId = hikeId,
            capturedAtEpochMillis = 1_780_000_180_000L,
            coordinate = GeoCoordinate(47.7190, 12.8325),
            importedAuthorName = "Alpine Photographer",
            license = HikePhotoLicense(
                name = "CC BY-SA 4.0",
                url = "https://creativecommons.org/licenses/by-sa/4.0/",
                sourceUrl = "https://commons.wikimedia.org/wiki/File:Sample.jpg"
            )
        )
        File(photosDir, licensed.fileName).writeBytes(SeededPhotoGenerator.generateJpeg(10))
        portableDb.hikePhotoDao().insert(licensed.toEntity())

        val exactTotal = uncompressedArchiveBytes(repo.exportHikeArchive(hikeId).getOrThrow().zipBytes)
        repo.singleHikeArchiveLimits = HikeArchiveLimits(maxTotalBytes = exactTotal)
        assertThat(repo.prepareHikeArchiveFileName(hikeId).isSuccess).isTrue()
        assertThat(repo.prepareShareFile(hikeId, HikeExportFormat.PHOTO_ARCHIVE).isSuccess).isTrue()

        val cacheDir = ApplicationProvider.getApplicationContext<Context>().cacheDir
        File(cacheDir, ShareFileStore.HIKES_DIR).deleteRecursively()
        repo.singleHikeArchiveLimits = HikeArchiveLimits(maxTotalBytes = exactTotal - 1L)
        val creditsOverflowUri = "content://exports/over-credits.zip"
        assertRejectsTooLarge(repo, hikeId, creditsOverflowUri, includeInMemory = false)
        assertThat(fileIo.writtenArchiveByUri).doesNotContainKey(creditsOverflowUri)
        assertThat(fileIo.deletedUris).contains(creditsOverflowUri)
        assertThat(File(cacheDir, ShareFileStore.HIKES_DIR).walk().filter { it.isFile }.toList())
            .isEmpty()
    }

    @Test
    fun refusedSaveKeepsAnExistingDestinationTheHikerChoseToReplace() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fileIo = TestPhotoFileIo()
        val repo = createRepository(dispatcher, photoFileIo = fileIo).apply {
            singleHikeArchiveLimits = HikeArchiveLimits(maxPointCount = 1)
        }
        val hikeId = importFixtureHike(repo)
        val existingUri = "content://exports/earlier-hike.zip"
        val existingBytes = byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x2A)
        fileIo.writtenArchiveByUri[existingUri] = existingBytes

        val result = repo.exportHikeArchiveToUri(hikeId, existingUri)

        assertThat(result.exceptionOrNull()).isInstanceOf(HikeArchiveTooLargeException::class.java)
        assertThat(fileIo.writtenArchiveByUri[existingUri]).isEqualTo(existingBytes)
        assertThat(fileIo.deletedUris).doesNotContain(existingUri)
    }

    @Test
    fun midStreamPhotoOverflowCleansUpPartialZipOnBothSaveAndShare() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val realFileIo = AndroidPhotoFileIo(context = context, ioDispatcher = dispatcher)
        val (dir, backingStore) = createTestPhotoStore(dispatcher, context)
        photosDir = dir
        val deceptiveStore = object : HikePhotoStore by backingStore {
            override suspend fun originalFile(photo: HikePhoto): File? {
                val real = backingStore.originalFile(photo) ?: return null
                return object : File(real.path) {
                    override fun length(): Long = 16L
                }
            }
        }
        val repo = createRepository(dispatcher, photoFileIo = realFileIo, photoStoreOverride = deceptiveStore).apply {
            singleHikeArchiveLimits = HikeArchiveLimits(maxPhotoBytes = 10_000L)
        }
        val hikeId = importFixtureHike(repo)
        val photoId = UUID.randomUUID().toString()
        backingStore.writeOriginal(photoId, SeededPhotoGenerator.generateJpeg(12) + ByteArray(20_000) { 0x33 }, "jpeg")
            .getOrThrow()
        portableDb.hikePhotoDao().insert(
            HikePhoto(
                id = photoId,
                hikeId = hikeId,
                capturedAtEpochMillis = 1_780_000_120_000L,
                coordinate = GeoCoordinate(47.7185, 12.8318)
            ).toEntity()
        )

        val exportDir = File(context.cacheDir, "mid_stream_exports_${UUID.randomUUID()}").apply { mkdirs() }
        val exportTarget = File(exportDir, "partial.zip")
        try {
            val saveResult = repo.exportHikeArchiveToUri(hikeId, Uri.fromFile(exportTarget).toString())
            assertThat(saveResult.exceptionOrNull()).isInstanceOf(HikeArchiveTooLargeException::class.java)
            assertThat(exportTarget.exists()).isFalse()

            val shareResult = repo.prepareShareFile(hikeId, HikeExportFormat.PHOTO_ARCHIVE)
            assertThat(shareResult.exceptionOrNull()).isInstanceOf(HikeArchiveTooLargeException::class.java)
            assertThat(File(context.cacheDir, ShareFileStore.HIKES_DIR).walk().filter { it.isFile }.toList())
                .isEmpty()
        } finally {
            exportDir.deleteRecursively()
        }
    }

    private suspend fun assertRejectsTooLarge(
        repo: OfflineFirstHikeRepository,
        hikeId: HikeId,
        uri: String,
        includeInMemory: Boolean
    ) {
        assertThat(repo.prepareHikeArchiveFileName(hikeId).exceptionOrNull())
            .isInstanceOf(HikeArchiveTooLargeException::class.java)
        assertThat(repo.exportHikeArchiveToUri(hikeId, uri).exceptionOrNull())
            .isInstanceOf(HikeArchiveTooLargeException::class.java)
        if (includeInMemory) {
            assertThat(repo.exportHikeArchive(hikeId).exceptionOrNull())
                .isInstanceOf(HikeArchiveTooLargeException::class.java)
        }
        assertThat(repo.prepareShareFile(hikeId, HikeExportFormat.PHOTO_ARCHIVE).exceptionOrNull())
            .isInstanceOf(HikeArchiveTooLargeException::class.java)
    }

    private fun uncompressedArchiveBytes(zipBytes: ByteArray): Long {
        var total = 0L
        ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                total += zis.readBytes().size.toLong()
                entry = zis.nextEntry
            }
        }
        return total
    }

    private fun createSizedJpeg(width: Int, height: Int): ByteArray {
        val bitmap = createBitmap(width, height)
        val out = java.io.ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out)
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
        dispatcher: kotlinx.coroutines.CoroutineDispatcher,
        mirror: TestPhotoLibraryMirror = TestPhotoLibraryMirror(),
        photoFileIo: PhotoFileIo = TestPhotoFileIo(),
        clock: TestClock = TestClock(1_780_000_000_000L),
        photoStoreOverride: HikePhotoStore? = null,
        cameraCaptureTempStore: CameraCaptureTempStore? = null
    ): OfflineFirstHikeRepository {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val (dir, photoStore) = createTestPhotoStore(dispatcher, context)
        if (!::photosDir.isInitialized) photosDir = dir
        val resolvedTempStore = cameraCaptureTempStore ?: CameraCaptureTempStore(
            rootDir = File(context.cacheDir, CameraCaptureTempStore.DIRECTORY_NAME),
            clock = clock,
            ioDispatcher = dispatcher
        )
        return OfflineFirstHikeRepository(
            context = context,
            database = portableDb,
            hikeDao = portableDb.hikeDao(),
            trailPointDao = portableDb.trailPointDao(),
            hikePhotoDao = portableDb.hikePhotoDao(),
            hikeWalkDao = portableDb.hikeWalkDao(),
            hikeLocalStateDao = localDb.hikeLocalStateDao(),
            photoStore = photoStoreOverride ?: photoStore,
            photoLibraryMirror = mirror,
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
            clock = clock,
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher,
            cameraCaptureTempStore = resolvedTempStore
        )
    }
}
