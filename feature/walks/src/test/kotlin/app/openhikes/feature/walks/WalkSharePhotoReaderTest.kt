package app.openhikes.feature.walks

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.core.graphics.createBitmap
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.data.PhotoBitmapDecoder
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WalkSharePhotoReaderTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        RevokingPhotoProvider.reset()
        Robolectric.buildContentProvider(RevokingPhotoProvider::class.java).create(RevokingPhotoProvider.AUTHORITY)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun readBitmapDecodesDownscaledImageAndHandlesUnreadableOrRevokedUris() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val reader = ContentResolverWalkSharePhotoReader(context = context, ioDispatcher = dispatcher)

        val validFile = createJpegFile("large.jpg", width = 600, height = 400)
        val corruptFile = tempFolder.newFile("corrupt.jpg").apply { writeBytes(byteArrayOf(0x01, 0x02, 0x03)) }

        val decoded = reader.readBitmap(Uri.fromFile(validFile).toString(), maxEdgePx = 200)
        assertThat(decoded).isNotNull()
        assertThat(maxOf(decoded!!.width, decoded.height)).isAtMost(200)
        decoded.recycle()

        assertThat(reader.readBitmap(Uri.fromFile(corruptFile).toString(), maxEdgePx = 200)).isNull()
        assertThat(reader.readBitmap("content://${RevokingPhotoProvider.AUTHORITY}/revoked", maxEdgePx = 200)).isNull()
        assertThat(reader.readBitmap(Uri.fromFile(validFile).toString(), maxEdgePx = 0)).isNull()

        val gate = CompletableDeferred<Unit>()
        var cancelled = false
        val job = launch {
            try {
                gate.await()
                reader.readBitmap(Uri.fromFile(validFile).toString(), maxEdgePx = 200)
            } catch (_: CancellationException) {
                cancelled = true
            }
        }
        runCurrent()
        job.cancel()
        runCurrent()
        assertThat(cancelled).isTrue()
    }

    @Test
    fun photoPickerAndGalleryGiveTheSameUprightTransposedPixels() = runTest {
        val reader = ContentResolverWalkSharePhotoReader(context, StandardTestDispatcher(testScheduler))
        val bytes = requireNotNull(javaClass.getResourceAsStream("/fixtures/photos/asymmetric-transposed.jpg"))
            .use { it.readBytes() }
        val file = tempFolder.newFile("transposed.jpg").apply { writeBytes(bytes) }
        val gallery = requireNotNull(PhotoBitmapDecoder.decodeUprightBitmap(bytes, 200))
        val share = requireNotNull(reader.readBitmap(Uri.fromFile(file).toString(), 200))

        assertThat(share.width).isEqualTo(100)
        assertThat(share.height).isEqualTo(200)
        assertThat(share.config).isNotEqualTo(Bitmap.Config.HARDWARE)
        assertThat(share.sameAs(gallery)).isTrue()
        assertThat(Color.red(share.getPixel(20, 20))).isAtLeast(240)
        assertThat(Color.blue(share.getPixel(80, 20))).isAtLeast(240)
        assertThat(Color.green(share.getPixel(20, 180))).isAtLeast(240)
        assertThat(Color.red(share.getPixel(80, 180))).isAtLeast(240)
        assertThat(Color.green(share.getPixel(80, 180))).isAtLeast(240)
        gallery.recycle()
        share.recycle()
    }

    private fun createJpegFile(name: String, width: Int, height: Int): File {
        val bitmap = createBitmap(width, height, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).drawColor(Color.rgb(30, 110, 80))
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)
        bitmap.recycle()
        return tempFolder.newFile(name).apply { writeBytes(out.toByteArray()) }
    }

    internal class RevokingPhotoProvider : ContentProvider() {
        override fun onCreate(): Boolean = true

        override fun openAssetFile(uri: Uri, mode: String): AssetFileDescriptor {
            if (uri.lastPathSegment == "revoked") throw SecurityException("Permission revoked")
            throw FileNotFoundException("Not found")
        }

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            if (uri.lastPathSegment == "revoked") throw SecurityException("Permission revoked")
            throw FileNotFoundException("Not found")
        }

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?
        ): Cursor? = null

        override fun getType(uri: Uri): String = "image/jpeg"

        override fun insert(uri: Uri, values: ContentValues?): Uri? = null

        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?
        ): Int = 0

        companion object {
            const val AUTHORITY = "app.openhikes.feature.walks.revoking"
            fun reset() = Unit
        }
    }
}
