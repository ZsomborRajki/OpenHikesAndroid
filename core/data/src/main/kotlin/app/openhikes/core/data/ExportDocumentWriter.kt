package app.openhikes.core.data

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.core.net.toUri
import java.io.File
import java.io.IOException
import java.io.OutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/** Writes a document picked with CreateDocument, replacing its contents on a successful open. */
internal class ExportDocumentWriter(private val context: Context, private val ioDispatcher: CoroutineDispatcher) {
    suspend fun write(uriString: String, writer: (OutputStream) -> Unit): Result<Unit> = withContext(ioDispatcher) {
        val uri = uriString.toUri()
        var opened = false
        var complete = false
        try {
            // A provider may implement plain "w" without truncating the old contents.
            val stream = context.contentResolver.openOutputStream(uri, "wt")
                ?: throw IOException("Unable to open the export for writing")
            opened = true
            stream.use { output ->
                writer(output)
                output.flush()
            }
            complete = true
            Result.success(Unit)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: IOException) {
            Result.failure(error)
        } catch (error: IllegalStateException) {
            Result.failure(error)
        } catch (error: SecurityException) {
            Result.failure(error)
        } catch (error: IllegalArgumentException) {
            Result.failure(error)
        } catch (error: UnsupportedOperationException) {
            Result.failure(error)
        } finally {
            if (!complete) {
                if (opened) delete(uri) else deleteEmptyDocument(uri)
            }
        }
    }

    suspend fun deleteIfEmpty(uriString: String) = withContext(ioDispatcher) {
        deleteEmptyDocument(uriString.toUri())
    }

    private fun deleteEmptyDocument(uri: Uri) {
        val empty = runCatching {
            context.contentResolver.openInputStream(uri)?.use { it.read() == -1 }
        }.getOrNull() == true
        if (empty) delete(uri)
    }

    private fun delete(uri: Uri) {
        if (uri.scheme == "file") {
            runCatching { uri.path?.let { File(it).delete() } }
        } else {
            val resolver = context.contentResolver
            val deleted = runCatching { DocumentsContract.deleteDocument(resolver, uri) }.getOrDefault(false)
            if (!deleted) runCatching { resolver.delete(uri, null, null) }
        }
    }
}
