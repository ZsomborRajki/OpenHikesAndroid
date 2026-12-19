package app.openhikes.core.data

import android.Manifest
import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.database.CursorWrapper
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
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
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
        val streamOnlyBytes = streamOnlyFile.readBytes()
        val trackingStream = ConsumptionTrackingStream(streamOnlyBytes)
        shadowOf(context.contentResolver).registerInputStream(mediaUri(102L), trackingStream)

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
        assertThat(trackingStream.bytesConsumed).isGreaterThan(0)
        assertThat(trackingStream.bytesConsumed).isLessThan(streamOnlyBytes.size)
        assertThat(trackingStream.closed).isTrue()
    }

    @Test
    fun readImageBytesEnforcesBudgetAndStopsEarly() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val exactBytes = ByteArray(64) { index -> (index + 1).toByte() }
        val exactFile = tempFolder.newFile("exact.jpg").apply { writeBytes(exactBytes) }
        val oversizedFile = tempFolder.newFile("oversized.jpg").apply { writeBytes(ByteArray(65) { 0x3C }) }
        val unknownLengthStream = ConsumptionTrackingStream(ByteArray(16 * 1024) { 0x55 })
        shadowOf(context.contentResolver).registerInputStream(mediaUri(203L), unknownLengthStream)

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
        assertThat(source.readImageBytes(exactId)).isEqualTo(exactBytes)
        assertThat(source.readImageBytes(requireNotNull(PhotoAssetIdentity.mediaStoreImage(202L)))).isNull()
        assertThat(source.readImageBytes(requireNotNull(PhotoAssetIdentity.mediaStoreImage(203L)))).isNull()
        assertThat(unknownLengthStream.bytesConsumed).isEqualTo(65)
        assertThat(unknownLengthStream.closed).isTrue()
        assertThat(source.readImageBytes(requireNotNull(PhotoAssetIdentity.mediaStoreImage(204L)))).isNull()
    }

    @Test
    fun readImageBytesCancelledWhileTheProviderStallsReleasesTheStream() = runBlocking {
        val stalled = StalledProviderStream(deliverBeforeStall = 64)
        shadowOf(context.contentResolver).registerInputStream(mediaUri(205L), stalled)
        val reader = Executors.newSingleThreadExecutor()
        try {
            val readerDispatcher = reader.asCoroutineDispatcher()
            val source = AndroidPhotoLibrarySource(
                context = context,
                launchConfigHolder = LaunchConfigHolder(LaunchConfig()),
                ioDispatcher = readerDispatcher,
                defaultDispatcher = readerDispatcher,
                maxImageBytes = 64
            )
            val job = launch(readerDispatcher) {
                source.readImageBytes(requireNotNull(PhotoAssetIdentity.mediaStoreImage(205L)))
            }
            assertThat(stalled.stalled.await(5, TimeUnit.SECONDS)).isTrue()

            job.cancel()
            withTimeout(5_000) { job.join() }

            assertThat(job.isCancelled).isTrue()
            assertThat(stalled.closed.count).isEqualTo(0)
        } finally {
            reader.shutdownNow()
        }
    }

    @Test
    fun queryAssetsKeepsRowsFoundBeforeTheCursorFails() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        FakeMediaStoreProvider.rows = listOf(
            FakeMediaRow(id = 301L, dateTakenMillis = 1_780_000_005_000L),
            FakeMediaRow(id = 302L, dateTakenMillis = 1_780_000_006_000L)
        )
        FakeMediaStoreProvider.failOnMoveToNextCall = 2

        val source = AndroidPhotoLibrarySource(
            context = context,
            launchConfigHolder = LaunchConfigHolder(LaunchConfig()),
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher
        )
        val assets = source.queryAssets(1_780_000_000_000L..1_780_000_010_000L)

        assertThat(assets.map { it.localIdentifier })
            .containsExactly(PhotoAssetIdentity.mediaStoreImage(301L))
    }

    private fun mediaUri(id: Long): Uri = android.content.ContentUris.withAppendedId(
        MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
        id
    )

    /** An unknown-length source that counts the bytes a reader actually consumed. */
    private class ConsumptionTrackingStream(data: ByteArray) : java.io.ByteArrayInputStream(data) {
        var bytesConsumed: Int = 0
            private set
        var closed: Boolean = false
            private set

        override fun available(): Int = 0

        override fun read(): Int = super.read().also { if (it != -1) bytesConsumed += 1 }

        override fun read(b: ByteArray, off: Int, len: Int): Int =
            super.read(b, off, len).also { if (it > 0) bytesConsumed += it }

        override fun close() {
            closed = true
            super.close()
        }
    }

    /** Delivers [deliverBeforeStall] bytes, then blocks like a stalled provider until closed. */
    private class StalledProviderStream(private val deliverBeforeStall: Int) : InputStream() {
        val stalled = CountDownLatch(1)
        val closed = CountDownLatch(1)

        @Volatile
        private var delivered = 0

        override fun read(): Int {
            val single = ByteArray(1)
            return if (read(single, 0, 1) == -1) -1 else single[0].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (delivered < deliverBeforeStall) {
                val count = minOf(len, deliverBeforeStall - delivered)
                b.fill(0x44, off, off + count)
                delivered += count
                return count
            }
            stalled.countDown()
            if (!closed.await(STALL_TIMEOUT_SECONDS, TimeUnit.SECONDS)) error("Stream was never closed")
            throw IOException("Stream closed")
        }

        override fun close() {
            closed.countDown()
        }

        private companion object {
            const val STALL_TIMEOUT_SECONDS = 10L
        }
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
                cursor.addRow(arrayOf<Any?>(row.id, row.dateTakenMillis, row.dateTakenMillis / 1000L))
            }
            val failingCall = failOnMoveToNextCall ?: return cursor
            return object : CursorWrapper(cursor) {
                private var moveToNextCalls = 0

                override fun moveToNext(): Boolean {
                    moveToNextCalls += 1
                    check(moveToNextCalls != failingCall) { "Cursor window lost" }
                    return super.moveToNext()
                }
            }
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
            var failOnMoveToNextCall: Int? = null
            var fileOpener: (Long) -> ParcelFileDescriptor = { throw FileNotFoundException("Unconfigured") }
            var assetOpener: (Long) -> AssetFileDescriptor = { throw FileNotFoundException("Unconfigured") }
            private val assetOpenCounts = HashMap<Long, Int>()

            fun assetOpensForId(id: Long): Int = assetOpenCounts[id] ?: 0

            fun reset() {
                rows = emptyList()
                failOnMoveToNextCall = null
                fileOpener = { throw FileNotFoundException("Unconfigured") }
                assetOpener = { throw FileNotFoundException("Unconfigured") }
                assetOpenCounts.clear()
            }
        }
    }
}
