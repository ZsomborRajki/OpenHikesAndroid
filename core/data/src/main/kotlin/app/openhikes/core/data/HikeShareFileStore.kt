package app.openhikes.core.data

import app.openhikes.core.common.OpenHikesClock
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.UUID
import kotlin.math.abs
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/**
 * A hike file written for Android's share sheet: [file] lies in the app's cache, where the app's
 * `FileProvider` serves it read-only, and is named [displayName], the hike's bounded,
 * grapheme-safe export name. [mimeType] is the type the share intent hands it over with.
 */
data class PreparedShareFile(val file: File, val displayName: String, val mimeType: String)

/**
 * Writes the hike files handed to Android's share sheet into `shared_hikes/` in the app's cache,
 * the folder the app's `FileProvider` serves them from, and sweeps the ones earlier shares left.
 *
 * Each share gets a folder of its own, named for when it was written, holding one file under the
 * hike's export name. The app that receives it sees that name both at the end of the URI and as
 * its display name, and two shares of the same hike never overwrite each other.
 *
 * The receiving app reads the file when it gets to it, after the share sheet has closed, and
 * nothing tells OpenHikes when it has. So each share sweeps the folders written more than
 * [RETENTION_MILLIS] before it, by when any app that took a file has long read it, and so
 * does the storage upkeep the app runs at startup ([sweepExpired]); the system may clear the
 * cache sooner. A folder whose time can't be read, or that is dated that far in the
 * future after the clock was turned back, goes too.
 */
internal class HikeShareFileStore(
    private val shareRoot: () -> File,
    private val clock: OpenHikesClock,
    private val ioDispatcher: CoroutineDispatcher
) {
    /**
     * Writes a file named [fileName] through [writeContent] off the main thread. [fileName] must
     * be a bare file name, such as the hike's sanitized export name, never a path.
     */
    suspend fun write(
        fileName: String,
        mimeType: String,
        writeContent: (OutputStream) -> Unit
    ): Result<PreparedShareFile> = withContext(ioDispatcher) {
        if (!isBareFileName(fileName)) {
            return@withContext Result.failure(IllegalArgumentException("Not a file name: $fileName"))
        }
        val root = shareRoot()
        val nowMillis = clock.nowEpochMillis()
        sweep(root, nowMillis)
        val folder = File(root, "$nowMillis-${UUID.randomUUID()}")
        var succeeded = false
        try {
            if (!folder.mkdirs()) throw IOException("Unable to create a share folder")
            val target = File(folder, fileName)
            target.outputStream().buffered().use { output -> writeContent(output) }
            succeeded = true
            Result.success(PreparedShareFile(file = target, displayName = fileName, mimeType = mimeType))
        } catch (error: IOException) {
            Result.failure(error)
        } catch (error: IllegalStateException) {
            Result.failure(error)
        } finally {
            if (!succeeded) {
                folder.deleteRecursively()
            }
        }
    }

    /**
     * Sweeps the share folders past [RETENTION_MILLIS] without writing one, for storage upkeep, so
     * a file shared once does not stay in the cache until the hiker happens to share again.
     */
    suspend fun sweepExpired() = withContext(ioDispatcher) {
        sweep(shareRoot(), clock.nowEpochMillis())
    }

    private fun sweep(root: File, nowMillis: Long) {
        root.listFiles()?.forEach { entry ->
            val writtenAtMillis = entry.name.substringBefore('-').toLongOrNull()
            if (writtenAtMillis == null || abs(nowMillis - writtenAtMillis) >= RETENTION_MILLIS) {
                entry.deleteRecursively()
            }
        }
    }

    private fun isBareFileName(fileName: String): Boolean = fileName.isNotBlank() &&
        fileName != "." &&
        fileName != ".." &&
        fileName.none { it == '/' || it == '\\' || it == '\u0000' }

    companion object {
        /** The folder under the app's cache that the `FileProvider` serves shared hikes from. */
        const val SHARE_CACHE_DIR = "shared_hikes"

        /** How long a shared file is kept for the app that received it. */
        const val RETENTION_MILLIS = 60 * 60 * 1_000L
    }
}
