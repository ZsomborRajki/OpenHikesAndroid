package app.openhikes.core.data

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import androidx.core.net.toUri
import java.io.Closeable
import java.io.File
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Writes a document picked with CreateDocument, replacing its contents on a successful open. The one
 * place that opens, closes, and deletes such a document: an export goes through [write], and a
 * library backup, which decides on its own what to clean up, through [replace].
 */
internal class ExportDocumentWriter(
    private val context: Context,
    private val ioDispatcher: CoroutineDispatcher,
    private val syncLimit: Duration = SYNC_LIMIT,
    private val fsync: (FileDescriptor) -> Unit = Os::fsync
) {
    /** Documents whose provider has not come back yet from storing them. */
    private val beingStored: MutableSet<Uri> = ConcurrentHashMap.newKeySet()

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
     * Opens the document, hands it to [block], and stores and closes it once [block] is done, whether
     * or not that closed its stream. A provider that fails throws an [IOException]; what [block]
     * throws of its own comes through as it is. Nothing is deleted.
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
        val result = try {
            val output = ProviderOutputStream(document)
            block(output).also { output.flush() }
        } catch (@Suppress("TooGenericExceptionCaught") failure: Throwable) {
            closing(document).use { throw failure }
        }
        storeAndClose(uri, document)
        result
    }

    /**
     * Waits until what was written to [document] is stored, as far as its provider lets the app find
     * out, and closes it. Android takes what is written to a file before it has found room for it, and
     * tells only an app that asks for a sync that there was none.
     *
     * A provider may never answer, and nothing ends a thread that waits for it. So the sync has one
     * of its own, which also closes the document, since closing waits for a sync under way. After
     * [syncLimit] the document counts as failed, and that thread is left to come back on its own.
     * Whoever cancels waits too, as for a write: the document is closed before it is deleted.
     */
    private suspend fun storeAndClose(uri: Uri, document: OutputStream): Unit = withContext(NonCancellable) {
        beingStored += uri
        withTimeoutOrNull(syncLimit) {
            suspendCancellableCoroutine<Unit> { waiting ->
                ioDispatcher.asExecutor().execute {
                    val stored = runCatching { closing(document).use { sync(document) } }
                    beingStored -= uri
                    waiting.resumeWith(stored)
                }
            }
        } ?: throw IOException("The provider does not say whether the document is stored")
    }

    private fun closing(document: OutputStream) = Closeable { askProvider { document.close() } }

    /** `Os.fsync` and not `FileDescriptor.sync`, whose exception does not say what went wrong. */
    private fun sync(document: OutputStream) {
        // On a device the resolver always wraps a descriptor.
        val descriptor = (document as? FileOutputStream)?.fd ?: return
        try {
            fsync(descriptor)
        } catch (failure: ErrnoException) {
            if (failure.errno !in CANNOT_BE_SYNCED) throw IOException(failure)
        }
    }

    /**
     * Deletes the document, best effort. One whose provider is still storing it is left alone: it may
     * be whole, the deletion could wait for that provider without end, and one that went through much
     * later could take what has been saved there since.
     */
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
        if (uri in beingStored) return
        if (uri.scheme == "file") {
            runCatching { uri.path?.let { File(it).delete() } }
        } else {
            val resolver = context.contentResolver
            val deleted = runCatching { DocumentsContract.deleteDocument(resolver, uri) }.getOrDefault(false)
            if (!deleted) runCatching { resolver.delete(uri, null, null) }
        }
    }

    private companion object {
        /** Long, as a provider may send the whole document to another device when asked to store it. */
        val SYNC_LIMIT = 10.minutes

        /**
         * What a sync fails with when the document cannot be synced at all, which says nothing against
         * what was written:
         * - `EINVAL`: Linux for a pipe or a socket, and Android for a provider that serves the file
         *   itself (`ProxyFileDescriptorCallback`) and does not handle syncs.
         * - `ENOTSUP`: such a provider, or a file system, that says it does not support them.
         *
         * Every other error means that the document may not be stored. `ENOSPC`, `EDQUOT`, and `EIO`
         * say so. Two are easily taken for the kind above:
         * - `EROFS`: this document has taken writes, so its file system failed since and allows no more.
         * - `EBADF`: Android's answer for a provider that serves the file itself and failed with
         *   anything but an errno, as with an `IOException` for an upload that broke off.
         */
        val CANNOT_BE_SYNCED = setOf(OsConstants.EINVAL, OsConstants.ENOTSUP)
    }
}
