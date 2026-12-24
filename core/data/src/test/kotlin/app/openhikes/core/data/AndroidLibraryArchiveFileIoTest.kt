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
import java.io.FileNotFoundException
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

/** What a documents provider lists, through the real `ContentResolver`. */
@RunWith(RobolectricTestRunner::class)
class AndroidLibraryArchiveFileIoTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val provider = Robolectric.buildContentProvider(ListingDocumentsProvider::class.java).create(
        ProviderInfo().apply {
            authority = AUTHORITY
            exported = true
            grantUriPermissions = true
            readPermission = Manifest.permission.MANAGE_DOCUMENTS
            writePermission = Manifest.permission.MANAGE_DOCUMENTS
        }
    ).get()

    /** A cloud provider may fetch the whole older backup only to open it, or never answer. */
    @Test
    fun tellsFromTheListingAloneWhetherADocumentHoldsSomething() = runTest {
        for ((listedSize, holdsSomething) in listOf(900L to true, 0L to false, null to null, -1L to null)) {
            provider.listed = "My Hikes.zip" to listedSize

            assertThat(describe()).isEqualTo(PickedArchiveDocument("My Hikes.zip", holdsSomething))
        }
        assertThat(provider.opened).isEmpty()
    }

    @Test
    fun saysThatItDoesNotKnowWhatADocumentHoldsOrIsCalledWhenItIsNotListed() = runTest {
        provider.listed = null
        assertThat(describe()).isEqualTo(PickedArchiveDocument(name = null, holdsSomething = null))

        provider.listed = null to 900L
        assertThat(describe()).isEqualTo(PickedArchiveDocument(name = null, holdsSomething = true))
        assertThat(provider.opened).isEmpty()
    }

    private suspend fun TestScope.describe(): PickedArchiveDocument =
        AndroidLibraryArchiveFileIo(context, StandardTestDispatcher(testScheduler))
            .describe(DocumentsContract.buildDocumentUri(AUTHORITY, "msf:7").toString())

    private companion object {
        const val AUTHORITY = "com.example.files.documents"
    }
}

/** Has one document, listed under a name and with a size, in columns of its own choice. */
internal class ListingDocumentsProvider : DocumentsProvider() {
    var listed: Pair<String?, Long?>? = null
    val opened = mutableListOf<String>()

    override fun onCreate(): Boolean = true

    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor =
        MatrixCursor(arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_SIZE, Document.COLUMN_DISPLAY_NAME))
            .apply { listed?.let { (name, size) -> addRow(arrayOf<Any?>(documentId, size, name)) } }

    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
        opened += documentId
        throw FileNotFoundException(documentId)
    }

    override fun queryRoots(projection: Array<out String>?): Cursor = MatrixCursor(emptyArray())

    override fun queryChildDocuments(
        parentDocumentId: String,
        projection: Array<out String>?,
        sortOrder: String?
    ): Cursor = MatrixCursor(emptyArray())
}
