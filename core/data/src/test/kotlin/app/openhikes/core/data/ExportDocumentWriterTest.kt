package app.openhikes.core.data

import android.content.Context
import android.net.Uri
import android.system.ErrnoException
import android.system.OsConstants.EBADF
import android.system.OsConstants.EDQUOT
import android.system.OsConstants.EINVAL
import android.system.OsConstants.EIO
import android.system.OsConstants.ENOSPC
import android.system.OsConstants.ENOTSUP
import android.system.OsConstants.EROFS
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.File
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** When a picked document counts as written, and what becomes of one that does not. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class ExportDocumentWriterTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val provider = TestDocumentsProvider.install()
    private lateinit var document: File

    /** Real threads for a provider that does not answer: one waits for it, and the other goes on. */
    private val io = Executors.newFixedThreadPool(2).asCoroutineDispatcher()

    @Before
    fun setUp() {
        document = temp.newFile()
        provider.document = document
    }

    @After
    fun tearDown() = io.close()

    @Test
    fun onlyAnEmptyExportDocumentIsDeletedAsEmpty() = runTest {
        val writer = documents {}
        document.writeBytes(BYTES)
        writer.deleteIfEmpty(URI)
        assertThat(document.readBytes()).isEqualTo(BYTES)
        document.writeBytes(byteArrayOf())
        writer.deleteIfEmpty(URI)
        assertThat(document.exists()).isFalse()
    }

    @Test
    fun everyByteIsWrittenAndTheDocumentStillOpenWhenItIsSynced() = runTest {
        val synced = mutableListOf<ByteArray>()
        val documents = documents { descriptor ->
            assertThat(descriptor.valid()).isTrue()
            synced += document.readBytes()
        }

        assertThat(documents.write(URI) { output -> output.use { it.write(BYTES) } }.isSuccess).isTrue()

        assertThat(synced.single()).isEqualTo(BYTES)
        assertThat(document.readBytes()).isEqualTo(BYTES)
    }

    @Test
    fun aDocumentThatMayNotBeStoredIsAnIoFailureAndDeleted() = runTest {
        val errors = listOf(ENOSPC, EDQUOT, EIO, EROFS, EBADF)
        assertThat(errors.toSet()).hasSize(5)
        for (error in errors) {
            document.createNewFile()
            val refusal = ErrnoException("fsync", error)

            val failure = documents { throw refusal }.write(URI) { it.write(BYTES) }.exceptionOrNull()

            assertWithMessage("errno $error").that(failure).isInstanceOf(IOException::class.java)
            assertThat(generateSequence(failure) { it.cause }.last()).isSameInstanceAs(refusal)
            assertThat(document.exists()).isFalse()
        }
    }

    @Test
    fun aDocumentThatCannotBeSyncedIsStillWritten() = runTest {
        for (error in listOf(EINVAL, ENOTSUP)) {
            val result = documents { throw ErrnoException("fsync", error) }.write(URI) { it.write(BYTES) }

            assertWithMessage("errno $error").that(result.isSuccess).isTrue()
            assertThat(document.readBytes()).isEqualTo(BYTES)
        }
    }

    /** Asking for it could take long, and the document is deleted anyway. */
    @Test
    fun aDocumentThatWasNotWrittenToTheEndIsNotSynced() = runTest {
        val failure = IOException("The library cannot be read")

        val result = documents { error("Synced") }.write(URI) { throw failure }

        assertThat(generateSequence(result.exceptionOrNull()) { it.cause }.last()).isSameInstanceAs(failure)
        assertThat(document.exists()).isFalse()
    }

    /** The provider may only be slow, so the document may be whole. A deletion could also wait for it without end. */
    @Test
    fun aProviderThatNeverSaysWhetherTheDocumentIsStoredIsGivenUpOnAndTheDocumentLeftAlone() = runTest {
        val syncing = CountDownLatch(1)
        val answer = CountDownLatch(1)
        val closed = reportClosing()
        val documents = documents(storing = io.executor) {
            syncing.countDown()
            answer.awaitOrFail()
        }
        val saving = async { documents.write(URI) { it.write(BYTES) } }
        runCurrent()
        syncing.awaitOrFail()

        // Everything due before the limit has run after this, and with runCurrent what is due at it too.
        advanceTimeBy(ExportDocumentWriter.SYNC_LIMIT)
        assertThat(saving.isCompleted).isFalse()
        runCurrent()

        assertThat(saving.getCompleted().exceptionOrNull()).isInstanceOf(IOException::class.java)
        assertThat(document.readBytes()).isEqualTo(BYTES)
        assertThat(provider.calls).doesNotContain("delete")
        assertThat(closed.count).isEqualTo(1)

        // It comes back after all: its thread closes the document, and nothing more happens to it.
        answer.countDown()
        closed.awaitOrFail()
        assertThat(document.readBytes()).isEqualTo(BYTES)
    }

    /** By the time the failure is cleaned up nothing holds the document any more, yet it may be whole. */
    @Test
    fun aDocumentStoredJustAfterTheTimeRanOutIsLeftAlone() = runTest {
        val documents = documents(storing = justTooLate()) {}
        for (isCancelled in listOf(false, true)) {
            provider.calls.clear()
            val saving = async { documents.write(URI) { it.write(BYTES) } }
            runCurrent()

            if (isCancelled) saving.cancel()
            advanceUntilIdle()

            if (!isCancelled) assertThat(saving.await().exceptionOrNull()).isInstanceOf(IOException::class.java)
            assertThat(provider.calls).containsExactly("wt")
            assertThat(document.readBytes()).isEqualTo(BYTES)
        }
    }

    /** Some providers store a document once it is closed, so the late one would replace what was saved after it. */
    @Test
    fun aDocumentThatAnEarlierWriteStillHoldsIsNeitherOpenedNorDeleted() = runTest {
        val late = mutableListOf<Runnable>()
        val documents = documents(storing = { late += it }) {}
        assertThat(documents.write(URI) { it.write(BYTES) }.isFailure).isTrue()

        val refused = documents.write(URI) { it.write(NEWER_BYTES) }
        documents.deleteIfEmpty(URI)

        assertThat(refused.exceptionOrNull()).isInstanceOf(IOException::class.java)
        assertThat(provider.calls).containsExactly("wt")
        assertThat(document.readBytes()).isEqualTo(BYTES)

        // Once the late one has closed it, the document can be written again.
        late.single().run()
        val saving = async { documents.write(URI) { it.write(NEWER_BYTES) } }
        runCurrent()
        late.last().run()
        assertThat(saving.await().isSuccess).isTrue()
        assertThat(document.readBytes()).isEqualTo(NEWER_BYTES)
    }

    /** Some providers store a document once it is closed, and would bring one deleted before that back. */
    @Test
    fun aDocumentCancelledWhileItIsStoredIsClosedBeforeItIsDeleted() = runBlocking {
        val syncing = CountDownLatch(1)
        val answer = CountDownLatch(1)
        val closed = reportClosing()
        var wasClosedAtDeletion = false
        provider.onCall = { call -> if (call == "delete") wasClosedAtDeletion = closed.count == 0L }
        val documents = ExportDocumentWriter(context, io) {
            syncing.countDown()
            answer.awaitOrFail()
        }
        val saving = launch { documents.write(URI) { it.write(BYTES) } }
        withContext(io) { syncing.awaitOrFail() }

        saving.cancel()
        // Whatever the cancellation started has run on the one free thread before this returns.
        withContext(io) {}
        assertThat(saving.isCompleted).isFalse()
        answer.countDown()
        saving.join()

        assertThat(saving.isCancelled).isTrue()
        assertThat(wasClosedAtDeletion).isTrue()
        assertThat(document.exists()).isFalse()
    }

    private fun TestScope.documents(
        storing: Executor = StandardTestDispatcher(testScheduler).asExecutor(),
        fsync: (FileDescriptor) -> Unit
    ) = ExportDocumentWriter(context, StandardTestDispatcher(testScheduler), storing, fsync)

    private fun reportClosing(): CountDownLatch {
        val closed = CountDownLatch(1)
        shadowOf(context.contentResolver).registerOutputStreamSupplier(Uri.parse(URI)) {
            object : FileOutputStream(document) {
                override fun close() {
                    super.close()
                    closed.countDown()
                }
            }
        }
        return closed
    }

    private fun CountDownLatch.awaitOrFail() = check(await(WAIT_SECONDS, TimeUnit.SECONDS)) { "Never let go" }

    private companion object {
        val URI = TestDocumentsProvider.URI
        val BYTES = byteArrayOf(1, 2, 3)
        val NEWER_BYTES = byteArrayOf(4, 5)
        const val WAIT_SECONDS = 20L
    }
}
