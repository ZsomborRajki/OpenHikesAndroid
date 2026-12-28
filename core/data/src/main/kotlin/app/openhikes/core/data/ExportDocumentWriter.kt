package app.openhikes.core.data

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import androidx.core.net.toUri
import app.openhikes.core.common.IoDispatcher
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.Closeable
import java.io.File
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * A document that a write still holds open: this one, whose provider has not said in time that it is
 * stored, or an earlier one. It may be whole, or come to be, so whoever is told this leaves it alone
 * and deletes nothing, even if that write has ended since.
 */
internal class DocumentStillOpenException(message: String) : IOException(message)

/** The provider may have replaced the document before or during a write. Leave it untouched. */
internal class UnverifiedDocumentException(cause: IOException) : IOException(cause)

/**
 * Writes a document picked with CreateDocument, replacing its contents on a successful open. The one
 * place that opens, closes, and deletes such a document: an export goes through [write], and a
 * library backup, which decides on its own what to clean up, through [replace].
 *
 * One for the whole app, so that no two writes hold the same document open: many providers store a
 * document once it is closed, and the older of the two could replace the newer.
 */
@Singleton
internal class ExportDocumentWriter(
    private val context: Context,
    private val ioDispatcher: CoroutineDispatcher,
    private val storing: Executor = ioDispatcher.asExecutor(),
    private val fsync: (FileDescriptor) -> Unit = Os::fsync
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        @IoDispatcher ioDispatcher: CoroutineDispatcher
    ) : this(context, ioDispatcher, storing = ioDispatcher.asExecutor())

    /** Each document from just before it is opened until it is closed, however late that is. */
    private val held: MutableSet<Uri> = ConcurrentHashMap.newKeySet()

    suspend fun write(uriString: String, writer: (OutputStream) -> Unit): Result<Unit> = withContext(ioDispatcher) {
        val uri = uriString.toUri()
        var opened = false
        var isKept = false
        try {
            replace(uriString) { output ->
                opened = true
                writer(output)
            }
            isKept = true
            Result.success(Unit)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (stillOpen: DocumentStillOpenException) {
            isKept = true
            Result.failure(stillOpen)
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
            if (!isKept) {
                if (opened) delete(uri) else deleteEmptyDocument(uri)
            }
        }
    }

    /**
     * Opens the document, hands it to [block], and stores and closes it once [block] is done, whether
     * or not that closed its stream. A provider that fails throws an [IOException]; what [block]
     * throws of its own comes through as it is, and the document is closed without storing it. Nothing
     * is deleted. Throws [DocumentStillOpenException] before it asks the provider for anything while an
     * earlier write holds the document, and once this one's provider takes too long.
     *
     * A provider may implement plain "w" without truncating the old contents, so that mode is tried
     * only for a backup whose provider reported zero bytes ([documentListedEmpty]). The listing
     * and even the read before opening may be stale. Require a seekable, empty output descriptor
     * before handing it to the writer, then check its exact length after sync. Otherwise an older
     * ZIP directory and its hikes could survive a shorter write.
     */
    suspend fun <T> replace(
        uriString: String,
        documentListedEmpty: Boolean = false,
        onCleanupAllowed: (Boolean) -> Unit = {},
        block: suspend (OutputStream) -> T
    ): T = withContext(ioDispatcher) {
        val uri = uriString.toUri()
        if (!held.add(uri)) throw DocumentStillOpenException("An earlier write still holds the document")
        val output = try {
            // A listing and a read may both come from a stale empty view. If the provider refuses
            // to open the destination we have no evidence that the file at the URI is ours.
            onCleanupAllowed(false)
            openToReplace(uri, documentListedEmpty)
        } catch (@Suppress("TooGenericExceptionCaught") failure: Throwable) {
            held -= uri
            throw failure
        }
        var started = false
        val result = try {
            output.checkLength()
            if (!output.verifyContents) onCleanupAllowed(true)
            started = true
            block(output).also { output.flush() }
        } catch (@Suppress("TooGenericExceptionCaught") failure: Throwable) {
            if (started && output.verifyContents) {
                // Keep the original error, including cancellation, if checking the partial file fails.
                runCatching { finish(uri, output, shouldSync = false) }
                    .onSuccess { onCleanupAllowed(true) }
                    .onFailure { failure.addSuppressed(it) }
                throw failure
            }
            releasing(uri).use { closing(output).use { throw failure } }
        }
        val synced = finish(uri, output, shouldSync = true)
        if (output.verifyContents && synced.isFailure) onCleanupAllowed(true)
        synced.getOrThrow()
        result
    }

    /**
     * Closes [output] and verifies plain writes at the URI. Only a completed write asks for a sync.
     * Returns the sync result only after verification, so a failed sync can still permit cleanup.
     * Android takes what is written to a file before it has found room for it, and tells only
     * an app that asks for a sync that there was none.
     *
     * A provider may never answer, and nothing ends a thread that waits for it. So the sync has one
     * of its own, which also closes the document, since closing waits for a sync under way. After
     * [SYNC_LIMIT] the document counts as failed, and that thread is left to come back on its own.
     * Whoever cancels waits too, as for a write: the document is closed before it is deleted.
     */
    private suspend fun finish(uri: Uri, output: ProviderOutputStream, shouldSync: Boolean): Result<Unit> =
        withContext(NonCancellable) {
            withTimeoutOrNull(SYNC_LIMIT) {
                suspendCancellableCoroutine<Result<Unit>> { waiting ->
                    storing.execute {
                        waiting.resumeWith(runCatching { store(uri, output, shouldSync) })
                    }
                }
            } ?: throw DocumentStillOpenException("The provider does not say whether the document is stored")
        }

    private fun store(uri: Uri, output: ProviderOutputStream, shouldSync: Boolean) = releasing(uri).use {
        val synced = closing(output).use {
            // Even if sync failed, a replacement must survive cleanup.
            val result = runCatching { if (shouldSync) sync(output.document) }
            output.checkLength()
            result
        }
        output.checkPublished { context.contentResolver.openInputStream(uri) }
        synced
    }

    private fun releasing(uri: Uri) = Closeable { held -= uri }

    private fun closing(output: ProviderOutputStream) = Closeable(output::closeDocument)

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

    /** Deletes the document, best effort. Never for one that failed with [DocumentStillOpenException]. */
    suspend fun delete(uriString: String) = withContext(ioDispatcher) { delete(uriString.toUri()) }

    /** Deletes the document if it holds nothing. One a write still holds may only look empty, and stays. */
    suspend fun deleteIfEmpty(uriString: String) = withContext(ioDispatcher) {
        deleteEmptyDocument(uriString.toUri())
    }

    private fun openToReplace(uri: Uri, documentListedEmpty: Boolean): ProviderOutputStream = try {
        ProviderOutputStream(open(uri, "wt"), verifyContents = false)
    } catch (refused: IOException) {
        if (!documentListedEmpty || !isEmptyDocument(uri)) throw refused
        ProviderOutputStream(open(uri, "w"), verifyContents = true)
    }

    private fun open(uri: Uri, mode: String): OutputStream =
        askProvider { context.contentResolver.openOutputStream(uri, mode) }
            ?: throw IOException("Unable to open the document for writing")

    private fun deleteEmptyDocument(uri: Uri) {
        if (uri !in held && runCatching { isEmptyDocument(uri) }.getOrDefault(false)) delete(uri)
    }

    private fun isEmptyDocument(uri: Uri): Boolean = askProvider {
        context.contentResolver.openInputStream(uri)?.use { it.read() == -1 } == true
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

    internal companion object {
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
        private val CANNOT_BE_SYNCED = setOf(OsConstants.EINVAL, OsConstants.ENOTSUP)
    }
}
