package app.openhikes.core.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.model.CommonsPhotoCredit
import app.openhikes.core.model.CommonsPhotoLicense
import app.openhikes.core.model.CommonsTrailPhoto
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.time.Duration
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PhotoShareRepositoryTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private val clock = TestClock(SHARED_AT_MILLIS)
    private var sweepsScheduled = 0
    private lateinit var stagingDir: File

    private val sharedPhotos: File
        get() = File(context.cacheDir, ShareFileStore.PHOTOS_DIR)

    @Before
    fun setUp() {
        sharedPhotos.deleteRecursively()
        stagingDir = File(context.cacheDir, "community_staging/area_test").apply {
            deleteRecursively()
            mkdirs()
        }
    }

    @After
    fun tearDown() {
        sharedPhotos.deleteRecursively()
        File(context.cacheDir, "community_staging").deleteRecursively()
    }

    @Test
    fun aCommunityPhotoGoesAsACopyOfItsOwnThatOutlivesTheDownloadItWasMadeFrom() = runTest {
        val repository = repository()
        val staged = stage(pageId = 101, bytes = JPEG_BYTES)

        val prepared = repository.prepareCommonsPhoto(photo(101, staged, "File:Thumsee_in_autumn.jpg"))
            .getOrThrow()
        // Leaving the preview, or searching another area, deletes the download.
        stagingDir.deleteRecursively()

        assertThat(prepared.file.readBytes()).isEqualTo(JPEG_BYTES)
        assertThat(prepared.file.canWrite()).isFalse()
        assertThat(prepared.displayName).isEqualTo("Thumsee in autumn.jpeg")
        assertThat(prepared.file.name).isEqualTo(prepared.displayName)
        assertThat(prepared.mimeType).isEqualTo("image/jpeg")
        assertThat(prepared.file.parentFile?.parentFile).isEqualTo(sharedPhotos)
        assertThat(sweepsScheduled).isEqualTo(1)
    }

    @Test
    fun aCommunityPhotoGoesAsCommonsServedItWithItsCreditAsTheMessage() = runTest {
        val repository = repository()
        val staged = stage(pageId = 111, bytes = JPEG_BYTES)
        val credited = photo(111, staged, "File:Thumsee_in_autumn.jpg")
        val unnamed = credited.copy(
            credit = credited.credit.copy(
                author = null,
                license = credited.credit.license.copy(url = null)
            )
        )

        val prepared = repository.prepareCommonsPhoto(credited).getOrThrow()

        assertThat(prepared.file.readBytes()).isEqualTo(JPEG_BYTES)
        assertThat(prepared.creditText).isEqualTo(
            "Photo by Clara Berg · CC BY-SA 4.0\n" +
                "https://commons.wikimedia.org/wiki/File:Thumsee_in_autumn.jpg\n" +
                "https://creativecommons.org/licenses/by-sa/4.0/"
        )
        assertThat(repository.creditText(credited.credit)).isEqualTo(prepared.creditText)
        assertThat(repository.creditText(unnamed.credit))
            .isEqualTo("Photo · CC BY-SA 4.0\nhttps://commons.wikimedia.org/wiki/File:Thumsee_in_autumn.jpg")
    }

    @Test
    fun theNameAndTypeFollowThePictureNotTheDownloadsName() = runTest {
        val repository = repository()
        // Commons hands a PNG thumbnail of an SVG; it was downloaded as commons_202.jpg.
        val png = PNG_BYTES
        val staged = stage(pageId = 202, bytes = png)

        val prepared = repository.prepareCommonsPhoto(photo(202, staged, "File:Trail%20map%3F.svg")).getOrThrow()
        val unnamed = repository.prepareCommonsPhoto(
            photo(202, staged, "https://commons.wikimedia.org/w/index.php?curid=202")
        ).getOrThrow()

        assertThat(prepared.displayName).isEqualTo("Trail map-.png")
        assertThat(prepared.mimeType).isEqualTo("image/png")
        assertThat(unnamed.displayName).isEqualTo("Wikimedia Commons 202.png")
    }

    @Test
    fun aCommonsFileNameCanNeitherLeaveTheShareFolderNorLoseItsLetters() = runTest {
        val repository = repository()
        val staged = stage(pageId = 707, bytes = JPEG_BYTES)

        val tricked = repository.prepareCommonsPhoto(
            photo(707, staged, "File:..%2F..%2Fshared_hikes%2F..%5Cescape.jpg")
        ).getOrThrow()
        val lettered = repository.prepareCommonsPhoto(
            photo(707, staged, "File:Gipfelkreuz_%F0%9F%8F%94%EF%B8%8F_%CE%96%CE%AE%CF%81%CE%B5%CE%B9%CE%B1.jpg")
        ).getOrThrow()

        for (prepared in listOf(tricked, lettered)) {
            assertThat(prepared.file.parentFile?.parentFile).isEqualTo(sharedPhotos)
            assertThat(prepared.file.name).isEqualTo(prepared.displayName)
            assertThat(prepared.displayName).doesNotContain("/")
            assertThat(prepared.displayName).doesNotContain("\\")
        }
        // A summit cross, a mountain emoji and a Greek mountain’s name.
        val expectedStem = "Gipfelkreuz \uD83C\uDFD4\uFE0F \u0396\u03AE\u03C1\u03B5\u03B9\u03B1"
        assertThat(lettered.displayName).isEqualTo("$expectedStem.jpeg")
    }

    @Test
    fun theSamePhotoSharedTwiceInQuickSuccessionGivesTwoDistinctCopies() = runTest {
        val repository = repository()
        val staged = stage(pageId = 303, bytes = JPEG_BYTES)
        val photo = photo(303, staged, "File:Same.jpg")

        val first = repository.prepareCommonsPhoto(photo).getOrThrow()
        val second = repository.prepareCommonsPhoto(photo).getOrThrow()

        assertThat(second.file).isNotEqualTo(first.file)
        assertThat(second.displayName).isEqualTo(first.displayName)
        assertThat(first.file.readBytes()).isEqualTo(JPEG_BYTES)
        assertThat(second.file.readBytes()).isEqualTo(JPEG_BYTES)
    }

    @Test
    fun aPictureNotOnTheDeviceFailsAsMissingAndWritesNothing() = runTest {
        val repository = repository()
        val gone = File(stagingDir, "commons_404.jpg")
        val notAPicture = File(stagingDir, "commons_405.jpg").apply { writeText("<html>") }

        val missing = repository.prepareCommonsPhoto(photo(404, gone, "File:Gone.jpg"))
        val unpathed = repository.prepareCommonsPhoto(photo(404, null, "File:Gone.jpg"))
        val broken = repository.prepareCommonsPhoto(photo(405, notAPicture, "File:Broken.jpg"))

        assertThat(missing.exceptionOrNull()).isInstanceOf(FileNotFoundException::class.java)
        assertThat(unpathed.exceptionOrNull()).isInstanceOf(FileNotFoundException::class.java)
        assertThat(broken.exceptionOrNull()).isInstanceOf(IOException::class.java)
        assertThat(broken.exceptionOrNull()).isNotInstanceOf(FileNotFoundException::class.java)
        assertThat(sharedPhotos.walk().filter { it.isFile }.toList()).isEmpty()
        assertThat(sweepsScheduled).isEqualTo(0)
    }

    @Test
    fun aRenderedImageIsWrittenUnderItsOwnNameAndType() = runTest {
        val repository = repository()

        val card = repository.prepareImage("Thumsee Loop-2026-06-12.jpeg", "image/jpeg", JPEG_BYTES).getOrThrow()
        val again = repository.prepareImage("Thumsee Loop-2026-06-12.jpeg", "image/jpeg", JPEG_BYTES).getOrThrow()

        assertThat(card.displayName).isEqualTo("Thumsee Loop-2026-06-12.jpeg")
        assertThat(card.mimeType).isEqualTo("image/jpeg")
        assertThat(card.file.readBytes()).isEqualTo(JPEG_BYTES)
        assertThat(again.file).isNotEqualTo(card.file)
    }

    @Test
    fun aWalkCardOutlivesTheNextShareAndTheStartupSweepForItsDay() = runTest {
        val repository = repository()
        val cache = shareCache()
        val staged = stage(pageId = 808, bytes = JPEG_BYTES)

        val card = repository.prepareImage("Thumsee Loop-2026-06-12.jpeg", "image/jpeg", JPEG_BYTES).getOrThrow()
        // A card goes into a folder of its own, never loose in the share folder the sweep clears.
        assertThat(card.file.parentFile?.parentFile).isEqualTo(sharedPhotos)
        clock.advanceBy(Duration.ofMillis(ShareFileStore.RETENTION_MILLIS).minusMinutes(1))
        repository.prepareCommonsPhoto(photo(808, staged, "File:Next.jpg")).getOrThrow()
        cache.sweepExpired()

        assertThat(card.file.readBytes()).isEqualTo(JPEG_BYTES)

        clock.advanceBy(Duration.ofMinutes(1))
        cache.sweepExpired()
        assertThat(card.file.exists()).isFalse()
    }

    @Test
    fun copiesLiveForTheirRetentionThenTheSweepRetiresThemWithoutTouchingTheirSources() = runTest {
        val repository = repository()
        val cache = shareCache()
        val staged = stage(pageId = 606, bytes = JPEG_BYTES)
        val older = repository.prepareCommonsPhoto(photo(606, staged, "File:Older.jpg")).getOrThrow()
        clock.advanceBy(Duration.ofMillis(ShareFileStore.RETENTION_MILLIS).minusMinutes(20))
        val newer = repository.prepareCommonsPhoto(photo(606, staged, "File:Newer.jpg")).getOrThrow()

        clock.advanceBy(Duration.ofMinutes(20))
        cache.sweepExpired()
        assertThat(older.file.exists()).isFalse()
        assertThat(newer.file.isFile).isTrue()

        clock.advanceBy(Duration.ofDays(30))
        cache.sweepExpired()
        assertThat(newer.file.exists()).isFalse()
        assertThat(sharedPhotos.listFiles().orEmpty()).isEmpty()
        assertThat(staged.readBytes()).isEqualTo(JPEG_BYTES)
    }

    private fun TestScope.shareCache() = ShareCache(
        context = context,
        clock = clock,
        ioDispatcher = StandardTestDispatcher(testScheduler),
        sweepScheduler = { sweepsScheduled += 1 }
    )

    private fun TestScope.repository() = DefaultPhotoShareRepository(
        shareCache = shareCache(),
        creditWording = ResourcePhotoCreditWording(context),
        ioDispatcher = StandardTestDispatcher(testScheduler)
    )

    private fun stage(pageId: Int, bytes: ByteArray): File =
        File(stagingDir, "commons_$pageId.jpg").apply { writeBytes(bytes) }

    private fun photo(pageId: Int, staged: File?, source: String) = CommonsTrailPhoto(
        id = CommonsTrailPhoto.idForPage(pageId),
        pageId = pageId,
        coordinate = GeoCoordinate(47.7185, 12.8318),
        capturedAtEpochMillis = SHARED_AT_MILLIS,
        thumbnailUrl = "https://upload.wikimedia.org/thumb/$pageId.jpg",
        credit = CommonsPhotoCredit(
            author = "Clara Berg",
            license = CommonsPhotoLicense(
                name = "CC BY-SA 4.0",
                url = "https://creativecommons.org/licenses/by-sa/4.0/",
                sourceUrl = if (source.startsWith("https://")) {
                    source
                } else {
                    "https://commons.wikimedia.org/wiki/$source"
                }
            )
        ),
        localFilePath = staged?.absolutePath
    )

    private companion object {
        const val SHARED_AT_MILLIS = 1_780_000_000_000L
        val JPEG_BYTES = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3, 4)
        val PNG_BYTES = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 13)
    }
}
