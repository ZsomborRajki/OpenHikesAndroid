package app.openhikes.core.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.core.net.toUri
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.backup.LibraryArchiveManifest
import app.openhikes.core.common.backup.LibraryArchiveReader
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/** A picked document's [name], and whether it [holdsContents]: an older file the hiker chose to replace. */
data class PickedArchiveDocument(val name: String, val holdsContents: Boolean)

/**
 * Injectable seam streaming a library backup to and from a document the hiker picked in the
 * system file picker. Every call runs on the I/O dispatcher. [write] and [read] throw [IOException]
 * on failure; the others are best effort and never throw.
 */
interface LibraryArchiveFileIo {
    /** Opens [uriString] for writing from the start and hands the stream to [block]. */
    suspend fun <T> write(uriString: String, block: suspend (OutputStream) -> T): T

    /** Opens [uriString] for reading and hands the stream to [block]. */
    suspend fun <T> read(uriString: String, block: suspend (InputStream) -> T): T

    /** What the document at [uriString] is called and holds; one that cannot be read counts as holding something. */
    suspend fun describe(uriString: String): PickedArchiveDocument

    /**
     * The manifest of the backup at [uriString], or `null` when what it holds is not a backup
     * written to its end; a failure when it cannot be read, which says nothing about what it holds.
     */
    suspend fun wholeBackup(uriString: String): Result<LibraryArchiveManifest?>

    /** Keeps access to [uriString] until [releaseAccess], even across launches, if its provider allows that. */
    suspend fun keepAccess(uriString: String)

    suspend fun releaseAccess(uriString: String)

    /** Removes the document at [uriString], used to drop a backup that failed half-way; whether it did. */
    suspend fun delete(uriString: String): Boolean

    /**
     * Removes the document at [uriString] only while it holds no bytes: the empty file the save
     * picker created for a backup refused before writing began. A file the hiker chose to replace
     * still has its old contents and is kept. Answers whether it was removed.
     */
    suspend fun deleteIfEmpty(uriString: String): Boolean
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
        val uri = uriString.toUri()
        var name: String? = null
        var size = 0L
        runCatching {
            val columns = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
            context.contentResolver.query(uri, columns, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    name = cursor.getString(cursor.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME))
                    size = cursor.getLong(cursor.getColumnIndexOrThrow(OpenableColumns.SIZE))
                }
            }
        }
        PickedArchiveDocument(
            name = name ?: uri.lastPathSegment ?: uriString,
            // A provider may not know the size, and answers nothing or zero.
            holdsContents = size > 0L || !isEmpty(uri)
        )
    }

    override suspend fun wholeBackup(uriString: String): Result<LibraryArchiveManifest?> = withContext(ioDispatcher) {
        runCatching {
            val stream = context.contentResolver.openInputStream(uriString.toUri())
                ?: throw IOException("Unable to open the backup for reading")
            stream.buffered().use(LibraryArchiveReader::readWholeManifest)
        }
    }

    override suspend fun keepAccess(uriString: String) {
        withContext(ioDispatcher) {
            runCatching { context.contentResolver.takePersistableUriPermission(uriString.toUri(), READ_AND_WRITE) }
        }
    }

    override suspend fun releaseAccess(uriString: String) {
        withContext(ioDispatcher) {
            runCatching { context.contentResolver.releasePersistableUriPermission(uriString.toUri(), READ_AND_WRITE) }
        }
    }

    override suspend fun delete(uriString: String): Boolean = withContext(ioDispatcher) { delete(uriString.toUri()) }

    override suspend fun deleteIfEmpty(uriString: String): Boolean = withContext(ioDispatcher) {
        val uri = uriString.toUri()
        isEmpty(uri) && delete(uri)
    }

    private fun isEmpty(uri: Uri): Boolean = runCatching {
        context.contentResolver.openInputStream(uri)?.use { it.read() < 0 }
    }.getOrNull() == true

    private fun delete(uri: Uri): Boolean =
        runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) }.getOrDefault(false)

    private companion object {
        const val READ_AND_WRITE = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    }
}
