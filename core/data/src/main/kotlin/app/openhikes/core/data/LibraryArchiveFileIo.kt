package app.openhikes.core.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.core.net.toUri
import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.backup.LibraryArchiveReader
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import javax.inject.Inject
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** What a picked document is called, and what it holds right now. */
data class PickedArchiveDocument(val name: String, val contents: Contents) {
    sealed interface Contents {
        data object Nothing : Contents

        /** Bytes, beginning with the manifest of the backup made at [backupCreatedAtEpochMillis] unless `null`. */
        data class Bytes(val backupCreatedAtEpochMillis: Long?) : Contents

        /** Nobody can say: it is gone, access to it is, or its provider does not answer. */
        data object Unknown : Contents
    }
}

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

    /** Looks at the document at [uriString], reading no more of it than how it begins. */
    suspend fun describe(uriString: String): PickedArchiveDocument

    /** Keeps access to [uriString] until [releaseAccess], even across launches, if its provider allows that. */
    suspend fun keepAccess(uriString: String)

    /** Lets go of every document [keepAccess] was ever asked for. */
    suspend fun releaseAccess()

    /** Removes the document at [uriString]; whether it did. */
    suspend fun delete(uriString: String): Boolean

    /**
     * Removes the document at [uriString] only while it holds no bytes: the empty file the save
     * picker created for a backup refused before writing began. A file the hiker chose to replace
     * still has its old contents and is kept.
     */
    suspend fun deleteIfEmpty(uriString: String) {
        if (describe(uriString).contents == PickedArchiveDocument.Contents.Nothing) delete(uriString)
    }
}

internal class AndroidLibraryArchiveFileIo @Inject constructor(
    @ApplicationContext private val context: Context,
    @ApplicationScope private val applicationScope: CoroutineScope,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) : LibraryArchiveFileIo {
    /** As in [AndroidGpxFileSource]: a provider that never answers keeps a thread of its own, not the app's. */
    private val providerCalls = ioDispatcher.limitedParallelism(MAX_PROVIDER_CALLS)

    /** For each question [describe] asks, because a new backup may be waiting for the answer; tests lower it. */
    internal var answerLimit = 20.seconds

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

    override suspend fun describe(uriString: String): PickedArchiveDocument {
        val uri = uriString.toUri()
        val (name, size) = answerOrNull { call -> queryNameAndSize(uri, call) } ?: (null to 0L)
        val contents = answerOrNull { call -> readContents(uri, size, call) }
        return PickedArchiveDocument(
            name = name ?: uri.lastPathSegment?.substringAfterLast('/') ?: uriString,
            contents = contents ?: PickedArchiveDocument.Contents.Unknown
        )
    }

    /**
     * What [call] answers, or `null` when it fails or its provider takes too long. It is asked in
     * the application's scope because a provider may take no notice of being cancelled, and whoever
     * asks here must not wait for it all the same.
     */
    private suspend fun <T> answerOrNull(call: (DocumentCall) -> T): T? {
        val answer = applicationScope.async {
            documentCall(calls = providerCalls, cleanup = ioDispatcher) { runCatching { call(it) } }.getOrNull()
        }
        return try {
            withTimeoutOrNull(answerLimit) { answer.await() }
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

    private fun readContents(uri: Uri, size: Long, call: DocumentCall): PickedArchiveDocument.Contents {
        val opened = context.contentResolver.openAssetFileDescriptor(uri, "r", call.signal)?.createInputStream()
            ?: return PickedArchiveDocument.Contents.Unknown
        return call.reading(opened.buffered()) { input ->
            input.mark(1)
            val isEmpty = input.read() < 0
            input.reset()
            when {
                !isEmpty -> PickedArchiveDocument.Contents.Bytes(
                    LibraryArchiveReader.readLeadingManifest(input)?.createdAtEpochMillis
                )
                // A provider that lists bytes and hands over none has not shown what it holds.
                size > 0L -> PickedArchiveDocument.Contents.Unknown
                else -> PickedArchiveDocument.Contents.Nothing
            }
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

    override suspend fun delete(uriString: String): Boolean = withContext(ioDispatcher) {
        runCatching { DocumentsContract.deleteDocument(context.contentResolver, uriString.toUri()) }.getOrDefault(false)
    }

    private companion object {
        const val READ_AND_WRITE = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        const val MAX_PROVIDER_CALLS = 64
    }
}
