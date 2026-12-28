package app.openhikes.core.data

import android.Manifest
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsProvider
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.Executor
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import org.robolectric.Robolectric

/** Another app's documents provider with one document, asked through the real `ContentResolver`. */
internal class TestDocumentsProvider : DocumentsProvider() {
    /** The name and size it lists, in columns of its own choice; with `null` it lists no document. */
    var listed: Pair<String?, Long?>? = null

    /** What the document holds. Without one it cannot be opened. */
    var document: File? = null

    /** Some providers write from offset zero without dropping the rest of the file in plain "w". */
    var keepsTailOnPlainWrite = false

    /** Each call as it comes in: `query`, `delete`, or the mode the document is opened in. */
    val calls = mutableListOf<String>()

    /** Fails a call by throwing. Android hands the app that asked the runtime exceptions of a provider too. */
    var onCall: (call: String) -> Unit = {}

    override fun onCreate(): Boolean = true

    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor {
        receive("query")
        return MatrixCursor(arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_SIZE, Document.COLUMN_DISPLAY_NAME))
            .apply { listed?.let { (name, size) -> addRow(arrayOf<Any?>(documentId, size, name)) } }
    }

    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
        receive(mode)
        val file = document?.takeIf(File::exists) ?: throw FileNotFoundException(documentId)
        val flags = if (keepsTailOnPlainWrite && mode == "w") {
            ParcelFileDescriptor.MODE_WRITE_ONLY
        } else {
            ParcelFileDescriptor.parseMode(mode)
        }
        return ParcelFileDescriptor.open(file, flags)
    }

    override fun deleteDocument(documentId: String) {
        receive("delete")
        document?.delete()
    }

    override fun queryRoots(projection: Array<out String>?): Cursor = MatrixCursor(emptyArray())

    override fun queryChildDocuments(
        parentDocumentId: String,
        projection: Array<out String>?,
        sortOrder: String?
    ): Cursor = MatrixCursor(emptyArray())

    private fun receive(call: String) {
        calls += call
        onCall(call)
    }

    companion object {
        private const val AUTHORITY = "com.example.files.documents"
        val URI: String = DocumentsContract.buildDocumentUri(AUTHORITY, "msf:7").toString()

        /** What providers throw for a document that is gone, a mode they do not support, or access withdrawn. */
        fun failures(): List<RuntimeException> = listOf(
            IllegalArgumentException("No such document"),
            IllegalStateException("Not signed in"),
            UnsupportedOperationException("Unsupported mode"),
            SecurityException("Access withdrawn")
        )

        fun install(): TestDocumentsProvider =
            Robolectric.buildContentProvider(TestDocumentsProvider::class.java).create(
                ProviderInfo().apply {
                    authority = AUTHORITY
                    exported = true
                    grantUriPermissions = true
                    readPermission = Manifest.permission.MANAGE_DOCUMENTS
                    writePermission = Manifest.permission.MANAGE_DOCUMENTS
                }
            ).get()
    }
}

/**
 * Stores and closes a document for [ExportDocumentWriter] at the moment its time runs out: too late to
 * count, and before the writer goes on to clean up.
 */
internal fun TestScope.justTooLate() = Executor { task ->
    launch {
        delay(ExportDocumentWriter.SYNC_LIMIT)
        task.run()
    }
}
