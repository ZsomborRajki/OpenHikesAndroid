package app.openhikes.core.data

import android.graphics.ImageDecoder
import app.openhikes.core.common.photos.PhotoByteBudget
import java.io.File
import java.io.IOException
import java.util.Collections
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
 *
 * The draft chooses each photo's id, a new UUID, before the copy starts, so that it can name a photo
 * whose copy outlives the saved state. The original is there ([hasOriginal]) only once it is whole.
 */
interface StagedPlacePhotoStore {
    suspend fun stagePickedUri(id: String, uriString: String): StagedPhotoFile?

    suspend fun stageCameraBytes(id: String, bytes: ByteArray): StagedPhotoFile?

    /** Marks [ids], staged by an earlier process, active again for the draft that was restored with them. */
    fun reclaim(ids: Collection<String>)

    /** Whether the whole original of [id] is on disk: not cut off, committed, removed, or swept. */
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

    private fun partialFileForId(id: String): File = File(rootDir, "$FILE_PREFIX$id$PARTIAL_SUFFIX")

    override suspend fun stagePickedUri(id: String, uriString: String): StagedPhotoFile? =
        stage(id) { partial -> photoFileIo.copyPickedUriToFile(uriString, partial) }

    override suspend fun stageCameraBytes(id: String, bytes: ByteArray): StagedPhotoFile? {
        if (bytes.isEmpty() || bytes.size > maxImageBytes) return null
        return stage(id) { partial ->
            withContext(ioDispatcher) {
                rootDir.mkdirs()
                partial.writeBytes(bytes)
            }
            PickedImageFileResult(byteCount = bytes.size.toLong(), assetLocalIdentifier = null)
        }
    }

    /** Has [write] fill a file beside the one of [id], and gives it that name once it is whole. */
    private suspend fun stage(id: String, write: suspend (File) -> PickedImageFileResult?): StagedPhotoFile? {
        val partial = partialFileForId(id)
        val destination = fileForId(id)
        activeIds.add(id)
        var committed = false
        return try {
            val written = write(partial)?.takeIf { it.byteCount in 1L..maxImageBytes.toLong() }
            if (written == null || !withContext(ioDispatcher) { partial.renameTo(destination) }) {
                null
            } else {
                val preview = renderPreview(destination)
                committed = true
                StagedPhotoFile(
                    id = id,
                    byteCount = written.byteCount,
                    assetLocalIdentifier = written.assetLocalIdentifier,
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
            if (!committed) withContext(NonCancellable) { delete(id) }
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
            runCatching { partialFileForId(id).delete() }
        }
    }

    override fun releaseInBackground(ids: Collection<String>) {
        if (ids.isEmpty()) return
        val snapshot = ids.toList()
        snapshot.forEach(activeIds::remove)
        cleanupScope.launch(ioDispatcher) {
            for (id in snapshot) delete(id)
        }
    }

    override suspend fun sweepAbandoned(): Int = withContext(ioDispatcher) {
        if (!rootDir.isDirectory) return@withContext 0
        val entries = rootDir.listFiles() ?: return@withContext 0
        var removed = 0
        for (entry in entries) {
            if (!entry.isFile) continue
            if (parseId(entry.name) !in activeIds && runCatching { entry.delete() }.getOrDefault(false)) {
                removed += 1
            }
        }
        removed
    }

    /** The photo a file belongs to, whole or partial. */
    private fun parseId(fileName: String): String =
        fileName.removePrefix(FILE_PREFIX).removeSuffix(FILE_SUFFIX).removeSuffix(PARTIAL_SUFFIX)

    private companion object {
        const val FILE_PREFIX = "staged-"
        const val FILE_SUFFIX = ".img"
        const val PARTIAL_SUFFIX = ".part"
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
