package app.openhikes.core.data

import android.content.Context
import android.provider.DocumentsContract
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
 * Injectable seam streaming a library backup to and from a document the hiker picked in the
 * system file picker. Every call runs on the I/O dispatcher and throws [IOException] on failure.
 */
interface LibraryArchiveFileIo {
    /** Opens [uriString] for writing from the start and hands the stream to [block]. */
    suspend fun <T> write(uriString: String, block: suspend (OutputStream) -> T): T

    /** Opens [uriString] for reading and hands the stream to [block]. */
    suspend fun <T> read(uriString: String, block: suspend (InputStream) -> T): T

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
