package app.openhikes.core.data

import android.content.Context
import android.net.Uri
import android.os.Process
import android.provider.BaseColumns
import android.provider.DocumentsContract
import androidx.core.net.toUri
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.photos.PhotoAssetIdentity
import app.openhikes.core.common.photos.PhotoByteBudget
import app.openhikes.core.common.photos.PickedImageLocation
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * Payload read from a picked image URI (`PickMultipleVisualMedia`) or temporary camera capture URI.
 * [assetLocalIdentifier] is the image's library identity under [PhotoAssetIdentity], or `null`
 * when the source cannot prove which asset it is.
 */
data class PickedImagePayload(val bytes: ByteArray, val assetLocalIdentifier: String?) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PickedImagePayload) return false
        return assetLocalIdentifier == other.assetLocalIdentifier && bytes.contentEquals(other.bytes)
    }

    override fun hashCode(): Int {
        var result = bytes.contentHashCode()
        result = 31 * result + (assetLocalIdentifier?.hashCode() ?: 0)
        return result
    }
}

/**
 * Outcome of streaming a picked image URI directly into a private temporary file.
 */
data class PickedImageFileResult(val byteCount: Long, val assetLocalIdentifier: String?)

/**
 * Injectable seam reading image bytes from content URIs and writing binary ZIP archives.
 */
interface PhotoFileIo {
    suspend fun readPickedUri(uriString: String): PickedImagePayload?

    /**
     * Streams the picked image at [uriString] into [destination] up to the per-image byte cap,
     * returning its byte count and library identity under [PhotoAssetIdentity], or `null` if the
     * source is unreadable, empty, oversized, or cannot be written (deleting any partial file).
     */
    suspend fun copyPickedUriToFile(uriString: String, destination: File): PickedImageFileResult?

    suspend fun writeBytesToUri(uriString: String, bytes: ByteArray): Result<Unit>

    /**
     * Streams [writer] into the document at [uriString]. Once the document has been opened, and so
     * truncated, a failed write deletes it rather than leave a partial file behind.
     */
    suspend fun writeStreamToUri(uriString: String, writer: (OutputStream) -> Unit): Result<Unit>

    /**
     * Deletes the document at [uriString] only while it holds no bytes: the empty file a Save picker
     * created for an export that was refused before writing began. A file the hiker chose to replace
     * still has its old contents and is kept.
     */
    suspend fun deleteUriIfEmpty(uriString: String)
}

@Singleton
internal class AndroidPhotoFileIo(
    private val context: Context,
    private val ioDispatcher: CoroutineDispatcher,
    private val maxImageBytes: Int = PhotoByteBudget.MAX_PHOTO_BYTES
) : PhotoFileIo {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        @IoDispatcher ioDispatcher: CoroutineDispatcher
    ) : this(
        context = context,
        ioDispatcher = ioDispatcher,
        maxImageBytes = PhotoByteBudget.MAX_PHOTO_BYTES
    )

    override suspend fun readPickedUri(uriString: String): PickedImagePayload? = withContext(ioDispatcher) {
        val uri = runCatching { uriString.toUri() }.getOrNull() ?: return@withContext null
        val bytes = readBoundedBytes(uri, maxImageBytes) ?: return@withContext null
        PickedImagePayload(
            bytes = bytes,
            assetLocalIdentifier = resolveAssetIdentity(uri)
        )
    }

    override suspend fun copyPickedUriToFile(uriString: String, destination: File): PickedImageFileResult? =
        withContext(ioDispatcher) {
            val uri = runCatching { uriString.toUri() }.getOrNull() ?: return@withContext null
            val byteCount = copyBoundedToFile(uri, destination, maxImageBytes) ?: return@withContext null
            PickedImageFileResult(
                byteCount = byteCount,
                assetLocalIdentifier = resolveAssetIdentity(uri)
            )
        }

    override suspend fun writeBytesToUri(uriString: String, bytes: ByteArray): Result<Unit> =
        writeStreamToUri(uriString) { output ->
            output.write(bytes)
            output.flush()
        }

    override suspend fun writeStreamToUri(uriString: String, writer: (OutputStream) -> Unit): Result<Unit> =
        withContext(ioDispatcher) {
            var opened = false
            var succeeded = false
            try {
                val uri = uriString.toUri()
                val stream = context.contentResolver.openOutputStream(uri, "w")
                    ?: context.contentResolver.openOutputStream(uri)
                    ?: throw IOException("Unable to open output stream for $uriString")
                opened = true
                stream.use { output ->
                    writer(output)
                    output.flush()
                }
                succeeded = true
                Result.success(Unit)
            } catch (error: IOException) {
                Result.failure(error)
            } catch (error: IllegalStateException) {
                Result.failure(error)
            } catch (error: SecurityException) {
                Result.failure(error)
            } catch (error: IllegalArgumentException) {
                Result.failure(error)
            } finally {
                if (!succeeded) {
                    withContext(NonCancellable) {
                        if (opened) deleteUriInternal(uriString) else deleteIfEmptyInternal(uriString)
                    }
                }
            }
        }

    override suspend fun deleteUriIfEmpty(uriString: String) {
        withContext(ioDispatcher) { deleteIfEmptyInternal(uriString) }
    }

    private fun deleteIfEmptyInternal(uriString: String) {
        val uri = runCatching { uriString.toUri() }.getOrNull() ?: return
        val isEmpty = if (uri.scheme == "file") {
            uri.path?.let { File(it) }?.let { it.isFile && it.length() == 0L } == true
        } else {
            runCatching { context.contentResolver.openInputStream(uri)?.use { it.read() < 0 } }.getOrNull() == true
        }
        if (isEmpty) deleteUriInternal(uriString)
    }

    private fun deleteUriInternal(uriString: String) {
        val uri = runCatching { uriString.toUri() }.getOrNull() ?: return
        if (uri.scheme == "file") {
            uri.path?.let { File(it).delete() }
            return
        }
        val deletedDoc = runCatching {
            DocumentsContract.deleteDocument(context.contentResolver, uri)
        }.getOrDefault(false)
        if (!deletedDoc) {
            runCatching { context.contentResolver.delete(uri, null, null) }
        }
    }

    private suspend fun readBoundedBytes(uri: Uri, maxBytes: Int): ByteArray? = try {
        context.contentResolver.openInputStream(uri)?.use { stream ->
            PhotoByteBudget.readBoundedStreamCancellable(stream = stream, maxBytes = maxBytes)
        }?.takeIf { it.isNotEmpty() }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: IllegalStateException) {
        null
    }

    private fun copyBoundedToFile(uri: Uri, destination: File, maxBytes: Int): Long? {
        var succeeded = false
        return try {
            destination.parentFile?.mkdirs()
            val copied = context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(destination).use { output ->
                    copyBoundedStream(input, output, maxBytes)
                }
            }
            if (copied != null && copied > 0L) {
                succeeded = true
                copied
            } else {
                null
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        } catch (_: IllegalStateException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        } finally {
            if (!succeeded) {
                runCatching { destination.delete() }
            }
        }
    }

    /**
     * Reads the picked image's library identity under [PhotoAssetIdentity]'s rules. The `_id` query
     * runs only for a provider that is neither `MediaStore` nor a document provider.
     */
    private fun resolveAssetIdentity(uri: Uri): String? {
        val documentId = if (DocumentsContract.isDocumentUri(context, uri)) {
            runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull()
        } else {
            null
        }
        val location = PickedImageLocation(
            scheme = uri.scheme,
            authority = uri.authority,
            pathSegments = uri.pathSegments.orEmpty(),
            documentId = documentId
        )
        return PhotoAssetIdentity.resolve(location, currentUserId()) { queryProviderRowId(uri) }
    }

    private fun queryProviderRowId(uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(BaseColumns._ID), null, null, null)?.use { cursor ->
            val col = cursor.getColumnIndex(BaseColumns._ID)
            if (col >= 0 && cursor.moveToFirst() && !cursor.isNull(col)) cursor.getString(col) else null
        }
    }.getOrNull()

    internal companion object {
        private const val UIDS_PER_USER = 100_000
        private const val STREAM_BUFFER_SIZE = 8192
        const val MAX_IMAGE_BYTES = PhotoByteBudget.MAX_PHOTO_BYTES

        /**
         * The Android user this process runs as, the profile whose `MediaStore` rows the local photo
         * picker's `content://media/picker/<user>/…` URIs name. Apps have no public getter for it
         * (`UserHandle.getIdentifier()` is a system API), so this is the platform's own
         * `UserHandle.getUserId(uid)` arithmetic. Were it ever wrong, a local picker item would get a
         * scoped identity: a second copy of a picture, never someone else's.
         */
        fun currentUserId(): Int = Process.myUid() / UIDS_PER_USER

        fun readBoundedStream(stream: InputStream, maxBytes: Int): ByteArray? =
            PhotoByteBudget.readBoundedStream(stream = stream, maxBytes = maxBytes)

        fun copyBoundedStream(input: InputStream, output: OutputStream, maxBytes: Int): Long? {
            val buffer = ByteArray(STREAM_BUFFER_SIZE)
            var total = 0L
            val limit = maxBytes.toLong()
            while (total < limit) {
                val toRead = minOf(buffer.size.toLong(), limit - total).toInt()
                val read = input.read(buffer, 0, toRead)
                if (read <= 0) break
                output.write(buffer, 0, read)
                total += read
            }
            return if (total == 0L || (total == limit && input.read() != -1)) {
                null
            } else {
                output.flush()
                total
            }
        }
    }
}
