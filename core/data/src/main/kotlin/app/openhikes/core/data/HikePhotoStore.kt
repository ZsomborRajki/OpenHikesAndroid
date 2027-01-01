package app.openhikes.core.data

import android.util.LruCache
import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.photos.ImageDataFormat
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.syncDirectory
import app.openhikes.core.model.HikePhoto
import java.io.File
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Collections
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Local file storage for hike photo originals and pre-rendered JPEG thumbnails, kept inside
 * `noBackupFilesDir` (never cloud-backed-up) and strictly accessed off the main thread.
 */
interface HikePhotoStore {
    suspend fun writeOriginal(photoId: String, bytes: ByteArray, pathExtension: String): Result<File>

    suspend fun writeCameraJpeg(photoId: String, rawBytes: ByteArray): Result<File>

    suspend fun readOriginalBytes(photo: HikePhoto): ByteArray?

    suspend fun readOrBuildThumbnailBytes(photo: HikePhoto): ByteArray?

    suspend fun hasOriginalFile(photo: HikePhoto): Boolean

    suspend fun originalFile(photo: HikePhoto): File?

    suspend fun deleteFiles(photos: List<HikePhoto>)

    suspend fun totalStorageBytes(): Long

    /**
     * Serializes archive writes through commit or rollback with hike deletion through file cleanup.
     * Acquire before reading photo IDs and outside Room transactions.
     */
    suspend fun <T> withArchiveWrites(block: suspend () -> T): T

    /** Reads the rows and sweeps in one pass, skipping it if an archive is being written. */
    suspend fun reclaimOrphans(
        loadPhotos: suspend () -> List<HikePhoto>,
        nowEpochMillis: Long,
        gracePeriodMillis: Long = ORPHAN_GRACE_PERIOD_MILLIS
    ): Int

    companion object {
        const val DIRECTORY_NAME = LibraryStorage.PHOTO_DIRECTORY_NAME
        const val THUMBNAILS_DIR_NAME = "thumbnails"
        const val THUMBNAIL_MAX_EDGE_PX = 512

        /** The longest edge a photo is decoded to for the screen, full-screen viewers included. */
        const val DISPLAY_MAX_EDGE_PX = 2688
        const val THUMBNAIL_JPEG_QUALITY = 80
        const val CAMERA_JPEG_QUALITY = 90
        const val ORPHAN_GRACE_PERIOD_MILLIS = 300_000L
        const val THUMBNAIL_CACHE_BYTES = 32 * 1024 * 1024
    }
}

internal suspend fun HikePhotoStore.deleteFiles(photo: HikePhoto) = deleteFiles(listOf(photo))

/**
 * Atomic disk implementation of [HikePhotoStore].
 *
 * Once [writeOriginal] succeeds the original is on the disk, whole and under its name, so its row may
 * be committed: the bytes are synced before the rename, and the folder after it. Without that, a phone
 * that loses power soon after can come back with the row and an empty file, or none, and there may be
 * no other copy of the picture. A sync that fails, as on a full phone, is a failed write.
 *
 * Every original is synced by itself, also in an import of many: what it was read from may be deleted
 * as soon as this returns, and a full phone ends the import at the photo that no longer fits.
 *
 * A thumbnail is not synced. One that lost its bytes that way is drawn again from its original.
 */
internal class DiskHikePhotoStore(
    private val rootDir: File,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher,
    private val syncFile: (FileDescriptor) -> Unit = FileDescriptor::sync,
    private val syncDirectory: (File) -> Unit = ::syncDirectory
) : HikePhotoStore {
    private val archiveWrites = Mutex()
    private val thumbnailsDir: File = File(rootDir, HikePhotoStore.THUMBNAILS_DIR_NAME)
    private val removedIds: MutableSet<String> = Collections.newSetFromMap(ConcurrentHashMap())
    private val thumbnailCache = object : LruCache<String, ByteArray>(HikePhotoStore.THUMBNAIL_CACHE_BYTES) {
        override fun sizeOf(key: String, value: ByteArray): Int = value.size.coerceAtLeast(1)
    }

    override suspend fun writeOriginal(photoId: String, bytes: ByteArray, pathExtension: String): Result<File> =
        withContext(ioDispatcher) {
            runCatching {
                ensureDirectories()
                val target = File(rootDir, "$photoId.$pathExtension")
                writeAtomically(target, bytes, beforeRename = syncFile)
                syncDirectory(rootDir)
                removedIds.remove(photoId)
                target
            }
        }

    override suspend fun writeCameraJpeg(photoId: String, rawBytes: ByteArray): Result<File> {
        val uprightBytes = withContext(defaultDispatcher) {
            PhotoBitmapEncoder.bakeOrientationToJpeg(rawBytes, HikePhotoStore.CAMERA_JPEG_QUALITY)
        }
        return if (uprightBytes == null) {
            Result.failure(IOException("Unable to decode captured image"))
        } else {
            writeOriginal(photoId, uprightBytes, HikePhoto.DEFAULT_PATH_EXTENSION)
        }
    }

    override suspend fun readOriginalBytes(photo: HikePhoto): ByteArray? = withContext(ioDispatcher) {
        if (photo.recordsPlaceOnly) {
            null
        } else {
            val file = File(rootDir, photo.fileName)
            if (file.isFile) runCatching { file.readBytes() }.getOrNull() else null
        }
    }

    override suspend fun readOrBuildThumbnailBytes(photo: HikePhoto): ByteArray? {
        if (photo.recordsPlaceOnly) return null
        return thumbnailCache.get(photo.id)
            ?: readCachedDiskThumbnail(photo)
            ?: buildAndCacheThumbnail(photo)
    }

    override suspend fun hasOriginalFile(photo: HikePhoto): Boolean = withContext(ioDispatcher) {
        !photo.recordsPlaceOnly && File(rootDir, photo.fileName).isFile
    }

    override suspend fun originalFile(photo: HikePhoto): File? = withContext(ioDispatcher) {
        if (photo.recordsPlaceOnly) {
            null
        } else {
            File(rootDir, photo.fileName).takeIf { it.isFile }
        }
    }

    override suspend fun deleteFiles(photos: List<HikePhoto>) {
        if (photos.isEmpty()) return
        for (photo in photos) {
            removedIds.add(photo.id)
            thumbnailCache.remove(photo.id)
        }
        withContext(ioDispatcher) {
            for (photo in photos) {
                runCatching { File(rootDir, photo.fileName).delete() }
                runCatching { File(thumbnailsDir, photo.thumbnailFileName).delete() }
            }
        }
    }

    override suspend fun totalStorageBytes(): Long = withContext(ioDispatcher) {
        PhotoDiskHelper.directoryBytes(rootDir) + PhotoDiskHelper.directoryBytes(thumbnailsDir)
    }

    override suspend fun <T> withArchiveWrites(block: suspend () -> T): T = archiveWrites.withLock { block() }

    override suspend fun reclaimOrphans(
        loadPhotos: suspend () -> List<HikePhoto>,
        nowEpochMillis: Long,
        gracePeriodMillis: Long
    ): Int = withContext(ioDispatcher) {
        // Take the lock before reading Room. Otherwise an entire restore could fit between
        // the snapshot and deletion. A new process starts unlocked and reclaims abandoned files.
        if (!archiveWrites.tryLock()) return@withContext 0
        try {
            val photos = loadPhotos()
            val originals = photos.mapTo(HashSet()) { it.fileName }
            val thumbnails = photos.mapTo(HashSet()) { it.thumbnailFileName }
            val cutoffMillis = nowEpochMillis - gracePeriodMillis
            PhotoDiskHelper.sweepDirectory(rootDir, originals, cutoffMillis) +
                PhotoDiskHelper.sweepDirectory(thumbnailsDir, thumbnails, cutoffMillis)
        } finally {
            archiveWrites.unlock()
        }
    }

    private suspend fun readCachedDiskThumbnail(photo: HikePhoto): ByteArray? = withContext(ioDispatcher) {
        val file = File(thumbnailsDir, photo.thumbnailFileName)
        val bytes = file.takeIf(File::isFile)
            ?.let { runCatching { it.readBytes() }.getOrNull() }
            ?.takeIf { ImageDataFormat.detectExtension(it) != null }
        if (bytes != null) {
            thumbnailCache.put(photo.id, bytes)
        }
        bytes
    }

    private suspend fun buildAndCacheThumbnail(photo: HikePhoto): ByteArray? {
        val originalBytes = readOriginalBytes(photo) ?: return null
        val rendered = withContext(defaultDispatcher) {
            PhotoBitmapEncoder.renderThumbnailJpeg(originalBytes, HikePhotoStore.THUMBNAIL_MAX_EDGE_PX)
        }
        if (rendered != null && !removedIds.contains(photo.id)) {
            thumbnailCache.put(photo.id, rendered)
            withContext(ioDispatcher) {
                runCatching {
                    ensureDirectories()
                    writeAtomically(File(thumbnailsDir, photo.thumbnailFileName), rendered)
                }
            }
        }
        return rendered
    }

    private fun ensureDirectories() {
        if (rootDir.mkdirs()) rootDir.parentFile?.let(syncDirectory)
        thumbnailsDir.mkdirs()
    }

    /** Gives [target] its [bytes] whole or not at all, once [beforeRename] is done with the file that holds them. */
    private fun writeAtomically(target: File, bytes: ByteArray, beforeRename: (FileDescriptor) -> Unit = {}) {
        val temp = File(target.parentFile, "${target.name}.${UUID.randomUUID()}.tmp")
        try {
            FileOutputStream(temp).use { output ->
                output.write(bytes)
                beforeRename(output.fd)
            }
            Files.move(
                temp.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE
            )
        } catch (error: IOException) {
            temp.delete()
            throw error
        }
    }
}

private object PhotoDiskHelper {
    fun directoryBytes(directory: File): Long {
        val files = directory.listFiles() ?: return 0L
        var total = 0L
        for (entry in files) {
            if (entry.isFile && !entry.name.endsWith(".tmp")) {
                total += entry.length().coerceAtLeast(0L)
            }
        }
        return total
    }

    fun sweepDirectory(directory: File, claimed: Set<String>, cutoffMillis: Long): Int {
        val files = directory.listFiles() ?: return 0
        var removed = 0
        for (entry in files) {
            val eligible = entry.isFile &&
                !claimed.contains(entry.name) &&
                entry.lastModified() <= cutoffMillis
            if (eligible && entry.delete()) {
                removed += 1
            }
        }
        return removed
    }
}
