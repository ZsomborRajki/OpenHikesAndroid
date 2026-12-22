package app.openhikes.core.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.core.graphics.createBitmap
import androidx.exifinterface.media.ExifInterface
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayInputStream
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
class PhotoBitmapEncoderTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun cameraJpegBakesTransposedStripsAtFullResolutionAndDropsOriginalExif() {
        val width = 2401
        val height = 1801
        val original = createBitmap(width, height)
        val canvas = Canvas(original)
        canvas.drawColor(Color.RED)
        canvas.drawRect(0f, height / 2f, width.toFloat(), height.toFloat(), Paint().apply { color = Color.BLUE })
        canvas.drawRect(width / 2f, 0f, width.toFloat(), height.toFloat(), Paint().apply { color = Color.GREEN })
        val file = tempFolder.newFile()
        file.outputStream().use { original.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        original.recycle()
        ExifInterface(file).apply {
            setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_TRANSPOSE.toString())
            setLatLong(45.0, -122.0)
            saveAttributes()
        }

        val encoded = requireNotNull(PhotoBitmapEncoder.bakeOrientationToJpeg(file.readBytes(), 90))
        val decoded = requireNotNull(BitmapFactory.decodeByteArray(encoded, 0, encoded.size))
        assertThat(decoded.width).isEqualTo(height)
        assertThat(decoded.height).isEqualTo(width)
        assertThat(Color.red(decoded.getPixel(8, 8))).isAtLeast(240)
        assertThat(Color.blue(decoded.getPixel(height - 8, 8))).isAtLeast(240)
        assertThat(Color.green(decoded.getPixel(8, width - 8))).isAtLeast(240)
        assertThat(Color.green(decoded.getPixel(height - 8, width - 8))).isAtLeast(240)
        decoded.recycle()

        val savedExif = ExifInterface(ByteArrayInputStream(encoded))
        assertThat(savedExif.rotationDegrees).isEqualTo(0)
        assertThat(savedExif.isFlipped).isFalse()
        assertThat(savedExif.latLong).isNull()
    }
}
