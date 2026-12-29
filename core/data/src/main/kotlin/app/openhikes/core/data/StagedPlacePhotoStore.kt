package app.openhikes.core.data

import android.graphics.ImageDecoder
import app.openhikes.core.common.photos.PhotoByteBudget
import java.io.DataInputStream
import java.io.DataOutputStream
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
 * whose copy outlives the saved state. The original is there ([restore]) only once it is whole.
 */
interface StagedPlacePhotoStore {
    suspend fun stagePickedUri(id: String, uriString: String): StagedPhotoFile?

    suspend fun stageCameraBytes(id: String, bytes: ByteArray): StagedPhotoFile?

    /** Marks [ids], staged by an earlier process, active again for the draft that was restored with them. */
    fun reclaim(ids: Collection<String>)

    /** Reopens the whole original and its identity together, without drawing a preview. */
    suspend fun restore(id: String): StagedPhotoFile?

    /** Draws the bounded preview of a [reclaim]ed original again, or `null` when that can't be done. */
    suspend fun drawPreview(id: String): ByteArray?

    suspend fun readOriginalBytes(id: String): ByteArray?

    suspend fun delete(id: String)

    /** True when a completed pick was deliberately discarded as a duplicate or filed under another id. */
    suspend fun wasCompleted(id: String): Boolean

    /** [keepCompletion] replaces the pick with an empty marker if possible, keeping either until release. */
    fun releaseInBackground(ids: Collection<String>, keepCompletion: Boolean = false)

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

    private fun entry(id: String, suffix: String = FILE_SUFFIX): File = File(rootDir, "$FILE_PREFIX$id$suffix")

    // Earlier drafts stored a bare image with its identity only in saved state.
    fun fileForId(id: String): File = entry(id).let { if (it.isFile) it else File(it, ORIGINAL) }

    override suspend fun stagePickedUri(id: String, uriString: String): StagedPhotoFile? =
        stage(id) { partial -> photoFileIo.copyPickedUriToFile(uriString, partial) }

    override suspend fun stageCameraBytes(id: String, bytes: ByteArray): StagedPhotoFile? {
        if (bytes.isEmpty() || bytes.size > maxImageBytes) return null
        return stage(id) { partial ->
            partial.writeBytes(bytes)
            PickedImageFileResult(byteCount = bytes.size.toLong(), assetLocalIdentifier = null)
        }
    }

    /**
     * Publish the directory in one rename. A draft saved during [write] knows only [id], so even a
     * process death before the preview must leave either both files or neither visible to [restore].
     */
    private suspend fun stage(id: String, write: suspend (File) -> PickedImageFileResult?): StagedPhotoFile? {
        val partial = entry(id, PARTIAL_SUFFIX)
        val destination = entry(id)
        // A failed attempt may clean up only its own files.
        if (withContext(ioDispatcher) { destination.exists() } || !activeIds.add(id)) return null
        var committed = false
        return try {
            val written = withContext(ioDispatcher) {
                partial.mkdirs()
                val original = File(partial, ORIGINAL)
                val result = write(original) ?: return@withContext null
                if (result.byteCount !in 1L..maxImageBytes.toLong() || original.length() != result.byteCount) {
                    return@withContext null
                }
                DataOutputStream(File(partial, ASSET).outputStream()).use {
                    it.writeUTF(result.assetLocalIdentifier.orEmpty())
                }
                result.takeIf { partial.renameTo(destination) }
            }
            if (written == null) {
                null
            } else {
                val preview = renderPreview(File(destination, ORIGINAL))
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

    override suspend fun restore(id: String): StagedPhotoFile? = withContext(ioDispatcher) {
        try {
            val original = fileForId(id)
            val size = original.length()
            if (!original.isFile || size !in 1L..maxImageBytes.toLong()) return@withContext null
            val asset = if (original == entry(id)) {
                null
            } else {
                DataInputStream(File(entry(id), ASSET).inputStream()).use { it.readUTF().ifEmpty { null } }
            }
            StagedPhotoFile(id, size, asset)
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }

    override suspend fun drawPreview(id: String): ByteArray? = try {
        renderPreview(withContext(ioDispatcher) { fileForId(id) })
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
            runCatching { entry(id).deleteRecursively() }
            runCatching { entry(id, PARTIAL_SUFFIX).deleteRecursively() }
        }
    }

    override suspend fun wasCompleted(id: String): Boolean = withContext(ioDispatcher) {
        File(entry(id), COMPLETED).isFile
    }

    override fun releaseInBackground(ids: Collection<String>, keepCompletion: Boolean) {
        if (ids.isEmpty()) return
        val snapshot = ids.toList()
        if (!keepCompletion) snapshot.forEach(activeIds::remove)
        cleanupScope.launch(ioDispatcher) {
            for (id in snapshot) {
                val directory = entry(id)
                if (keepCompletion && directory.isDirectory) {
                    // Publish before removing either file. A process ending here leaves either the
                    // complete original and identity, or proof that the draft no longer needs them.
                    val marker = File(directory, COMPLETED)
                    if (runCatching { marker.createNewFile() || marker.isFile }.getOrDefault(false)) {
                        runCatching { File(directory, ORIGINAL).delete() }
                        runCatching { File(directory, ASSET).delete() }
                    }
                    if (!isActive(id)) delete(id)
                } else {
                    delete(id)
                }
            }
        }
    }

    override suspend fun sweepAbandoned(): Int = withContext(ioDispatcher) {
        if (!rootDir.isDirectory) return@withContext 0
        val entries = rootDir.listFiles() ?: return@withContext 0
        var removed = 0
        for (entry in entries) {
            val id = parseId(entry.name) ?: continue
            if (id !in activeIds && runCatching { entry.deleteRecursively() }.getOrDefault(false)) {
                removed += 1
            }
        }
        removed
    }

    private companion object {
        const val COMPLETED = "completed"
        const val ORIGINAL = "original"
        const val ASSET = "asset"
        const val FILE_PREFIX = "staged-"
        const val FILE_SUFFIX = ".img"
        const val PARTIAL_SUFFIX = ".part"

        /** The photo a file belongs to, whole or partial. */
        fun parseId(fileName: String): String? {
            val knownSuffix = fileName.endsWith(FILE_SUFFIX) || fileName.endsWith(PARTIAL_SUFFIX)
            if (!fileName.startsWith(FILE_PREFIX) || !knownSuffix) return null
            return fileName.removePrefix(FILE_PREFIX).substringBeforeLast('.')
        }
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
