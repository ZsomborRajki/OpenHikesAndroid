package app.openhikes.core.data

import android.Manifest
import android.content.Context
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsProvider
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.data.PickedArchiveDocument.Contents
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

/** The documents a backup is written to, through the real `ContentResolver` and `DocumentsContract`. */
@RunWith(RobolectricTestRunner::class)
class AndroidLibraryArchiveFileIoTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val provider = Robolectric.buildContentProvider(FolderDocumentsProvider::class.java).create(
        ProviderInfo().apply {
            authority = AUTHORITY
            exported = true
            grantUriPermissions = true
            readPermission = Manifest.permission.MANAGE_DOCUMENTS
            writePermission = Manifest.permission.MANAGE_DOCUMENTS
        }
    ).get()

    @Test
    fun tellsAnEmptyDocumentFromOneThatHoldsSomething() = runTest {
        val fileIo = fileIo()
        val empty = document("New.zip", ByteArray(0))
        val older = document("Old.zip", ByteArray(3))

        for (bySize in listOf(true, false)) {
            assertThat(fileIo.describe(empty, bySize)).isEqualTo(PickedArchiveDocument("New.zip", Contents.NOTHING))
            assertThat(fileIo.describe(older, bySize)).isEqualTo(PickedArchiveDocument("Old.zip", Contents.SOMETHING))
        }
        provider.listedName = "Shown.zip"
        assertThat(fileIo.describe(older, bySize = true).name).isEqualTo("Shown.zip")
    }

    @Test
    fun opensADocumentListedAsHoldingSomethingOnlyWhenTheSizeIsNotToBeTrusted() = runTest {
        val fileIo = fileIo()
        val emptied = document("InTheCloud.zip", ByteArray(0))
        provider.listedSize = 900L
        var opened = 0
        provider.beforeOpening = { opened += 1 }

        assertThat(fileIo.describe(emptied, bySize = true).contents).isEqualTo(Contents.SOMETHING)
        assertThat(opened).isEqualTo(0)
        assertThat(fileIo.describe(emptied, bySize = false).contents).isEqualTo(Contents.UNKNOWN)
        assertThat(opened).isEqualTo(1)
    }

    @Test
    fun saysThatItDoesNotKnowWhatADocumentHoldsOrIsCalledWhenItIsNotShown() = runTest {
        assertThat(fileIo().describe(uriOf("Gone.zip"), bySize = true))
            .isEqualTo(PickedArchiveDocument(name = null, contents = Contents.UNKNOWN))
    }

    @Test
    fun givesUpOnAProviderThatWasAskedWhatADocumentHoldsAndNeverAnswers() = runStalled { stalled ->
        val uri = document("Slow.zip", ByteArray(3))
        provider.beforeOpening = stalled::hold

        val described = stalled.answerAfterTheLimit { stalled.fileIo.describe(uri, bySize = false) }

        assertThat(described).isEqualTo(PickedArchiveDocument("Slow.zip", Contents.UNKNOWN))
    }

    /** It may still go through with it, and would then take whatever was written there since. */
    @Test
    fun writesNothingToADocumentWhoseProviderMayStillDeleteIt() = runStalled { stalled ->
        val uri = document("Slow.zip", ByteArray(0))
        provider.beforeDeleting = stalled::hold

        assertThat(stalled.answerAfterTheLimit { stalled.fileIo.delete(uri) }).isFalse()
        val written = runCatching { stalled.fileIo.write(uri) { it.write(ByteArray(3)) } }
        assertThat(written.exceptionOrNull()).isInstanceOf(IOException::class.java)
        assertThat(File(folder.root, "Slow.zip").length()).isEqualTo(0L)

        stalled.letGo()
        assertThat(folder.root.list()).isEmpty()
        document("Slow.zip", ByteArray(0))
        stalled.fileIo.write(uri) { it.write(ByteArray(3)) }
        assertThat(File(folder.root, "Slow.zip").length()).isEqualTo(3L)
    }

    @Test
    fun saysWhetherADocumentWasRemoved() = runTest {
        val fileIo = fileIo()
        val old = document("Old.zip", ByteArray(3))

        fileIo.deleteIfEmpty(old)
        assertThat(File(folder.root, "Old.zip").exists()).isTrue()
        assertThat(fileIo.delete(old)).isTrue()
        assertThat(folder.root.list()).isEmpty()
        assertThat(fileIo.delete(old)).isFalse()
        fileIo.deleteIfEmpty(document("New.zip", ByteArray(0)))
        assertThat(folder.root.list()).isEmpty()
    }

    @Test
    fun keepsAccessAcrossLaunchesOnlyUntilItIsReleased() = runTest {
        val uris = listOf(document("New.zip", ByteArray(0)), document("Forgotten.zip", ByteArray(0)))

        uris.forEach { fileIo().keepAccess(it) }
        val kept = context.contentResolver.persistedUriPermissions
        assertThat(kept.map { it.uri }).containsExactlyElementsIn(uris.map(Uri::parse))
        assertThat(kept.all { it.isReadPermission && it.isWritePermission }).isTrue()

        // At another launch, which knows of neither.
        fileIo().releaseAccess()
        assertThat(context.contentResolver.persistedUriPermissions).isEmpty()
    }

    private fun runStalled(test: suspend (StalledProvider) -> Unit) = runBlocking {
        val stalled = StalledProvider(context)
        try {
            test(stalled)
        } finally {
            stalled.close()
        }
    }

    private fun TestScope.fileIo() =
        AndroidLibraryArchiveFileIo(context, backgroundScope, StandardTestDispatcher(testScheduler))

    private fun document(name: String, bytes: ByteArray): String {
        provider.root = folder.root
        File(folder.root, name).writeBytes(bytes)
        return uriOf(name)
    }

    private fun uriOf(name: String): String = DocumentsContract.buildDocumentUri(AUTHORITY, name).toString()

    private companion object {
        const val AUTHORITY = "com.example.files.documents"
    }
}

/**
 * A provider that is asked something and does not answer. The clock of whoever asks is the test's
 * own, and moves on only once the question has arrived.
 */
@OptIn(ExperimentalCoroutinesApi::class)
private class StalledProvider(context: Context) {
    private val clock = TestCoroutineScheduler()
    private val threads = Executors.newCachedThreadPool().asCoroutineDispatcher()
    private val app = CoroutineScope(threads + SupervisorJob())
    private val asked = CountDownLatch(1)
    private val mayAnswer = CountDownLatch(1)
    val fileIo = AndroidLibraryArchiveFileIo(context, app, threads)

    /** Keeps the provider's thread. */
    fun hold() {
        asked.countDown()
        mayAnswer.await(WAIT_SECONDS, TimeUnit.SECONDS)
    }

    suspend fun <T> answerAfterTheLimit(question: suspend () -> T): T {
        val answer = CoroutineScope(UnconfinedTestDispatcher(clock)).async { question() }
        assertThat(asked.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue()
        clock.advanceTimeBy(AndroidLibraryArchiveFileIo.ANSWER_LIMIT)
        assertThat(answer.isCompleted).isFalse()
        clock.runCurrent()
        return withTimeout(WAIT_SECONDS.seconds) { answer.await() }
    }

    /** Lets the provider go through with what it was asked. */
    suspend fun letGo() {
        mayAnswer.countDown()
        app.coroutineContext.job.children.forEach { it.join() }
    }

    fun close() {
        mayAnswer.countDown()
        app.cancel()
        threads.close()
    }

    private companion object {
        const val WAIT_SECONDS = 20L
    }
}

/** The files in [root] as Android's own file provider serves them, by name. */
internal class FolderDocumentsProvider : DocumentsProvider() {
    var root: File? = null

    /** What it lists as the size and name of every file, instead of the real ones. */
    var listedSize: Long? = null
    var listedName: String? = null
    var beforeOpening: () -> Unit = {}
    var beforeDeleting: () -> Unit = {}

    override fun onCreate(): Boolean = true

    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor {
        val file = fileOf(documentId)
        return MatrixCursor(arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_SIZE, Document.COLUMN_DISPLAY_NAME))
            .apply { addRow(arrayOf<Any>(documentId, listedSize ?: file.length(), listedName ?: file.name)) }
    }

    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
        beforeOpening()
        return ParcelFileDescriptor.open(fileOf(documentId), ParcelFileDescriptor.parseMode(mode))
    }

    override fun deleteDocument(documentId: String) {
        beforeDeleting()
        if (!fileOf(documentId).delete()) throw FileNotFoundException(documentId)
    }

    override fun queryRoots(projection: Array<out String>?): Cursor = MatrixCursor(emptyArray())

    override fun queryChildDocuments(
        parentDocumentId: String,
        projection: Array<out String>?,
        sortOrder: String?
    ): Cursor = MatrixCursor(emptyArray())

    private fun fileOf(documentId: String): File =
        File(root, documentId).takeIf(File::exists) ?: throw FileNotFoundException(documentId)
}
