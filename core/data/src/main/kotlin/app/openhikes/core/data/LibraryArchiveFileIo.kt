package app.openhikes.core.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.core.net.toUri
import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.data.PickedArchiveDocument.Contents
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** A document the hiker picked: the [name] its provider shows, or `null` when it shows none, and its [contents]. */
data class PickedArchiveDocument(val name: String?, val contents: Contents) {
    enum class Contents {
        NOTHING,
        SOMETHING,

        /** Nobody can say: it is gone, access to it is, or its provider does not answer. */
        UNKNOWN
    }
}

/**
 * Injectable seam streaming a library backup to and from a document the hiker picked in the
 * system file picker. Every call runs on the I/O dispatcher. [write] and [read] throw [IOException]
 * on failure; the others are best effort, never throw, and give up on a provider that does not answer.
 */
interface LibraryArchiveFileIo {
    /** Opens [uriString] for writing from the start and hands the stream to [block]. */
    suspend fun <T> write(uriString: String, block: suspend (OutputStream) -> T): T

    /** Opens [uriString] for reading and hands the stream to [block]. */
    suspend fun <T> read(uriString: String, block: suspend (InputStream) -> T): T

    /**
     * Looks at the document at [uriString], reading no more than its first byte. With [bySize] not
     * even that when its provider lists it as holding something, which may be out of date but costs
     * no download.
     */
    suspend fun describe(uriString: String, bySize: Boolean): PickedArchiveDocument

    /** Keeps access to [uriString] until [releaseAccess], even across launches, if its provider allows that. */
    suspend fun keepAccess(uriString: String)

    /** Lets go of every document [keepAccess] was ever asked for. */
    suspend fun releaseAccess()

    /**
     * Removes the document at [uriString]; whether it is known to be gone. A provider that was given
     * up on may still remove it later, so until it has answered nothing is written there.
     */
    suspend fun delete(uriString: String): Boolean

    /**
     * Removes the document at [uriString] only while it holds no bytes: the empty file the save
     * picker created for a backup refused before writing began. A file the hiker chose to replace
     * still has its old contents and is kept.
     */
    suspend fun deleteIfEmpty(uriString: String) {
        if (describe(uriString, bySize = true).contents == Contents.NOTHING) delete(uriString)
    }
}

internal class AndroidLibraryArchiveFileIo @Inject constructor(
    @ApplicationContext private val context: Context,
    @ApplicationScope private val applicationScope: CoroutineScope,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) : LibraryArchiveFileIo {
    /** As in [AndroidGpxFileSource]: a provider that never answers keeps a thread of its own, not the app's. */
    private val providerCalls = ioDispatcher.limitedParallelism(MAX_PROVIDER_CALLS)

    /** Documents whose provider was asked to remove them and has not answered yet. */
    private val beingDeleted = ConcurrentHashMap.newKeySet<String>()

    override suspend fun <T> write(uriString: String, block: suspend (OutputStream) -> T): T =
        withContext(ioDispatcher) {
            if (uriString in beingDeleted) throw IOException("The document may still be deleted")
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

    override suspend fun describe(uriString: String, bySize: Boolean): PickedArchiveDocument {
        val uri = uriString.toUri()
        val (name, size) = answerOrNull { call -> queryNameAndSize(uri, call) } ?: (null to 0L)
        val contents = if (bySize && size > 0L) {
            Contents.SOMETHING
        } else {
            answerOrNull { call -> readContents(uri, size, call) } ?: Contents.UNKNOWN
        }
        return PickedArchiveDocument(name, contents)
    }

    override suspend fun delete(uriString: String): Boolean = answerOrNull {
        beingDeleted.add(uriString)
        val deleted = runCatching { DocumentsContract.deleteDocument(context.contentResolver, uriString.toUri()) }
        beingDeleted.remove(uriString)
        deleted.getOrThrow()
    } ?: false

    /**
     * What a provider answers to [question], or `null` when it fails or takes longer than
     * [ANSWER_LIMIT]. It is asked in the application's scope because a provider may take no notice
     * of being cancelled, and whoever asks here must not wait for it all the same.
     */
    private suspend fun <T> answerOrNull(question: (DocumentCall) -> T): T? {
        val answer = applicationScope.async(start = CoroutineStart.LAZY) {
            documentCall(calls = providerCalls, cleanup = ioDispatcher) { runCatching { question(it) } }.getOrNull()
        }
        return try {
            withTimeoutOrNull(ANSWER_LIMIT) { answer.await() }
        } finally {
            answer.cancel()
        }
    }

    private fun queryNameAndSize(uri: Uri, call: DocumentCall): Pair<String?, Long>? {
        val columns = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return context.contentResolver.query(uri, columns, null, call.signal)?.use { cursor ->
            if (cursor.moveToFirst()) {
                cursor.getString(cursor.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)) to
                    cursor.getLong(cursor.getColumnIndexOrThrow(OpenableColumns.SIZE))
            } else {
                null
            }
        }
    }

    private fun readContents(uri: Uri, size: Long, call: DocumentCall): Contents {
        val opened = context.contentResolver.openAssetFileDescriptor(uri, "r", call.signal)?.createInputStream()
            ?: return Contents.UNKNOWN
        return when {
            call.reading(opened) { it.read() } >= 0 -> Contents.SOMETHING
            // A provider that lists bytes and hands over none has not shown what it holds.
            size > 0L -> Contents.UNKNOWN
            else -> Contents.NOTHING
        }
    }

    override suspend fun keepAccess(uriString: String) {
        withContext(ioDispatcher) {
            runCatching { context.contentResolver.takePersistableUriPermission(uriString.toUri(), READ_AND_WRITE) }
        }
    }

    /** Backups are the only documents the app keeps access to, so whatever it still has is let go. */
    override suspend fun releaseAccess() {
        withContext(ioDispatcher) {
            val resolver = context.contentResolver
            for (uri in resolver.persistedUriPermissions.map { it.uri }) {
                runCatching { resolver.releasePersistableUriPermission(uri, READ_AND_WRITE) }
            }
        }
    }

    internal companion object {
        private const val READ_AND_WRITE =
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        private const val MAX_PROVIDER_CALLS = 64

        /** Long enough for a slow cloud to say what it holds, and short enough to wait for at a launch. */
        val ANSWER_LIMIT = 20.seconds
    }
}
