package app.openhikes.core.data

import android.Manifest
import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.core.graphics.createBitmap
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.photos.PhotoAssetIdentity
import app.openhikes.core.model.GeoCoordinate
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PhotoLibrarySourceTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        shadowOf(context as Application).grantPermissions(Manifest.permission.READ_MEDIA_IMAGES)
        FakeMediaStoreProvider.reset()
        Robolectric.buildContentProvider(FakeMediaStoreProvider::class.java).create(MediaStore.AUTHORITY)
    }

    @After
    fun tearDown() {
        FakeMediaStoreProvider.reset()
    }

    @Test
    fun queryAssetsReadsExifViaDescriptorOrStreamWithoutCopyingFullOriginals() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val expectedCoord = GeoCoordinate(latitude = 47.7215, longitude = 12.8345)
        val jpegFile = createStampedJpegWithTrailingPadding(
            name = "candidate-descriptor.jpg",
            coordinate = expectedCoord,
            paddingBytes = 64 * 1024
        )
        val streamOnlyFile = createStampedJpegWithTrailingPadding(
            name = "candidate-stream.jpg",
            coordinate = GeoCoordinate(latitude = 47.7300, longitude = 12.8400),
            paddingBytes = 64 * 1024
        )
        val streamBytesRead = AtomicInteger(0)
        val streamClosed = AtomicBoolean(false)
        val streamOnlyBytes = streamOnlyFile.readBytes()
        val trackingStream = object : java.io.ByteArrayInputStream(streamOnlyBytes) {
            override fun read(): Int {
                val next = super.read()
                if (next != -1) streamBytesRead.incrementAndGet()
                return next
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                val count = super.read(b, off, len)
                if (count > 0) streamBytesRead.addAndGet(count)
                return count
            }

            override fun close() {
                streamClosed.set(true)
                super.close()
            }
        }
        val streamUri = android.content.ContentUris.withAppendedId(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            102L
        )
        shadowOf(context.contentResolver).registerInputStream(streamUri, trackingStream)

        FakeMediaStoreProvider.rows = listOf(
            FakeMediaRow(id = 101L, dateTakenMillis = 1_780_000_005_000L),
            FakeMediaRow(id = 102L, dateTakenMillis = 1_780_000_006_000L),
            FakeMediaRow(id = 103L, dateTakenMillis = 1_780_000_007_000L)
        )
        FakeMediaStoreProvider.fileOpener = { id ->
            when (id) {
                101L -> ParcelFileDescriptor.open(jpegFile, ParcelFileDescriptor.MODE_READ_ONLY)
                102L -> throw FileNotFoundException("Stream-only asset")
                103L -> throw SecurityException("Revoked item")
                else -> throw FileNotFoundException("Unknown")
            }
        }
        FakeMediaStoreProvider.assetOpener = { id ->
            when (id) {
                101L -> AssetFileDescriptor(
                    ParcelFileDescriptor.open(jpegFile, ParcelFileDescriptor.MODE_READ_ONLY),
                    0L,
                    AssetFileDescriptor.UNKNOWN_LENGTH
                )
                103L -> throw SecurityException("Revoked item")
                else -> throw FileNotFoundException("No stream")
            }
        }

        val source = AndroidPhotoLibrarySource(
            context = context,
            launchConfigHolder = LaunchConfigHolder(LaunchConfig()),
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher
        )
        val assets = source.queryAssets(1_780_000_000_000L..1_780_000_010_000L)

        assertThat(assets).hasSize(3)
        assertThat(assets[0].coordinate?.latitude).isWithin(0.001).of(expectedCoord.latitude)
        assertThat(assets[0].coordinate?.longitude).isWithin(0.001).of(expectedCoord.longitude)
        assertThat(assets[1].coordinate?.latitude).isWithin(0.001).of(47.7300)
        assertThat(assets[1].coordinate?.longitude).isWithin(0.001).of(12.8400)
        assertThat(assets[2].coordinate).isNull()
        // Stream EXIF read stopped before copying the full padded file and closed the stream.
        assertThat(streamBytesRead.get()).isGreaterThan(0)
        assertThat(streamBytesRead.get()).isLessThan(streamOnlyBytes.size)
        assertThat(streamClosed.get()).isTrue()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun readImageBytesEnforcesBudgetStopsEarlyAndPreservesCancellation() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val exactBytes = ByteArray(64) { index -> (index + 1).toByte() }
        val exactFile = tempFolder.newFile("exact.jpg").apply { writeBytes(exactBytes) }
        val oversizedFile = tempFolder.newFile("oversized.jpg").apply { writeBytes(ByteArray(65) { 0x3C }) }
        val pipeBytesWritten = AtomicInteger(0)

        FakeMediaStoreProvider.assetOpener = { id ->
            when (id) {
                201L -> AssetFileDescriptor(
                    ParcelFileDescriptor.open(exactFile, ParcelFileDescriptor.MODE_READ_ONLY),
                    0L,
                    AssetFileDescriptor.UNKNOWN_LENGTH
                )
                202L -> AssetFileDescriptor(
                    ParcelFileDescriptor.open(oversizedFile, ParcelFileDescriptor.MODE_READ_ONLY),
                    0L,
                    AssetFileDescriptor.UNKNOWN_LENGTH
                )
                203L -> {
                    val pipe = ParcelFileDescriptor.createPipe()
                    val writer = Thread {
                        try {
                            ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]).use { out ->
                                val chunk = ByteArray(32) { 0x55 }
                                repeat(512) {
                                    out.write(chunk)
                                    out.flush()
                                    pipeBytesWritten.addAndGet(chunk.size)
                                }
                            }
                        } catch (_: IOException) {
                            // Closed early once budget exceeded.
                        }
                    }
                    writer.isDaemon = true
                    writer.start()
                    AssetFileDescriptor(pipe[0], 0L, AssetFileDescriptor.UNKNOWN_LENGTH)
                }
                204L -> throw SecurityException("Permission revoked")
                else -> throw FileNotFoundException("Missing")
            }
        }

        val source = AndroidPhotoLibrarySource(
            context = context,
            launchConfigHolder = LaunchConfigHolder(LaunchConfig()),
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher,
            maxImageBytes = 64
        )

        val exactId = requireNotNull(PhotoAssetIdentity.mediaStoreImage(201L))
        val oversizedId = requireNotNull(PhotoAssetIdentity.mediaStoreImage(202L))
        val pipeId = requireNotNull(PhotoAssetIdentity.mediaStoreImage(203L))
        val revokedId = requireNotNull(PhotoAssetIdentity.mediaStoreImage(204L))

        assertThat(source.readImageBytes(exactId)).isEqualTo(exactBytes)
        assertThat(source.readImageBytes(oversizedId)).isNull()
        assertThat(source.readImageBytes(pipeId)).isNull()
        assertThat(pipeBytesWritten.get()).isLessThan(512 * 32)
        assertThat(source.readImageBytes(revokedId)).isNull()

        val gate = CompletableDeferred<Unit>()
        var cancelled = false
        val job = launch {
            try {
                gate.await()
                source.readImageBytes(exactId)
            } catch (_: CancellationException) {
                cancelled = true
            }
        }
        runCurrent()
        job.cancel()
        runCurrent()
        assertThat(cancelled).isTrue()
    }

    private fun createStampedJpegWithTrailingPadding(name: String, coordinate: GeoCoordinate, paddingBytes: Int): File {
        val bitmap = createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out)
        bitmap.recycle()
        val file = tempFolder.newFile(name)
        file.writeBytes(out.toByteArray())
        assertThat(
            PhotoMetadataCodec.stampCaptureMetadata(
                file = file,
                capturedAtEpochMillis = 1_780_000_005_000L,
                coordinate = coordinate
            )
        ).isTrue()
        file.appendBytes(ByteArray(paddingBytes) { 0x00 })
        return file
    }

    internal data class FakeMediaRow(val id: Long, val dateTakenMillis: Long)

    internal class FakeMediaStoreProvider : ContentProvider() {
        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?
        ): Cursor {
            val cursor = MatrixCursor(
                arrayOf(
                    MediaStore.Images.Media._ID,
                    MediaStore.Images.Media.DATE_TAKEN,
                    MediaStore.Images.Media.DATE_ADDED
                )
            )
            for (row in rows) {
                cursor.addRow(arrayOf(row.id, row.dateTakenMillis, row.dateTakenMillis / 1000L))
            }
            return cursor
        }

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            val id = uri.lastPathSegment?.toLongOrNull() ?: throw FileNotFoundException("Bad uri")
            return fileOpener(id)
        }

        override fun openAssetFile(uri: Uri, mode: String): AssetFileDescriptor {
            val id = uri.lastPathSegment?.toLongOrNull() ?: throw FileNotFoundException("Bad uri")
            assetOpenCounts.merge(id, 1, Int::plus)
            return assetOpener(id)
        }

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
            var rows: List<FakeMediaRow> = emptyList()
            var fileOpener: (Long) -> ParcelFileDescriptor = { throw FileNotFoundException("Unconfigured") }
            var assetOpener: (Long) -> AssetFileDescriptor = { throw FileNotFoundException("Unconfigured") }
            private val assetOpenCounts = HashMap<Long, Int>()

            fun assetOpensForId(id: Long): Int = assetOpenCounts[id] ?: 0

            fun reset() {
                rows = emptyList()
                fileOpener = { throw FileNotFoundException("Unconfigured") }
                assetOpener = { throw FileNotFoundException("Unconfigured") }
                assetOpenCounts.clear()
            }
        }
    }
}
