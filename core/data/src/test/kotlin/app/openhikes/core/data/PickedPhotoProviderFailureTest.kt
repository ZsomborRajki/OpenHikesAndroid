package app.openhikes.core.data

import android.content.Context
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import java.io.FilterInputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PickedPhotoProviderFailureTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val provider = TestDocumentsProvider.install()
    private val uri = Uri.parse(TestDocumentsProvider.URI)

    @Test
    fun aProviderThatFailsToOpenAPhotoMakesItUnreadableForImportAndSharing() = runTest {
        for (failure in TestDocumentsProvider.failures() + NullPointerException()) {
            provider.onCall = { throw failure }
            assertImportFails(failure)
            provider.calls.clear()
            assertThat(decode()).isNull()
            assertThat(provider.calls).isNotEmpty()
        }
    }

    @Test
    fun cancellationWhenOpeningAPhotoReachesImportAndSharing() = runTest {
        val cancelled = CancellationException()
        provider.onCall = { throw cancelled }
        assertImportFails(cancelled)
        assertThat(runCatching { decode() }.exceptionOrNull()).isInstanceOf(CancellationException::class.java)
    }

    @Test
    fun cancellationDuringTheIdentityQueryAlsoDiscardsTheCopy() = runTest {
        val cancelled = CancellationException()
        val pictures = Robolectric.setupContentProvider(TestPictureProvider::class.java, "example.photos")
        pictures.filesByPath["/7"] = temp.newFile().apply { writeBytes(byteArrayOf(1, 2)) }
        pictures.onRowIdQuery = { throw cancelled }

        assertImportFails(cancelled, "content://example.photos/7")
    }

    @Test
    fun aFailureWhileReadingOrClosingLeavesNoPhotoOrPartialFile() = runTest {
        for (failure in listOf(UnsupportedOperationException(), NullPointerException(), CancellationException())) {
            for (failsToClose in listOf(false, true)) {
                shadowOf(context.contentResolver).registerInputStreamSupplier(uri) {
                    object : FilterInputStream(byteArrayOf(1, 2).inputStream()) {
                        override fun read(bytes: ByteArray, offset: Int, length: Int): Int =
                            if (failsToClose) super.read(bytes, offset, length) else throw failure

                        override fun close() {
                            super.close()
                            if (failsToClose) throw failure
                        }
                    }
                }
                assertImportFails(failure)
            }
        }
    }

    private fun decode() = PhotoBitmapDecoder.decodeUprightBitmap(
        ImageDecoder.createSource(context.contentResolver, uri),
        128
    )

    private suspend fun TestScope.assertImportFails(failure: RuntimeException, source: String = uri.toString()) {
        val files = AndroidPhotoFileIo(context, StandardTestDispatcher(testScheduler))
        val destination = temp.newFile()
        val read = runCatching { files.readPickedUri(source) }
        val copy = runCatching { files.copyPickedUriToFile(source, destination) }
        if (failure is CancellationException) {
            assertThat(read.exceptionOrNull()).isInstanceOf(CancellationException::class.java)
            assertThat(copy.exceptionOrNull()).isInstanceOf(CancellationException::class.java)
        } else {
            assertThat(read.getOrThrow()).isNull()
            assertThat(copy.getOrThrow()).isNull()
        }
        assertThat(destination.exists()).isFalse()
    }
}
