package app.openhikes.core.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.photos.HikeArchiveLimits
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.OpenHikesLocalDatabase
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.GpxImportFailure
import app.openhikes.core.model.GpxImportResult
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.LeftOutPhotos
import app.openhikes.core.testing.EnglishHikeTitleWords
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Instant
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/**
 * Which files of an archive are restored as photos, when it says they were taken, and what a restore
 * stopped partway leaves on disk.
 */
@RunWith(RobolectricTestRunner::class)
class HikeArchivePhotoRestoreTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private lateinit var portableDb: OpenHikesDatabase
    private lateinit var localDb: OpenHikesLocalDatabase
    private lateinit var photosDir: File

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        portableDb = Room.inMemoryDatabaseBuilder(context, OpenHikesDatabase::class.java)
            .allowMainThreadQueries().build()
        localDb = Room.inMemoryDatabaseBuilder(context, OpenHikesLocalDatabase::class.java)
            .allowMainThreadQueries().build()
    }

    @After
    fun tearDown() {
        portableDb.close()
        localDb.close()
        photosDir.deleteRecursively()
    }

    /**
     * The archive has no credits files, so only the waypoint places and credits the photo: as this app
     * writes it, from a camera whose clock was never set, and after another GPX editor dropped its symbol.
     */
    @Test
    fun aPhotoWithAPlaceholderTimeKeepsItsPictureItsPlaceAndItsCredit() = runTest {
        for ((time, symbol) in listOf("1980-01-01T00:00:00Z" to "<sym>Photo</sym>", "1970-01-01T00:00:00Z" to "")) {
            val waypoint = """
                <wpt lat="47.605" lon="12.805"><time>$time</time><name>Photo</name>
                  <desc>Photo by Bavarian Hiker · CC BY-SA 4.0</desc><link href="$PHOTO_PATH"/>
                  <link href="https://commons.wikimedia.org/wiki/File:Thumsee.jpg"/>$symbol</wpt>
            """.trimIndent()

            val photo = restoredPhoto(archive(waypoint, SeededPhotoGenerator.generateJpeg(1)))

            assertWithMessage(waypoint).that(photo.isPlaceOnly).isFalse()
            assertWithMessage(waypoint).that(photo.coordinate).isEqualTo(GeoCoordinate(47.605, 12.805))
            assertWithMessage(waypoint).that(photo.importedAuthorName).isEqualTo("Bavarian Hiker")
            assertWithMessage(waypoint).that(photo.license?.name).isEqualTo("CC BY-SA 4.0")
            assertWithMessage(waypoint).that(photo.capturedAtEpochMillis).isEqualTo(WALKED_AT)
        }
    }

    @Test
    fun anOldOriginalSurvivesASweepBeforeItsZipImportCommits() = runTest {
        var swept = false
        val importer = store { disk ->
            object : HikePhotoStore by disk {
                override suspend fun writeOriginal(
                    photoId: String,
                    bytes: ByteArray,
                    pathExtension: String
                ): Result<File> {
                    val result = disk.writeOriginal(photoId, bytes, pathExtension)
                    check(result.getOrThrow().setLastModified(1L))
                    assertThat(portableDb.hikePhotoDao().getAll()).isEmpty()
                    assertThat(disk.reclaimOrphans({ emptyList() }, NOW)).isEqualTo(0)
                    swept = true
                    return result
                }
            }
        }

        val bytes = SeededPhotoGenerator.generateJpeg(1)
        val photo = restored(archive(UNSET_CLOCK_MARKER, bytes), importer).second.single()

        assertThat(swept).isTrue()
        assertThat(File(photosDir, photo.fileName).readBytes()).isEqualTo(bytes)
    }

    @Test
    fun aPictureTakesTheTimeInItsOwnFileOnlyWhenItCanHaveBeenTakenThen() = runTest {
        val taken = WALKED_AT + 60_000L
        val timesInFile = listOf(
            taken to taken,
            millis("1980-01-01T00:00:00Z") to WALKED_AT,
            NOW + 2 * DAY_MILLIS to WALKED_AT
        )
        for (waypoint in listOf(UNSET_CLOCK_MARKER, "")) {
            for ((inFile, expected) in timesInFile) {
                val photo = restoredPhoto(archive(waypoint, jpegTakenAt(inFile)))

                assertWithMessage("$waypoint, ${Instant.ofEpochMilli(inFile)}")
                    .that(photo.capturedAtEpochMillis).isEqualTo(expected)
            }
        }
    }

    @Test
    fun aRestoreStoppedAsItStoresAPhotoLeavesNoOriginalBehind() = runTest {
        for (waypoint in listOf(UNSET_CLOCK_MARKER, "")) {
            for (stopsInsideTheWrite in listOf(false, true)) {
                lateinit var restore: Job
                var written = 0
                val store = store { disk ->
                    object : HikePhotoStore by disk {
                        override suspend fun writeOriginal(
                            photoId: String,
                            bytes: ByteArray,
                            pathExtension: String
                        ): Result<File> = disk.writeOriginal(photoId, bytes, pathExtension).also {
                            written = originals().size
                            restore.cancel()
                            // A write cancelled while its bytes reach the disk throws once they are there.
                            if (stopsInsideTheWrite) currentCoroutineContext().ensureActive()
                        }
                    }
                }

                restore = launch { store.restore(archive(waypoint, jpegTakenAt(WALKED_AT)), ARCHIVE_URI) }
                restore.join()

                assertThat(written).isEqualTo(1)
                assertWithMessage("$waypoint, stops inside the write: $stopsInsideTheWrite")
                    .that(originals()).isEmpty()
                assertThat(portableDb.hikeDao().getAllFinishedHikes()).isEmpty()
            }
        }
    }

    @Test
    fun aRestoreTheLibraryRefusesSaysItWasNotSavedAndLeavesNoOriginalBehind() = runTest {
        val source = archive(UNSET_CLOCK_MARKER, SeededPhotoGenerator.generateJpeg(1))
        val store = store()
        refuseWrites(portableDb)

        val refused = store.restore(source, ARCHIVE_URI)

        assertThat(refused).isEqualTo(GpxImportResult.Failure(GpxImportFailure.NOT_SAVED))
        assertThat(originals()).isEmpty()

        allowWrites(portableDb)
        assertThat(restored(source, store).second).hasSize(1)
        assertThat(originals()).hasSize(1)
    }

    /** On a full disk the photo files are what fails first, and the archive itself read fine. */
    @Test
    fun aPhotoTheDeviceWillNotStoreIsNotSaidAsAFileThatCannotBeRead() = runTest {
        val source = archive(UNSET_CLOCK_MARKER, SeededPhotoGenerator.generateJpeg(1))
        val full = store { disk ->
            object : HikePhotoStore by disk {
                override suspend fun writeOriginal(photoId: String, bytes: ByteArray, pathExtension: String) =
                    Result.failure<File>(IOException("No space left on device"))
            }
        }

        val refused = full.restore(source, ARCHIVE_URI)

        assertThat(refused).isEqualTo(GpxImportResult.Failure(GpxImportFailure.NOT_SAVED))
        assertThat(portableDb.hikeDao().getAllFinishedHikes()).isEmpty()
    }

    @Test
    fun aPictureAndroidCannotOpenIsCountedAndNamedAndTheGoodOnesAroundItAreKept() = runTest {
        val (result, photos) = restored(
            archive(
                UNSET_CLOCK_MARKER + UNSET_CLOCK_MARKER.replace(PHOTO_PATH, "Photos/photo-2.tiff"),
                PHOTO_PATH to SeededPhotoGenerator.generateJpeg(1),
                "Photos/photo-2.tiff" to TIFF,
                "Photos/photo-3.jpeg" to SeededPhotoGenerator.generateJpeg(3)
            )
        )

        assertThat(result.unopenedPhotos).isEqualTo(LeftOutPhotos(count = 1, fileNames = listOf("photo-2.tiff")))
        assertThat(result.photosLeftOut).isEqualTo(0)
        // The spot it was taken at stays, as for a photo whose file the archive does not hold.
        assertThat(photos.map { it.isPlaceOnly to (it.coordinate != null) })
            .containsExactly(false to true, true to true, false to false)
        assertThat(originals()).hasSize(2)
    }

    @Test
    fun aFileIsKeptAsWhatItsBytesAreAndNeverForItsName() = runTest {
        val dng = ByteBuffer.allocate(26).order(ByteOrder.LITTLE_ENDIAN)
            .put(TIFF, 0, 8).putShort(1).putShort(0xC612.toShort()).array()
        val files = listOf(
            Triple("photo-1.dng", dng, "dng"),
            Triple("photo-1.bmp", BMP, "bmp"),
            Triple("photo-1.avif", "\u0000\u0000\u0000\u0018ftypavif".encodeToByteArray(), "avif"),
            Triple("photo-1.tiff", SeededPhotoGenerator.generateJpeg(1), "jpeg"),
            Triple("photo-1.dng", TIFF, null),
            Triple("photo-1.jpeg", "<html>Not a picture</html>".encodeToByteArray(), null),
            Triple("photo-1.jpeg", ByteArray(0), null)
        )
        for ((name, bytes, kept) in files) {
            // Robolectric has no decoder for some of these, and only their names are in question here.
            val (result, photos) = restored(archive("", "Photos/$name" to bytes), store(canOpen = { true }))

            assertWithMessage("$name as $kept").that(photos.map { it.pathExtension }).isEqualTo(listOfNotNull(kept))
            assertWithMessage("$name as $kept").that(originals().map { it.readBytes().toList() })
                .isEqualTo(listOfNotNull(kept).map { bytes.toList() })
            assertWithMessage("$name as $kept").that(result.unopenedPhotos)
                .isEqualTo(if (kept == null) LeftOutPhotos(1, listOf(name)) else LeftOutPhotos())
        }
    }

    // Android's own decoder: Robolectric's stand-in throws its own errors on a broken file.
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test
    fun aFileThatOnlyStartsLikeAPictureIsNotKeptAsOne() = runTest {
        val jpeg = SeededPhotoGenerator.generateJpeg(1)
        val zeroSized = BMP.copyOf().apply { fill(0, fromIndex = 18, toIndex = 26) }
        val broken = listOf(
            "photo-1.jpeg" to jpeg.copyOf(24),
            "photo-2.bmp" to zeroSized,
            "photo-3.bmp" to BMP.copyOf(20),
            "photo-4.avif" to "\u0000\u0000\u0000\u0018ftypavif".encodeToByteArray()
        )
        val good = listOf("photo-5.jpeg" to jpeg, "photo-6.bmp" to BMP)

        val (result, photos) = restored(
            archive("", *(broken + good).map { (name, bytes) -> "Photos/$name" to bytes }.toTypedArray())
        )

        assertThat(photos.map { it.pathExtension }).containsExactly("jpeg", "bmp")
        assertThat(result.unopenedPhotos).isEqualTo(LeftOutPhotos(4, broken.take(3).map { it.first }))
        assertThat(originals()).hasSize(2)
    }

    @Test
    fun whatWindowsLeavesInAFolderIsNoPhotoUnlessItIsAPicture() = runTest {
        val (result, photos) = restored(
            archive(
                "",
                "Photos/Thumbs.db" to byteArrayOf(0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte()),
                "Photos/desktop.ini" to SeededPhotoGenerator.generateJpeg(1)
            )
        )

        assertThat(result.unopenedPhotos).isEqualTo(LeftOutPhotos())
        assertThat(photos.map { it.pathExtension }).containsExactly("jpeg")
    }

    @Test
    fun everyFileLeftOutIsCountedOnceAndOnlyTheFirstOnesAreNamed() = runTest {
        val unopened = (1..5).map { "Photos/photo-$it.tiff" to TIFF }
        val credits = "Photos/photo-6.tiff\nFoto von Wanderin · CC BY-SA 4.0\nhttps://example.org/wiki/File:Lake.jpg\n"

        val (result, photos) = restored(
            archive(
                "",
                *unopened.toTypedArray(),
                "Photos/photo-6.tiff" to TIFF,
                "Credits.txt" to credits.encodeToByteArray()
            )
        )

        assertThat(result.unopenedPhotos)
            .isEqualTo(LeftOutPhotos(5, listOf("photo-1.tiff", "photo-2.tiff", "photo-3.tiff")))
        // Somebody else's, under a credit that cannot be kept: left out for that, whatever its format.
        assertThat(result.photosLeftOut).isEqualTo(1)
        assertThat(photos).isEmpty()
        assertThat(originals()).isEmpty()
    }

    @Test
    fun aPhotoPastTheSizeLimitIsLeftOutAloneAndEverythingElseComesThrough() = runTest {
        val small = SeededPhotoGenerator.generateJpeg(1)
        val limits = HikeArchiveLimits(maxPhotoBytes = small.size.toLong())
        val hut = "<wpt lat=\"47.606\" lon=\"12.806\"><name>Hut</name></wpt>"

        val (result, photos) = restored(
            archive(
                hut + UNSET_CLOCK_MARKER + UNSET_CLOCK_MARKER.replace(PHOTO_PATH, "Photos/photo-2.dng"),
                PHOTO_PATH to small,
                "Photos/photo-2.dng" to small + 0,
                "Photos/photo-3.jpeg" to small,
                "Photos/photo-4.tiff" to TIFF,
                "Photos/Thumbs.db" to small + 0
            ),
            store(limits)
        )

        assertThat(result.tooLargePhotos).isEqualTo(LeftOutPhotos(count = 1, fileNames = listOf("photo-2.dng")))
        assertThat(result.unopenedPhotos).isEqualTo(LeftOutPhotos(count = 1, fileNames = listOf("photo-4.tiff")))

        val hikeId = result.importedHikes.single().id.value
        assertThat(portableDb.trailPointDao().getByHikeId(hikeId)).hasSize(1)
        // The left-out photo's place stays, with no picture to show for it.
        assertThat(photos.map { it.isPlaceOnly to (it.coordinate != null) })
            .containsExactly(false to true, true to true, false to false)
        assertThat(originals().map { it.length() }).containsExactly(limits.maxPhotoBytes, limits.maxPhotoBytes)
    }

    private suspend fun TestScope.restoredPhoto(source: GpxFileSource): HikePhoto = restored(source).second.single()

    private suspend fun TestScope.restored(
        source: GpxFileSource,
        store: HikeArchiveImportStore = store()
    ): Pair<GpxImportResult.Success, List<HikePhoto>> {
        val result = store.restore(source, ARCHIVE_URI) as GpxImportResult.Success
        val rows = portableDb.hikePhotoDao().getByHikeId(result.importedHikes.single().id.value)
        return result to rows.map { it.toDomain() }
    }

    private fun originals(): List<File> = photosDir.walkTopDown().filter { it.isFile }.toList()

    private fun TestScope.store(
        limits: HikeArchiveLimits = HikeArchiveLimits(),
        canOpen: (ByteArray) -> Boolean = PhotoBitmapDecoder::canOpen,
        wrap: (HikePhotoStore) -> HikePhotoStore = { it }
    ): HikeArchiveImportStore {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val clock = TestClock(NOW)
        if (::photosDir.isInitialized) photosDir.deleteRecursively()
        val (directory, disk) = createTestPhotoStore(dispatcher)
        photosDir = directory
        return HikeArchiveImportStore(
            stagingManager = PhotoStagingManager(ApplicationProvider.getApplicationContext(), dispatcher),
            gpxImportStore = GpxImportStore(
                titleWords = EnglishHikeTitleWords,
                database = portableDb,
                hikeDao = portableDb.hikeDao(),
                trailPointDao = portableDb.trailPointDao(),
                hikePhotoDao = portableDb.hikePhotoDao(),
                localStateRepairer = HikeLocalStateRepairer(
                    hikeDao = portableDb.hikeDao(),
                    hikeLocalStateDao = localDb.hikeLocalStateDao(),
                    ioDispatcher = dispatcher,
                    defaultDispatcher = dispatcher
                ),
                clock = clock,
                ioDispatcher = dispatcher,
                defaultDispatcher = dispatcher
            ),
            photoStore = wrap(disk),
            clock = clock,
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher,
            archiveLimits = { limits },
            canOpen = canOpen
        )
    }

    private fun jpegTakenAt(epochMillis: Long): ByteArray {
        val file = temporaryFolder.newFile().apply { writeBytes(SeededPhotoGenerator.generateJpeg(2)) }
        check(PhotoMetadataCodec.stampCaptureMetadata(file, epochMillis, coordinate = null))
        return file.readBytes()
    }

    private fun archive(waypoint: String, photo: ByteArray): GpxFileSource = archive(waypoint, PHOTO_PATH to photo)

    private fun archive(waypoint: String, vararg files: Pair<String, ByteArray>): GpxFileSource {
        val gpx = """
            <gpx version="1.1" creator="Editor">$waypoint<trk><name>Year end</name><trkseg>
              <trkpt lat="47.60" lon="12.80"><time>${Instant.ofEpochMilli(WALKED_AT)}</time></trkpt>
              <trkpt lat="47.61" lon="12.81"><time>${Instant.ofEpochMilli(WALKED_AT + HOUR_MILLIS)}</time></trkpt>
            </trkseg></trk></gpx>
        """.trimIndent()
        val zip = ByteArrayOutputStream()
        ZipOutputStream(zip).use { output ->
            for ((name, bytes) in listOf("Hike.gpx" to gpx.encodeToByteArray(), *files)) {
                output.putNextEntry(ZipEntry("Hike/$name"))
                output.write(bytes)
                output.closeEntry()
            }
        }
        return object : GpxFileSource {
            override suspend fun read(uriString: String) = GpxFilePayload("Hike.zip", zip.toByteArray())
        }
    }

    private companion object {
        const val ARCHIVE_URI = "content://downloads/hike.zip"
        const val PHOTO_PATH = "Photos/photo-1.jpeg"

        /** The start of a TIFF, which iOS keeps and Android has no decoder for. */
        val TIFF = byteArrayOf(0x49, 0x49, 0x2A, 0, 8, 0, 0, 0, 0, 0, 0, 0, 0, 0)

        /** A whole BMP of two by two pixels. */
        val BMP: ByteArray = twoByTwoBmp()
        const val HOUR_MILLIS = 3_600_000L
        const val DAY_MILLIS = 24 * HOUR_MILLIS
        val WALKED_AT = millis("2025-12-31T10:00:00Z")
        val NOW = millis("2026-06-10T09:00:00Z")

        /** A photo marker from a camera whose clock was never set. */
        const val UNSET_CLOCK_MARKER = "<wpt lat=\"47.605\" lon=\"12.805\"><time>1980-01-01T00:00:00Z</time>" +
            "<name>Photo</name><link href=\"$PHOTO_PATH\"/><sym>Photo</sym></wpt>"

        fun millis(time: String): Long = Instant.parse(time).toEpochMilli()
    }
}
