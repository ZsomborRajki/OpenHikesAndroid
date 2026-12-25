package app.openhikes.core.data

import android.content.Context
import app.openhikes.core.common.IoDispatcher
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Names the copies of photos the app makes in its cache on their way somewhere else: the photos of a
 * hike archive being imported, in a folder of `cacheDir/hike_archive_import`, and a camera photo
 * being stamped for the device's gallery, `cacheDir/mirror-*.jpeg`. Whoever asks for a path deletes
 * what it put there. Android can end the app before that, with up to 2 GB of an archive staged, so
 * what an earlier process left goes at the next launch ([sweepAbandoned]).
 *
 * No path is handed out before that sweep is done, and whoever asks first runs it: a file shared with
 * OpenHikes can open the app straight into its import, ahead of the launch's own sweep. So all a
 * sweep ever finds is an earlier process's, and none runs once this process has staged anything. An
 * import that asks during the sweep waits for it, and then has the room the leftovers took.
 *
 * A leftover is nobody's only copy and nothing reads it again, so it goes whether or not this launch
 * opened the library: an archive is only read, and can be imported again, and a camera photo is in
 * the library before it is copied for the gallery.
 *
 * A library backup or restore clears what it stages through [LibraryTransferJournal].
 */
@Singleton
class PhotoStagingManager @Inject constructor(
    @ApplicationContext context: Context,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) {
    private val cacheDir: File = context.cacheDir
    private val archivesDir = File(cacheDir, ARCHIVES_DIR_NAME)
    private val sweeping = Mutex()
    private var hasSwept = false

    /** A fresh path for the folder one hike archive's files are staged in; the caller makes the folder. */
    internal suspend fun newArchiveDirectoryPath(): File {
        sweepAbandoned()
        return File(archivesDir, UUID.randomUUID().toString())
    }

    /** A fresh path for the copy of one camera photo that is stamped for the gallery. */
    internal suspend fun newGalleryCopyPath(): File {
        sweepAbandoned()
        return File(cacheDir, "$GALLERY_COPY_PREFIX${UUID.randomUUID()}$GALLERY_COPY_SUFFIX")
    }

    /**
     * Deletes what earlier processes staged, once per process whoever asks first. Everybody else who
     * asks returns only when that is done. One that can't be deleted is left to the next process.
     */
    suspend fun sweepAbandoned() = sweeping.withLock {
        if (!hasSwept) {
            withContext(ioDispatcher) {
                archivesDir.deleteRecursively()
                cacheDir.listFiles(::isGalleryCopy)?.forEach(File::delete)
            }
            // Not after a caller cancelled before its turn: the next to ask sweeps then.
            hasSwept = true
        }
    }

    private fun isGalleryCopy(file: File): Boolean =
        file.name.startsWith(GALLERY_COPY_PREFIX) && file.name.endsWith(GALLERY_COPY_SUFFIX)

    companion object {
        const val ARCHIVES_DIR_NAME = "hike_archive_import"
        private const val GALLERY_COPY_PREFIX = "mirror-"
        private const val GALLERY_COPY_SUFFIX = ".jpeg"
    }
}
