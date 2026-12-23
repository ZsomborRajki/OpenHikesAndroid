package app.openhikes.core.data

import android.graphics.ImageDecoder
import app.openhikes.core.common.photos.PhotoByteBudget
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.Collections
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Lightweight handle and bounded preview for an original photograph staged in
 * [StagedPlacePhotoStore]. The full-size bytes stay on disk until committed one at a time or
 * released.
 */
data class StagedPhotoFile(
    val id: String,
    val byteCount: Long,
    val assetLocalIdentifier: String? = null,
    val previewBytes: ByteArray? = null
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is StagedPhotoFile) return false
        return id == other.id &&
            byteCount == other.byteCount &&
            assetLocalIdentifier == other.assetLocalIdentifier &&
            previewBytes.contentEquals(other.previewBytes)
    }

    override fun hashCode(): Int {
        var result = id.hashCode()
        result = 31 * result + byteCount.hashCode()
        result = 31 * result + (assetLocalIdentifier?.hashCode() ?: 0)
        result = 31 * result + (previewBytes?.contentHashCode() ?: 0)
        return result
    }
}

/**
 * Private, non-backed-up temporary storage for full-size photographs staged while composing a new
 * place on Add Place.
 *
 * Full-size originals are streamed off-main into individual files so aggregate RAM stays bounded
 * across repeated picks and camera captures. Each staged entry is marked active while owned by a
 * live draft, deleted individually on removal or successful commit, and released in bulk when a draft
 * is abandoned.
 *
 * A process that ends leaves its drafts' files behind. The form Android restores takes its own back
 * ([reclaim]), and [sweepAbandoned] deletes the rest, which this store can't tell apart from those of
 * a form that is still to be restored: call it only while no such form is left on the back stack.
 */
interface StagedPlacePhotoStore {
    suspend fun stagePickedUri(uriString: String): StagedPhotoFile?

    suspend fun stageCameraBytes(bytes: ByteArray): StagedPhotoFile?

    /** Marks [ids], staged by an earlier process, active again for the draft that was restored with them. */
    fun reclaim(ids: Collection<String>)

    /** Whether the original of [id] is on disk: not committed, removed, or swept. */
    suspend fun hasOriginal(id: String): Boolean

    /** Draws the bounded preview of a [reclaim]ed original again, or `null` when that can't be done. */
    suspend fun drawPreview(id: String): ByteArray?

    suspend fun readOriginalBytes(id: String): ByteArray?

    suspend fun delete(id: String)

    fun releaseInBackground(ids: Collection<String>)

    suspend fun sweepAbandoned(): Int

    companion object {
        const val DIRECTORY_NAME = "staged_place_photos"
        const val PREVIEW_MAX_EDGE_PX = 400
        const val PREVIEW_JPEG_QUALITY = 80
        const val MAX_IMAGE_BYTES = AndroidPhotoFileIo.MAX_IMAGE_BYTES
    }
}

/**
 * Disk-backed [StagedPlacePhotoStore] storing staged originals inside `noBackupFilesDir`.
 */
class DiskStagedPlacePhotoStore(
    private val rootDir: File,
    private val photoFileIo: PhotoFileIo,
    private val cleanupScope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher,
    private val defaultDispatcher: CoroutineDispatcher = ioDispatcher,
    private val maxImageBytes: Int = StagedPlacePhotoStore.MAX_IMAGE_BYTES,
    private val previewRenderer: (File) -> ByteArray? = StagedPreviewRenderer::renderJpegFromFile
) : StagedPlacePhotoStore {
    private val activeIds: MutableSet<String> = Collections.newSetFromMap(ConcurrentHashMap())

    fun isActive(id: String): Boolean = activeIds.contains(id)

    fun fileForId(id: String): File = File(rootDir, "$FILE_PREFIX$id$FILE_SUFFIX")

    override suspend fun stagePickedUri(uriString: String): StagedPhotoFile? {
        val id = UUID.randomUUID().toString()
        val destination = fileForId(id)
        activeIds.add(id)
        var committed = false
        return try {
            val copied = photoFileIo.copyPickedUriToFile(uriString, destination)
            if (copied == null || copied.byteCount <= 0L || copied.byteCount > maxImageBytes.toLong()) {
                null
            } else {
                val preview = renderPreview(destination)
                committed = true
                StagedPhotoFile(
                    id = id,
                    byteCount = copied.byteCount,
                    assetLocalIdentifier = copied.assetLocalIdentifier,
                    previewBytes = preview
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        } finally {
            if (!committed) {
                withContext(NonCancellable) {
                    activeIds.remove(id)
                    withContext(ioDispatcher) { runCatching { destination.delete() } }
                }
            }
        }
    }

    override suspend fun stageCameraBytes(bytes: ByteArray): StagedPhotoFile? {
        if (bytes.isEmpty() || bytes.size > maxImageBytes) return null
        val id = UUID.randomUUID().toString()
        val destination = fileForId(id)
        activeIds.add(id)
        var committed = false
        return try {
            val written = withContext(ioDispatcher) {
                writeBytesToFile(destination, bytes)
            }
            if (!written) {
                null
            } else {
                val preview = renderPreview(destination)
                committed = true
                StagedPhotoFile(
                    id = id,
                    byteCount = bytes.size.toLong(),
                    assetLocalIdentifier = null,
                    previewBytes = preview
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        } finally {
            if (!committed) {
                withContext(NonCancellable) {
                    activeIds.remove(id)
                    withContext(ioDispatcher) { runCatching { destination.delete() } }
                }
            }
        }
    }

    private suspend fun renderPreview(file: File): ByteArray? = withContext(defaultDispatcher) {
        try {
            previewRenderer(file)
        } catch (_: OutOfMemoryError) {
            // The staged original is already on disk. Keep it even if the optional preview cannot be encoded.
            null
        }
    }

    override fun reclaim(ids: Collection<String>) {
        activeIds.addAll(ids)
    }

    override suspend fun hasOriginal(id: String): Boolean = withContext(ioDispatcher) { fileForId(id).isFile }

    override suspend fun drawPreview(id: String): ByteArray? = try {
        renderPreview(fileForId(id))
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    }

    override suspend fun readOriginalBytes(id: String): ByteArray? = withContext(ioDispatcher) {
        val file = fileForId(id)
        val activeContext = currentCoroutineContext()
        try {
            PhotoByteBudget.readBoundedFile(
                file = file,
                maxBytes = maxImageBytes,
                checkActive = { activeContext.ensureActive() }
            )?.takeIf { it.isNotEmpty() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        } catch (_: OutOfMemoryError) {
            null
        }
    }

    override suspend fun delete(id: String) {
        activeIds.remove(id)
        withContext(ioDispatcher) {
            runCatching { fileForId(id).delete() }
        }
    }

    override fun releaseInBackground(ids: Collection<String>) {
        if (ids.isEmpty()) return
        val snapshot = ids.toList()
        snapshot.forEach(activeIds::remove)
        cleanupScope.launch(ioDispatcher) {
            for (id in snapshot) {
                runCatching { fileForId(id).delete() }
            }
        }
    }

    override suspend fun sweepAbandoned(): Int = withContext(ioDispatcher) {
        if (!rootDir.isDirectory) return@withContext 0
        val entries = rootDir.listFiles() ?: return@withContext 0
        var removed = 0
        for (entry in entries) {
            if (!entry.isFile) continue
            val id = parseId(entry.name)
            val isActive = id != null && activeIds.contains(id)
            if (!isActive && runCatching { entry.delete() }.getOrDefault(false)) {
                removed += 1
            }
        }
        removed
    }

    private fun writeBytesToFile(destination: File, bytes: ByteArray): Boolean = try {
        rootDir.mkdirs()
        FileOutputStream(destination).use { output ->
            output.write(bytes)
            output.flush()
        }
        true
    } catch (_: IOException) {
        runCatching { destination.delete() }
        false
    } catch (_: SecurityException) {
        runCatching { destination.delete() }
        false
    }

    private fun parseId(fileName: String): String? = if (fileName.startsWith(FILE_PREFIX) &&
        fileName.endsWith(FILE_SUFFIX) &&
        fileName.length > FILE_PREFIX.length + FILE_SUFFIX.length
    ) {
        fileName.substring(FILE_PREFIX.length, fileName.length - FILE_SUFFIX.length)
    } else {
        null
    }

    private companion object {
        const val FILE_PREFIX = "staged-"
        const val FILE_SUFFIX = ".img"
    }
}

internal object StagedPreviewRenderer {
    /** Reads the preview directly from the staged file without buffering the encoded original in a byte array. */
    fun renderJpegFromFile(file: File): ByteArray? = PhotoBitmapEncoder.renderPreviewJpeg(
        source = ImageDecoder.createSource(file),
        maxEdgePx = StagedPlacePhotoStore.PREVIEW_MAX_EDGE_PX,
        quality = StagedPlacePhotoStore.PREVIEW_JPEG_QUALITY
    )
}
