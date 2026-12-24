package app.openhikes.core.data

import android.Manifest
import android.content.Context
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsProvider
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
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
    fun tellsAnEmptyDocumentFromOneThatHoldsSomething() = runTest {
        val empty = document("New.zip", ByteArray(0))
        val older = document("Old.zip", ByteArray(3))

        assertThat(fileIo().describe(empty)).isEqualTo(PickedArchiveDocument("New.zip", holdsSomething = false))
        for (listedSize in listOf(null, 0L)) {
            provider.listedSize = listedSize
            assertThat(fileIo().describe(older)).isEqualTo(PickedArchiveDocument("Old.zip", holdsSomething = true))
        }
        provider.listedName = "Shown.zip"
        assertThat(fileIo().describe(older).name).isEqualTo("Shown.zip")
    }

    /** A cloud provider may fetch the whole older backup only to open it. */
    @Test
    fun doesNotOpenADocumentListedAsHoldingSomething() = runTest {
        val inTheCloud = document("InTheCloud.zip", ByteArray(0))
        provider.listedSize = 900L
        provider.beforeOpening = { error("Opened") }

        assertThat(fileIo().describe(inTheCloud).holdsSomething).isTrue()
    }

    @Test
    fun saysThatItDoesNotKnowWhatADocumentHoldsOrIsCalledWhenItIsNotShown() = runTest {
        assertThat(fileIo().describe(uriOf("Gone.zip")))
            .isEqualTo(PickedArchiveDocument(name = null, holdsSomething = null))
    }

    private fun TestScope.fileIo() = AndroidLibraryArchiveFileIo(context, StandardTestDispatcher(testScheduler))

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

    override fun queryRoots(projection: Array<out String>?): Cursor = MatrixCursor(emptyArray())

    override fun queryChildDocuments(
        parentDocumentId: String,
        projection: Array<out String>?,
        sortOrder: String?
    ): Cursor = MatrixCursor(emptyArray())

    private fun fileOf(documentId: String): File =
        File(root, documentId).takeIf(File::exists) ?: throw FileNotFoundException(documentId)
}
