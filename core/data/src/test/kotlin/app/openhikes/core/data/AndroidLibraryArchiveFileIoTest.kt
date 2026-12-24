package app.openhikes.core.data

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.File
import java.io.FilterInputStream
import java.io.FilterOutputStream
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** What a documents provider answers, and how it fails, through the real `ContentResolver`. */
@RunWith(RobolectricTestRunner::class)
class AndroidLibraryArchiveFileIoTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val provider = TestDocumentsProvider.install()

    /** A cloud provider may fetch the whole older backup only to open it, or never answer. */
    @Test
    fun tellsFromTheListingAloneWhetherADocumentHoldsSomething() = runTest {
        for ((listedSize, holdsSomething) in listOf(900L to true, 0L to false, null to null, -1L to null)) {
            provider.listed = "My Hikes.zip" to listedSize

            assertThat(fileIo().describe(URI)).isEqualTo(PickedArchiveDocument("My Hikes.zip", holdsSomething))
        }
        assertThat(provider.calls.toSet()).containsExactly("query")
    }

    @Test
    fun saysThatItDoesNotKnowWhatADocumentHoldsOrIsCalledWhenItIsNotListed() = runTest {
        val unknown = PickedArchiveDocument(name = null, holdsSomething = null)
        provider.listed = null
        assertThat(fileIo().describe(URI)).isEqualTo(unknown)

        provider.listed = null to 900L
        assertThat(fileIo().describe(URI)).isEqualTo(PickedArchiveDocument(name = null, holdsSomething = true))

        for (failure in TestDocumentsProvider.failures()) {
            provider.onCall = { throw failure }
            assertThat(fileIo().describe(URI)).isEqualTo(unknown)
        }
        assertThat(provider.calls.toSet()).containsExactly("query")
    }

    @Test
    fun aProviderThatFailsToOpenTheDocumentIsAnIoFailure() = runTest {
        for (failure in TestDocumentsProvider.failures()) {
            provider.onCall = { throw failure }

            assertIoFailure(failure) { write(URI) { error("Not opened") } }
            assertIoFailure(failure) { read(URI) { error("Not opened") } }
            fileIo().delete(URI)
            fileIo().deleteIfEmpty(URI)
        }
    }

    @Test
    fun aProviderThatFailsWhileTheDocumentIsWrittenOrClosedIsAnIoFailure() = runTest {
        val target = temp.newFile()
        var failure: RuntimeException? = null
        var failingCall = ""
        shadowOf(context.contentResolver).registerOutputStreamSupplier(Uri.parse(URI)) {
            object : FilterOutputStream(target.outputStream()) {
                override fun write(byte: Int) = failAt("write") { super.write(byte) }
                override fun write(bytes: ByteArray, offset: Int, length: Int) =
                    failAt("write") { out.write(bytes, offset, length) }
                override fun flush() = failAt("flush") { out.flush() }
                override fun close() = failAt("close") { out.close() }

                private fun failAt(call: String, goOn: () -> Unit) {
                    if (call == failingCall) throw checkNotNull(failure)
                    goOn()
                }
            }
        }
        for (each in TestDocumentsProvider.failures()) {
            failure = each
            for (call in listOf("write", "flush", "close")) {
                failingCall = call
                assertIoFailure(each) { write(URI) { it.write(BYTES) } }
            }
            failingCall = "write"
            assertIoFailure(each) { write(URI) { it.write(1) } }
        }
    }

    @Test
    fun aProviderThatFailsWhileTheDocumentIsReadOrClosedIsAnIoFailure() = runTest {
        val source = temp.newFile().apply { writeBytes(BYTES) }
        for (failure in TestDocumentsProvider.failures()) {
            for (failsToClose in listOf(false, true)) {
                shadowOf(context.contentResolver).registerInputStreamSupplier(Uri.parse(URI)) {
                    object : FilterInputStream(source.inputStream()) {
                        override fun read(bytes: ByteArray, offset: Int, length: Int): Int =
                            if (failsToClose) super.read(bytes, offset, length) else throw failure

                        override fun close() {
                            super.close()
                            if (failsToClose) throw failure
                        }
                    }
                }
                assertIoFailure(failure) { read(URI) { it.readBytes() } }
            }
        }
    }

    /** A mistake in what writes or reads the archive must show, and a cancelled transfer must end as one. */
    @Test
    fun whatTheBlockItselfThrowsIsNotTakenForTheProviders() = runTest {
        provider.document = temp.newFile()
        for (own in listOf(IllegalStateException("A mistake"), CancellationException("Cancelled"))) {
            for (failure in listOf(failureOf { write(URI) { throw own } }, failureOf { read(URI) { throw own } })) {
                assertThat(failure).isInstanceOf(own.javaClass)
                assertThat(failure).hasMessageThat().isEqualTo(own.message)
            }
        }
    }

    /** To Kotlin it is an [IllegalStateException] like any other. */
    @Test
    fun aCancellationInACallToTheProviderStaysOne() = runTest {
        provider.onCall = { throw CancellationException("Cancelled") }

        for (failure in listOf(failureOf { write(URI) {} }, failureOf { read(URI) {} })) {
            assertThat(failure).isInstanceOf(CancellationException::class.java)
        }
    }

    /** The archive writer closes the stream it is given, but the document is closed in one place only. */
    @Test
    fun theDocumentStaysOpenUntilTheBlockIsDone() = runTest {
        val target = temp.newFile()
        var isClosed = false
        shadowOf(context.contentResolver).registerOutputStreamSupplier(Uri.parse(URI)) {
            object : FilterOutputStream(target.outputStream()) {
                override fun close() {
                    isClosed = true
                    super.close()
                }
            }
        }

        fileIo().write(URI) { output ->
            output.use { it.write(BYTES) }
            assertThat(isClosed).isFalse()
        }

        assertThat(isClosed).isTrue()
        assertThat(target.readBytes()).isEqualTo(BYTES)
    }

    @Test
    fun aProviderThatCannotEmptyADocumentOnOpeningStillTakesABackup() = runTest {
        for (failure in TestDocumentsProvider.failures()) {
            val document = temp.newFile()
            provider.document = document
            provider.calls.clear()
            provider.onCall = { mode -> if (mode == "wt") throw failure }

            fileIo().write(URI) { it.write(BYTES) }

            assertThat(provider.calls).containsExactly("wt", "w").inOrder()
            assertThat(document.readBytes()).isEqualTo(BYTES)
        }
    }

    /** Reading it may mean a download, which the cleanup of a backup that never opened it would wait for. */
    @Test
    fun aDocumentListedAsHoldingSomethingIsKeptWithoutALook() = runTest {
        for ((listedSize, isLookedAt) in listOf(900L to false, 0L to true, null to true)) {
            val holding = temp.newFile().apply { writeBytes(BYTES) }
            provider.document = holding
            provider.listed = "My Hikes.zip" to listedSize
            provider.calls.clear()

            fileIo().deleteIfEmpty(URI)

            assertThat("r" in provider.calls).isEqualTo(isLookedAt)
            assertThat("delete" in provider.calls).isFalse()
            assertThat(holding.readBytes()).isEqualTo(BYTES)
        }
        val empty: File = temp.newFile()
        provider.document = empty

        fileIo().deleteIfEmpty(URI)

        assertThat(empty.exists()).isFalse()
    }

    private fun TestScope.fileIo() = AndroidLibraryArchiveFileIo(context, StandardTestDispatcher(testScheduler))

    private suspend fun TestScope.failureOf(call: suspend LibraryArchiveFileIo.() -> Unit): Throwable? =
        runCatching { fileIo().call() }.exceptionOrNull()

    private suspend fun TestScope.assertIoFailure(
        cause: RuntimeException,
        call: suspend LibraryArchiveFileIo.() -> Unit
    ) {
        val failure = failureOf(call)
        assertWithMessage(cause.toString()).that(failure).isInstanceOf(IOException::class.java)
        // The last one: coroutines hand on a copy of an exception, with the original as its cause.
        assertThat(generateSequence(failure) { it.cause }.last()).isSameInstanceAs(cause)
    }

    private companion object {
        val URI = TestDocumentsProvider.URI
        val BYTES = byteArrayOf(1, 2, 3)
    }
}
