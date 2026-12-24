package app.openhikes.core.data

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.core.net.toUri
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.OutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/**
 * Writes a document picked with CreateDocument, replacing its contents on a successful open. The one
 * place that opens, closes, and deletes such a document: an export goes through [write], and a
 * library backup, which decides on its own what to clean up, through [replace].
 */
internal class ExportDocumentWriter(private val context: Context, private val ioDispatcher: CoroutineDispatcher) {
    suspend fun write(uriString: String, writer: (OutputStream) -> Unit): Result<Unit> = withContext(ioDispatcher) {
        val uri = uriString.toUri()
        var opened = false
        var complete = false
        try {
            replace(uriString) { output ->
                opened = true
                writer(output)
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

    /**
     * Opens the document, hands it to [block], and closes it once [block] is done, whether or not
     * that closed its stream. A provider that fails throws an [IOException]; what [block] throws of
     * its own comes through as it is. Nothing is deleted.
     *
     * A provider may implement plain "w" without truncating the old contents, so that mode is tried
     * only when [orWithoutTruncating] allows it, after the provider refused the other.
     */
    suspend fun <T> replace(
        uriString: String,
        orWithoutTruncating: Boolean = false,
        block: suspend (OutputStream) -> T
    ): T = withContext(ioDispatcher) {
        val uri = uriString.toUri()
        val document = try {
            open(uri, "wt")
        } catch (refused: IOException) {
            if (orWithoutTruncating) open(uri, "w") else throw refused
        }
        Closeable { askProvider { document.close() } }.use {
            val output = ProviderOutputStream(document)
            val result = block(output)
            output.flush()
            result
        }
    }

    suspend fun delete(uriString: String) = withContext(ioDispatcher) { delete(uriString.toUri()) }

    suspend fun deleteIfEmpty(uriString: String) = withContext(ioDispatcher) {
        deleteEmptyDocument(uriString.toUri())
    }

    private fun open(uri: Uri, mode: String): OutputStream =
        askProvider { context.contentResolver.openOutputStream(uri, mode) }
            ?: throw IOException("Unable to open the document for writing")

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
