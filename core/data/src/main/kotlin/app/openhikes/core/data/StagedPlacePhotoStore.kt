package app.openhikes.core.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.core.graphics.scale
import androidx.exifinterface.media.ExifInterface
import app.openhikes.core.common.photos.PhotoByteBudget
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.Collections
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max
import kotlin.math.roundToInt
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
 * live draft, deleted individually on removal or successful commit, released in bulk when a draft
 * is abandoned, and swept on a later launch if a previous process died before releasing it.
 */
interface StagedPlacePhotoStore {
    suspend fun stagePickedUri(uriString: String): StagedPhotoFile?

    suspend fun stageCameraBytes(bytes: ByteArray): StagedPhotoFile?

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
                val preview = withContext(defaultDispatcher) { previewRenderer(destination) }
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
                val preview = withContext(defaultDispatcher) { previewRenderer(destination) }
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
    private const val ROTATE_90 = 90f
    private const val ROTATE_180 = 180f
    private const val ROTATE_270 = 270f

    /**
     * Decodes a subsampled upright preview JPEG directly from [file] without reading the full
     * original into a heap byte array.
     */
    fun renderJpegFromFile(file: File): ByteArray? = runCatching {
        if (!file.isFile || file.length() <= 0L) return@runCatching null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
        val maxEdgePx = StagedPlacePhotoStore.PREVIEW_MAX_EDGE_PX
        val sampleSize = computeSampleSize(bounds.outWidth, bounds.outHeight, maxEdgePx)
        val options = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        val decoded = BitmapFactory.decodeFile(file.absolutePath, options) ?: return@runCatching null
        val oriented = applyExifOrientation(decoded, readExifOrientation(file))
        val longest = max(oriented.width, oriented.height)
        val scaled = if (longest > maxEdgePx && longest > 0) {
            val ratio = maxEdgePx.toFloat() / longest.toFloat()
            val width = (oriented.width * ratio).roundToInt().coerceAtLeast(1)
            val height = (oriented.height * ratio).roundToInt().coerceAtLeast(1)
            oriented.scale(width, height)
        } else {
            oriented
        }
        val output = ByteArrayOutputStream()
        val encoded = scaled.compress(
            Bitmap.CompressFormat.JPEG,
            StagedPlacePhotoStore.PREVIEW_JPEG_QUALITY,
            output
        )
        if (scaled !== oriented) scaled.recycle()
        if (oriented !== decoded) oriented.recycle()
        decoded.recycle()
        if (encoded) output.toByteArray() else null
    }.getOrNull()

    private fun readExifOrientation(file: File): Int = runCatching {
        ExifInterface(file.absolutePath).getAttributeInt(
            ExifInterface.TAG_ORIENTATION,
            ExifInterface.ORIENTATION_NORMAL
        )
    }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

    private fun computeSampleSize(width: Int, height: Int, maxEdgePx: Int): Int {
        var sample = 1
        var longest = max(width, height)
        while (longest / 2 >= maxEdgePx) {
            sample *= 2
            longest /= 2
        }
        return sample
    }

    private fun applyExifOrientation(bitmap: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(ROTATE_90)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(ROTATE_180)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(ROTATE_270)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(ROTATE_90)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(ROTATE_270)
                matrix.postScale(-1f, 1f)
            }
            else -> return bitmap
        }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }
}
