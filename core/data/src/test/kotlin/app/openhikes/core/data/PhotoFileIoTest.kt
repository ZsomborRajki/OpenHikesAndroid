package app.openhikes.core.data

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.photos.HikeArchiveTooLargeException
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayInputStream
import java.io.File
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PhotoFileIoTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun readBoundedStreamReturnsBytesUpToExactCapAndRejectsOverflow() {
        val exact = ByteArray(1024) { index -> (index % 251).toByte() }
        val exactRead = AndroidPhotoFileIo.readBoundedStream(ByteArrayInputStream(exact), maxBytes = 1024)
        assertThat(exactRead).isEqualTo(exact)

        val smaller = ByteArray(512) { 0x2A }
        val smallerRead = AndroidPhotoFileIo.readBoundedStream(ByteArrayInputStream(smaller), maxBytes = 1024)
        assertThat(smallerRead).isEqualTo(smaller)

        val oversized = ByteArray(1025) { 0x7F }
        val oversizedRead = AndroidPhotoFileIo.readBoundedStream(ByteArrayInputStream(oversized), maxBytes = 1024)
        assertThat(oversizedRead).isNull()
    }

    @Test
    fun writeStreamToUriDeletesPartialFileWhenStreamingFails() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val io = AndroidPhotoFileIo(context = context, ioDispatcher = dispatcher)
        val target = File(temporaryFolder.newFolder("exports"), "partial.zip")
        val uriString = Uri.fromFile(target).toString()

        val result = io.writeStreamToUri(uriString) { output ->
            output.write("PK\u0003\u0004partial".toByteArray())
            throw HikeArchiveTooLargeException("Too large mid-stream")
        }

        assertThat(result.exceptionOrNull()).isInstanceOf(HikeArchiveTooLargeException::class.java)
        assertThat(target.exists()).isFalse()
    }

    @Test
    fun deleteUriIfEmptyRemovesOnlyAnUnwrittenDestination() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val io = AndroidPhotoFileIo(context = context, ioDispatcher = dispatcher)
        val folder = temporaryFolder.newFolder("destinations")
        val created = File(folder, "created.zip").apply { createNewFile() }
        val existing = File(folder, "existing.zip").apply { writeBytes(byteArrayOf(0x50, 0x4B, 0x03, 0x04)) }

        io.deleteUriIfEmpty(Uri.fromFile(created).toString())
        io.deleteUriIfEmpty(Uri.fromFile(existing).toString())

        assertThat(created.exists()).isFalse()
        assertThat(existing.readBytes()).isEqualTo(byteArrayOf(0x50, 0x4B, 0x03, 0x04))
    }

    @Test
    fun readPickedUriEnforcesSyntheticBudgetAndRejectsOversizedOrEmptyFiles() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val io = AndroidPhotoFileIo(context = context, ioDispatcher = dispatcher, maxImageBytes = 64)
        val folder = temporaryFolder.newFolder("picked")
        val exactBytes = ByteArray(64) { index -> (index + 1).toByte() }
        val exact = File(folder, "exact.jpg").apply { writeBytes(exactBytes) }
        val oversized = File(folder, "oversized.jpg").apply { writeBytes(ByteArray(65) { 0x2A }) }
        val empty = File(folder, "empty.jpg").apply { writeBytes(ByteArray(0)) }

        assertThat(io.readPickedUri(Uri.fromFile(exact).toString())?.bytes).isEqualTo(exactBytes)
        assertThat(io.readPickedUri(Uri.fromFile(oversized).toString())).isNull()
        assertThat(io.readPickedUri(Uri.fromFile(empty).toString())).isNull()
    }
}
