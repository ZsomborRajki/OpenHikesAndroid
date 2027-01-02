package app.openhikes.core.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.core.graphics.createBitmap
import androidx.exifinterface.media.ExifInterface
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.abs
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PhotoBitmapDecoderTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun fitsANonPowerOfTwoLandscapeEdgeAndPreservesAspectRatio() {
        val original = asymmetricJpeg(ExifInterface.ORIENTATION_NORMAL)

        val decoded = requireNotNull(PhotoBitmapDecoder.decodeUprightBitmap(original.readBytes(), 200))
        assertThat(decoded.width).isEqualTo(200)
        assertThat(decoded.height).isEqualTo(100)
        assertCorners(decoded, listOf(Color.RED, Color.GREEN, Color.BLUE, Color.YELLOW))
        decoded.recycle()
    }

    @Test
    fun fitsAPortraitAndDoesNotUpscale() {
        val original = createBitmap(401, 799).apply { eraseColor(Color.MAGENTA) }
        val bytes = ByteArrayOutputStream().apply { original.compress(Bitmap.CompressFormat.JPEG, 90, this) }
        original.recycle()
        val decoded = requireNotNull(PhotoBitmapDecoder.decodeUprightBitmap(bytes.toByteArray(), 200))
        assertThat(decoded.width).isEqualTo(100)
        assertThat(decoded.height).isEqualTo(200)
        decoded.recycle()
        val unscaled = requireNotNull(PhotoBitmapDecoder.decodeUprightBitmap(bytes.toByteArray(), 2688))
        assertThat(unscaled.width).isEqualTo(401)
        assertThat(unscaled.height).isEqualTo(799)
        unscaled.recycle()
    }

    @Test
    fun rotatesAndMirrorsAsymmetricPixels() {
        val rotated = asymmetricJpeg(ExifInterface.ORIENTATION_ROTATE_90)
        val mirrored = asymmetricJpeg(ExifInterface.ORIENTATION_FLIP_HORIZONTAL)
        val clockwise = requireNotNull(PhotoBitmapDecoder.decodeUprightBitmap(rotated.readBytes(), 200))
        val flipped = requireNotNull(PhotoBitmapDecoder.decodeUprightBitmap(mirrored.readBytes(), 200))

        assertThat(clockwise.width).isEqualTo(100)
        assertThat(clockwise.height).isEqualTo(200)
        assertCorners(clockwise, listOf(Color.BLUE, Color.RED, Color.YELLOW, Color.GREEN))
        assertCorners(flipped, listOf(Color.GREEN, Color.RED, Color.YELLOW, Color.BLUE))
        clockwise.recycle()
        flipped.recycle()
    }

    @Test
    fun stagedPreviewAndStoredThumbnailMatchGalleryAndPreservePickedOriginal() = runTest {
        val original = asymmetricJpeg(ExifInterface.ORIENTATION_TRANSPOSE)
        val bytes = original.readBytes()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = DiskHikePhotoStore(tempFolder.newFolder(), dispatcher, dispatcher)
        val photo = HikePhoto(id = "picked-photo", hikeId = HikeId("hike"), capturedAtEpochMillis = 0)
        store.writeOriginal(photo.id, bytes, photo.pathExtension).getOrThrow()
        val storedOriginal = requireNotNull(store.readOriginalBytes(photo))

        val gallery = requireNotNull(PhotoBitmapDecoder.decodeUprightBitmap(storedOriginal, 200))
        val thumbnail = decodeRawJpeg(requireNotNull(store.readOrBuildThumbnailBytes(photo)))
        val staged = decodeRawJpeg(requireNotNull(StagedPreviewRenderer.renderJpegFromFile(original)))

        assertThat(gallery.width).isEqualTo(100)
        assertThat(gallery.height).isEqualTo(200)
        assertThat(gallery.config).isNotEqualTo(Bitmap.Config.HARDWARE)
        assertThat(thumbnail.height).isEqualTo(HikePhotoStore.THUMBNAIL_MAX_EDGE_PX)
        assertThat(staged.height).isEqualTo(StagedPlacePhotoStore.PREVIEW_MAX_EDGE_PX)
        for (bitmap in listOf(gallery, thumbnail, staged)) {
            assertCorners(bitmap, listOf(Color.RED, Color.BLUE, Color.GREEN, Color.YELLOW))
            bitmap.recycle()
        }
        assertThat(store.readOriginalBytes(photo)).isEqualTo(bytes)
        assertThat(original.readBytes()).isEqualTo(bytes)
    }

    @Test
    fun missingOrMalformedImagesDoNotDecode() {
        assertThat(PhotoBitmapDecoder.decodeUprightBitmap(byteArrayOf(), 200)).isNull()
        assertThat(PhotoBitmapDecoder.decodeUprightBitmap(byteArrayOf(1, 2, 3), 200)).isNull()
        assertThat(PhotoBitmapDecoder.decodeUprightBitmap(byteArrayOf(1), 0)).isNull()
        assertThat(StagedPreviewRenderer.renderJpegFromFile(File(tempFolder.root, "missing"))).isNull()
    }

    @Test
    fun readsAnUprightPictureFromItsFileWithinTheEdge() = runTest {
        val decoded = requireNotNull(decodeFile(asymmetricJpeg(ExifInterface.ORIENTATION_ROTATE_90).path))

        assertThat(decoded.width).isEqualTo(100)
        assertThat(decoded.height).isEqualTo(200)
        assertCorners(decoded, listOf(Color.BLUE, Color.RED, Color.YELLOW, Color.GREEN))
        decoded.recycle()
    }

    @Test
    fun aFileWithNoPictureToShowDecodesToNothing() = runTest {
        val damaged = tempFolder.newFile().apply { writeBytes(byteArrayOf(1, 2, 3)) }

        assertThat(decodeFile(null)).isNull()
        assertThat(decodeFile(" ")).isNull()
        assertThat(decodeFile(File(tempFolder.root, "missing").path)).isNull()
        assertThat(decodeFile(tempFolder.root.path)).isNull()
        assertThat(decodeFile(tempFolder.newFile().path)).isNull()
        assertThat(decodeFile(damaged.path)).isNull()
        assertThat(decodeFile(asymmetricJpeg(ExifInterface.ORIENTATION_NORMAL).path, maxEdgePx = 0)).isNull()
    }

    @Test
    fun aFileTooLargeForMemoryDecodesToNothing() = runTest {
        // Over the largest array there is, so reading it is an OutOfMemoryError on any machine. Only
        // its length is written, which takes no room on the disk.
        val huge = tempFolder.newFile()
        RandomAccessFile(huge, "rw").use { it.setLength(Int.MAX_VALUE + 1L) }

        assertThat(decodeFile(huge.path)).isNull()
    }

    @Test
    fun aCancelledFileReadIsCancelledAndNotAnEmptyAnswer() = runTest {
        val picture = asymmetricJpeg(ExifInterface.ORIENTATION_NORMAL)
        var answered = false
        val read = launch(start = CoroutineStart.UNDISPATCHED) {
            decodeFile(picture.path)
            answered = true
        }
        read.cancelAndJoin()

        assertThat(read.isCancelled).isTrue()
        assertThat(answered).isFalse()
    }

    private suspend fun TestScope.decodeFile(path: String?, maxEdgePx: Int = 200): Bitmap? =
        PhotoBitmapDecoder.decodeUprightFile(path, maxEdgePx, StandardTestDispatcher(testScheduler))

    private fun asymmetricJpeg(orientation: Int): File = tempFolder.newFile().apply {
        val input = requireNotNull(
            PhotoBitmapDecoderTest::class.java.getResourceAsStream("/fixtures/photos/asymmetric-transposed.jpg")
        )
        input.use { stream -> outputStream().use(stream::copyTo) }
        if (orientation != ExifInterface.ORIENTATION_TRANSPOSE) {
            ExifInterface(this).apply {
                setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString())
                saveAttributes()
            }
        }
    }

    private fun decodeRawJpeg(bytes: ByteArray): Bitmap =
        requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))

    private fun assertCorners(bitmap: Bitmap, expected: List<Int>) {
        val left = bitmap.width / 8
        val top = bitmap.height / 8
        val right = bitmap.width - left - 1
        val bottom = bitmap.height - top - 1
        val actual = listOf(
            bitmap.getPixel(left, top),
            bitmap.getPixel(right, top),
            bitmap.getPixel(left, bottom),
            bitmap.getPixel(right, bottom)
        )
        actual.zip(expected).forEach { (pixel, color) ->
            assertThat(abs(Color.red(pixel) - Color.red(color))).isAtMost(12)
            assertThat(abs(Color.green(pixel) - Color.green(color))).isAtMost(12)
            assertThat(abs(Color.blue(pixel) - Color.blue(color))).isAtMost(12)
        }
    }
}
