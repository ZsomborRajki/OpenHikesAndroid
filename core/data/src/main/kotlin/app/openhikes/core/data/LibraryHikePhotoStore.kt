package app.openhikes.core.data

import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.isDurable
import app.openhikes.core.model.HikePhoto
import java.io.File
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The photo store of the library this launch keeps: the photo folder beside the databases when
 * they opened on disk, and a folder of its own when the launch runs on temporary storage
 * ([LibraryStorage]).
 *
 * Photo files are named by photo ID alone, and some IDs are not new: a restore keeps a backup's, and
 * a Wikimedia Commons photo's is derived from its hike's, which for a hike added from a shared link
 * is the link's own. A hike the stand-in holds can then carry the ID of a photo the kept library
 * holds, and the stand-in's writes, a failed save's clean-up, and a deletion would land on the kept
 * library's file. In a folder of its own nothing the stand-in does can reach one.
 *
 * Whichever way the library opened, a launch empties that folder before it uses a store: the hikes
 * its files belonged to went with the launch that held them. A recording such a launch keeps for a
 * later one to save has no photo in there. Its journal names none, and until it is saved there is no
 * hike to add one to; the photos it was given while the library was open are in the kept folder.
 */
internal class LibraryHikePhotoStore(
    private val libraryStorage: LibraryStorage,
    private val durableDirectory: File,
    private val temporaryDirectory: File,
    private val ioDispatcher: CoroutineDispatcher,
    private val defaultDispatcher: CoroutineDispatcher
) : HikePhotoStore {
    private val choosing = Mutex()

    @Volatile
    private var chosen: HikePhotoStore? = null

    private suspend fun store(): HikePhotoStore = chosen ?: choosing.withLock {
        chosen ?: run {
            val directory = if (libraryStorage.isDurable()) durableDirectory else temporaryDirectory
            withContext(ioDispatcher) { temporaryDirectory.deleteRecursively() }
            DiskHikePhotoStore(directory, ioDispatcher, defaultDispatcher).also { chosen = it }
        }
    }

    override suspend fun writeOriginal(photoId: String, bytes: ByteArray, pathExtension: String): Result<File> =
        store().writeOriginal(photoId, bytes, pathExtension)

    override suspend fun writeCameraJpeg(photoId: String, rawBytes: ByteArray): Result<File> =
        store().writeCameraJpeg(photoId, rawBytes)

    override suspend fun readOriginalBytes(photo: HikePhoto): ByteArray? = store().readOriginalBytes(photo)

    override suspend fun readOrBuildThumbnailBytes(photo: HikePhoto): ByteArray? =
        store().readOrBuildThumbnailBytes(photo)

    override suspend fun hasOriginalFile(photo: HikePhoto): Boolean = store().hasOriginalFile(photo)

    override suspend fun originalFile(photo: HikePhoto): File? = store().originalFile(photo)

    override suspend fun deleteFiles(photo: HikePhoto) = store().deleteFiles(photo)

    override suspend fun deleteFiles(photos: List<HikePhoto>) = store().deleteFiles(photos)

    /**
     * The kept library's photos on a temporary launch too: they still take the space, and Settings
     * would otherwise say they take none.
     */
    override suspend fun totalStorageBytes(): Long {
        val shown = store().totalStorageBytes()
        return if (libraryStorage.isDurable()) {
            shown
        } else {
            shown + DiskHikePhotoStore(durableDirectory, ioDispatcher, defaultDispatcher).totalStorageBytes()
        }
    }

    override suspend fun reclaimOrphans(
        claimedFileNames: Set<String>,
        claimedThumbnailNames: Set<String>,
        nowEpochMillis: Long,
        gracePeriodMillis: Long
    ): Int = store().reclaimOrphans(claimedFileNames, claimedThumbnailNames, nowEpochMillis, gracePeriodMillis)

    /** Nothing has been removed through a store that has not been chosen yet. */
    override fun isRemoved(photoId: String): Boolean = chosen?.isRemoved(photoId) ?: false

    companion object {
        /** The temporary launch's photo folder, under the cache directory. */
        const val TEMPORARY_DIRECTORY_NAME = "temporary_library_photos"
    }
}
