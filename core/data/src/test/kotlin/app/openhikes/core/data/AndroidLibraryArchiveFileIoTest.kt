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
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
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
    fun tellsTheDocumentThePickerJustMadeFromAnOlderFile() = runTest {
        val fileIo = fileIo()
        assertThat(
            fileIo.describe(document("New.zip", ByteArray(0)))
        ).isEqualTo(PickedArchiveDocument("New.zip", false))
        assertThat(fileIo.describe(document("Old.zip", ByteArray(3)))).isEqualTo(PickedArchiveDocument("Old.zip", true))
        // Nobody can say what a document that cannot be read holds, so it is treated with care.
        assertThat(fileIo.describe(uriOf("Gone.zip")).holdsContents).isTrue()
    }

    @Test
    fun givesTheManifestOfAWholeBackupOnlyAndSaysWhenItCannotRead() = runTest {
        val fileIo = fileIo()
        val whole = backup()

        assertThat(fileIo.wholeBackup(document("Whole.zip", whole)).getOrThrow()).isEqualTo(MANIFEST)
        assertThat(fileIo.wholeBackup(document("Cut.zip", whole.copyOf(whole.size / 2))).getOrThrow()).isNull()
        assertThat(fileIo.wholeBackup(uriOf("Gone.zip")).isFailure).isTrue()
    }

    @Test
    fun saysWhetherADocumentWasRemoved() = runTest {
        val fileIo = fileIo()
        val old = document("Old.zip", ByteArray(3))

        assertThat(fileIo.deleteIfEmpty(old)).isFalse()
        assertThat(File(folder.root, "Old.zip").exists()).isTrue()
        assertThat(fileIo.delete(old)).isTrue()
        assertThat(folder.root.list()).isEmpty()
        assertThat(fileIo.delete(old)).isFalse()
        assertThat(fileIo.deleteIfEmpty(document("New.zip", ByteArray(0)))).isTrue()
        assertThat(folder.root.list()).isEmpty()
    }

    @Test
    fun keepsAccessAcrossLaunchesOnlyUntilItIsReleased() = runTest {
        val fileIo = fileIo()
        val uri = document("New.zip", ByteArray(0))

        fileIo.keepAccess(uri)
        val kept = context.contentResolver.persistedUriPermissions.single()
        assertThat(kept.uri).isEqualTo(Uri.parse(uri))
        assertThat(kept.isReadPermission && kept.isWritePermission).isTrue()

        fileIo.releaseAccess(uri)
        assertThat(context.contentResolver.persistedUriPermissions).isEmpty()
    }

    private fun TestScope.fileIo() = AndroidLibraryArchiveFileIo(context, StandardTestDispatcher(testScheduler))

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
        const val AUTHORITY = "com.example.files.documents"
        val MANIFEST = LibraryArchiveManifest(createdAtEpochMillis = 1_780_000_000_000L, hikeCount = 0)
    }
}

/** The files in [root] as Android's own file provider serves them, by name. */
internal class FolderDocumentsProvider : DocumentsProvider() {
    var root: File? = null

    override fun onCreate(): Boolean = true

    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor {
        val file = fileOf(documentId)
        return MatrixCursor(arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_SIZE, Document.COLUMN_DISPLAY_NAME))
            .apply { addRow(arrayOf<Any>(documentId, file.length(), file.name)) }
    }

    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor =
        ParcelFileDescriptor.open(fileOf(documentId), ParcelFileDescriptor.parseMode(mode))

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
