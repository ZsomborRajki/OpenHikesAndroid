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
import app.openhikes.core.common.backup.LibraryArchiveManifest
import app.openhikes.core.common.backup.LibraryArchiveWriter
import app.openhikes.core.data.PickedArchiveDocument.Contents
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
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
    fun tellsAnEmptyDocumentFromABackupAndFromAnyOtherFile() = runTest {
        val fileIo = fileIo()
        val whole = backup()

        assertThat(fileIo.describe(document("New.zip", ByteArray(0))))
            .isEqualTo(PickedArchiveDocument("New.zip", Contents.Nothing))
        assertThat(fileIo.describe(document("Old.zip", ByteArray(3))))
            .isEqualTo(PickedArchiveDocument("Old.zip", Contents.Bytes(null)))
        provider.listedName = "Shown.zip"
        assertThat(fileIo.describe(uriOf("Old.zip")).name).isEqualTo("Shown.zip")
        provider.listedName = null
        for (bytes in listOf(whole, whole.copyOf(whole.size - 40))) {
            assertThat(fileIo.describe(document("Mine.zip", bytes)))
                .isEqualTo(PickedArchiveDocument("Mine.zip", Contents.Bytes(MANIFEST.createdAtEpochMillis)))
        }
    }

    @Test
    fun saysThatItDoesNotKnowWhatADocumentHoldsWhenItIsNotShown() = runTest {
        val fileIo = fileIo()

        assertThat(fileIo.describe(uriOf("Gone.zip"))).isEqualTo(PickedArchiveDocument("Gone.zip", Contents.Unknown))
        provider.listedSize = 900L
        assertThat(fileIo.describe(document("InTheCloud.zip", ByteArray(0))).contents).isEqualTo(Contents.Unknown)
    }

    @Test
    fun givesUpOnAProviderThatNeverAnswers() = runBlocking {
        val threads = Executors.newFixedThreadPool(2).asCoroutineDispatcher()
        val testIsOver = CountDownLatch(1)
        val app = CoroutineScope(SupervisorJob())
        val fileIo = AndroidLibraryArchiveFileIo(context, app, threads).apply { answerLimit = 50.milliseconds }
        val uri = document("Slow.zip", ByteArray(3))
        provider.beforeOpening = { testIsOver.await(WAIT_SECONDS, TimeUnit.SECONDS) }
        try {
            val described = withTimeout((WAIT_SECONDS / 2).seconds) { fileIo.describe(uri) }
            assertThat(described).isEqualTo(PickedArchiveDocument("Slow.zip", Contents.Unknown))
        } finally {
            testIsOver.countDown()
            app.cancel()
            threads.close()
        }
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

    private fun TestScope.fileIo() =
        AndroidLibraryArchiveFileIo(context, backgroundScope, StandardTestDispatcher(testScheduler))

    private fun document(name: String, bytes: ByteArray): String {
        provider.root = folder.root
        File(folder.root, name).writeBytes(bytes)
        return uriOf(name)
    }

    private fun uriOf(name: String): String = DocumentsContract.buildDocumentUri(AUTHORITY, name).toString()

    private fun backup(): ByteArray {
        val out = ByteArrayOutputStream()
        LibraryArchiveWriter(out).use { writer ->
            writer.writeManifest(MANIFEST)
            writer.writeCompletion()
        }
        return out.toByteArray()
    }

    private companion object {
        const val WAIT_SECONDS = 20L
        const val AUTHORITY = "com.example.files.documents"
        val MANIFEST = LibraryArchiveManifest(createdAtEpochMillis = 1_780_000_000_000L, hikeCount = 0)
    }
}

/** The files in [root] as Android's own file provider serves them, by name. */
internal class FolderDocumentsProvider : DocumentsProvider() {
    var root: File? = null

    /** What it lists as the size and name of every file, instead of the real ones. */
    var listedSize: Long? = null
    var listedName: String? = null
    var beforeOpening: () -> Unit = {}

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
