package app.openhikes.core.data

import android.content.Context
import android.provider.DocumentsContract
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
 * system file picker. Every call runs on the I/O dispatcher and throws [IOException] on failure.
 */
interface LibraryArchiveFileIo {
    /** Opens [uriString] for writing from the start and hands the stream to [block]. */
    suspend fun <T> write(uriString: String, block: suspend (OutputStream) -> T): T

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
     * still has its old contents and is kept.
     */
    suspend fun deleteIfEmpty(uriString: String)
}

internal class AndroidLibraryArchiveFileIo @Inject constructor(
    @ApplicationContext private val context: Context,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) : LibraryArchiveFileIo {
    override suspend fun <T> write(uriString: String, block: suspend (OutputStream) -> T): T =
        withContext(ioDispatcher) {
            val uri = uriString.toUri()
            val resolver = context.contentResolver
            val stream = runCatching { resolver.openOutputStream(uri, "wt") }.getOrNull()
                ?: resolver.openOutputStream(uri, "w")
                ?: throw IOException("Unable to open the backup for writing")
            stream.use { output -> block(output).also { output.flush() } }
        }

    override suspend fun <T> read(uriString: String, block: suspend (InputStream) -> T): T = withContext(ioDispatcher) {
        val stream = context.contentResolver.openInputStream(uriString.toUri())
            ?: throw IOException("Unable to open the backup for reading")
        stream.buffered().use { input -> block(input) }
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

    override suspend fun delete(uriString: String) {
        withContext(ioDispatcher) {
            runCatching { DocumentsContract.deleteDocument(context.contentResolver, uriString.toUri()) }
        }
    }

    override suspend fun deleteIfEmpty(uriString: String) {
        withContext(ioDispatcher) {
            val uri = uriString.toUri()
            val isEmpty = runCatching {
                context.contentResolver.openInputStream(uri)?.use { it.read() < 0 }
            }.getOrNull() == true
            if (isEmpty) runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) }
        }
    }
}
