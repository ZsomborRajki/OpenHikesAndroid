package app.openhikes.core.data

import android.content.Context
import android.graphics.Bitmap
import androidx.core.graphics.createBitmap
import androidx.exifinterface.media.ExifInterface
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.photos.ImageDataFormat
import app.openhikes.core.common.photos.PhotoCreditXmp
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.OpenHikesLocalDatabase
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.GpxImportResult
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.HikePhotoLicense
import app.openhikes.core.testing.FakeCommonsPhotoSource
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.TestFixtures
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A photo shared from a saved hike's gallery: a Wikimedia Commons copy goes with its credit as the
 * message and in its own metadata, and the hiker's own photo goes byte for byte with neither.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SharedPhotoCreditTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private lateinit var portableDb: OpenHikesDatabase
    private lateinit var localDb: OpenHikesLocalDatabase
    private lateinit var photosDir: File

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
        File(context.cacheDir, ShareFileStore.PHOTOS_DIR).deleteRecursively()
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

    @Test
    fun aCommonsCopyInAFormatThatCannotCarryItsCreditIsSharedAsAJpegThatDoes() = runTest {
        val repo = createRepository(StandardTestDispatcher(testScheduler))
        val hikeId = importFixtureHike(repo)
        val licensed = insertLicensedPhoto(hikeId, "commons-bmp", author = "Ada", extension = "bmp")
        val original = twoByTwoBmp().also(File(photosDir, licensed.fileName)::writeBytes)

        val share = repo.prepareSharePhotoFile("Thumsee Loop", 1, licensed).getOrThrow()
        val ownShare = repo.prepareSharePhotoFile("Thumsee Loop", 2, licensed.copy(license = null)).getOrThrow()

        assertThat(share.displayName).isEqualTo("Thumsee Loop-1.jpeg")
        assertThat(share.mimeType).isEqualTo("image/jpeg")
        assertThat(ImageDataFormat.detectExtension(share.file.readBytes())).isEqualTo("jpeg")
        assertThat(ExifInterface(share.file).getAttribute(ExifInterface.TAG_ARTIST)).isEqualTo("Ada")
        assertThat(share.creditText).contains("Ada")
        // The hiker's own goes as it is, and so does the original stay.
        assertThat(ownShare.mimeType).isEqualTo("image/bmp")
        assertThat(ownShare.file.readBytes()).isEqualTo(original)
        assertThat(File(photosDir, licensed.fileName).readBytes()).isEqualTo(original)
    }

    private suspend fun insertLicensedPhoto(
        hikeId: HikeId,
        id: String,
        author: String?,
        licenseUrl: String? = "https://creativecommons.org/licenses/by-sa/4.0/",
        extension: String = "jpeg"
    ): HikePhoto {
        val photo = HikePhoto(
            id = id,
            hikeId = hikeId,
            capturedAtEpochMillis = 1_780_000_180_000L,
            pathExtension = extension,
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

    private fun createSizedJpeg(width: Int, height: Int): ByteArray {
        val bitmap = createBitmap(width, height)
        val out = ByteArrayOutputStream()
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

    private fun createRepository(dispatcher: CoroutineDispatcher): OfflineFirstHikeRepository {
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
            gpxFileSink = object : GpxFileSink {
                override suspend fun write(uriString: String, xml: String): Result<Unit> = Result.success(Unit)
            },
            bundledGpxFixtureSource = object : BundledGpxFixtureSource {
                override suspend fun loadFixture(fixtureName: String): Pair<String, ByteArray>? = null
            },
            launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
            clock = TestClock(1_780_000_000_000L),
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher
        )
    }
}
