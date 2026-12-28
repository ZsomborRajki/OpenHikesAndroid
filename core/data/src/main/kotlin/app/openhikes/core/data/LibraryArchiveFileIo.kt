package app.openhikes.core.data

import android.content.Context
import android.provider.OpenableColumns
import androidx.core.database.getLongOrNull
import androidx.core.database.getStringOrNull
import androidx.core.net.toUri
import app.openhikes.core.common.IoDispatcher
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/**
 * What a provider says of a document the hiker picked: its [name], and whether it [holdsSomething].
 * Each is `null` when the provider does not say.
 */
data class PickedArchiveDocument(val name: String?, val holdsSomething: Boolean?)

/**
 * Injectable seam streaming a library backup to and from a document the hiker picked in the
 * system file picker. Every call runs on the I/O dispatcher. A document that cannot be opened, read,
 * written, stored, or closed throws an [IOException], whatever its provider threw; what a block throws
 * of its own comes through as it is.
 */
interface LibraryArchiveFileIo {
    /**
     * Opens [uriString] for writing from the start and hands the stream to [block]. Returns once what
     * was written is stored, as far as the provider lets the app find out; what a [block] that throws
     * has written is not stored first. A [DocumentStillOpenException] or [UnverifiedDocumentException]
     * means the document must not be deleted. Only a document [listedEmpty] by [describe] may be
     * opened without truncation. Opening disables cleanup through [onCleanupAllowed] until
     * the provider opens a truncating stream or a plain write verifies its own nonempty bytes at
     * the URI. This survives cancellation and a second failure while closing without replacing the
     * original exception.
     */
    suspend fun <T> write(
        uriString: String,
        listedEmpty: Boolean = false,
        onCleanupAllowed: (Boolean) -> Unit = {},
        block: suspend (OutputStream) -> T
    ): T

    /** Opens [uriString] for reading and hands the stream to [block]. */
    suspend fun <T> read(uriString: String, block: suspend (InputStream) -> T): T

    /**
     * Says what the provider lists of the document at [uriString]. It is never opened for that: a
     * cloud provider may download the whole of it first, or never answer.
     */
    suspend fun describe(uriString: String): PickedArchiveDocument

    /** Removes the document at [uriString], best effort; used to drop a backup that failed half-way. */
    suspend fun delete(uriString: String)

    /**
     * Removes the document at [uriString] only while it holds no bytes: the empty file the save
     * picker created for a backup refused before writing began. A file the hiker chose to replace
     * still has its old contents and is kept, as is one that an earlier write still holds open.
     */
    suspend fun deleteIfEmpty(uriString: String)
}

internal class AndroidLibraryArchiveFileIo @Inject constructor(
    @ApplicationContext private val context: Context,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    private val documents: ExportDocumentWriter
) : LibraryArchiveFileIo {
    override suspend fun <T> write(
        uriString: String,
        listedEmpty: Boolean,
        onCleanupAllowed: (Boolean) -> Unit,
        block: suspend (OutputStream) -> T
    ): T = documents.replace(uriString, listedEmpty, onCleanupAllowed, block)

    override suspend fun <T> read(uriString: String, block: suspend (InputStream) -> T): T = withContext(ioDispatcher) {
        val document = askProvider { context.contentResolver.openInputStream(uriString.toUri()) }
            ?: throw IOException("Unable to open the backup for reading")
        ProviderInputStream(document).buffered().use { input -> block(input) }
    }

    override suspend fun describe(uriString: String): PickedArchiveDocument = withContext(ioDispatcher) {
        val columns = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        runCatching {
            context.contentResolver.query(uriString.toUri(), columns, null, null)?.use { row ->
                // By name: a provider may list other columns than it was asked for.
                val name = row.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)
                val size = row.getColumnIndexOrThrow(OpenableColumns.SIZE)
                if (!row.moveToFirst()) return@use null
                PickedArchiveDocument(
                    name = row.getStringOrNull(name),
                    // Some list a size they do not know as -1.
                    holdsSomething = row.getLongOrNull(size)?.takeIf { it >= 0L }?.let { it > 0L }
                )
            }
        }.getOrNull() ?: PickedArchiveDocument(name = null, holdsSomething = null)
    }

    override suspend fun delete(uriString: String) = documents.delete(uriString)

    override suspend fun deleteIfEmpty(uriString: String) = documents.deleteIfEmpty(uriString)
}
