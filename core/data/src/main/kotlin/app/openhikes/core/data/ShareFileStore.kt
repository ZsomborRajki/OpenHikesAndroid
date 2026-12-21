package app.openhikes.core.data

import app.openhikes.core.common.OpenHikesClock
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.util.UUID
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * A hike file written for Android's share sheet: [file] lies in the app's cache, where the app's
 * `FileProvider` serves it read-only, and is named [displayName], the hike's bounded,
 * grapheme-safe export name. [mimeType] is the type the share intent hands it over with.
 */
data class PreparedShareFile(
    val file: File,
    val displayName: String,
    val mimeType: String,
    val exceedsGpxImportLimits: Boolean = false
)

/**
 * Writes the files handed to Android's share sheet, hikes into `shared_hikes/` and photos into
 * `shared_photos/` in the app's cache, the folders the app's `FileProvider` serves them from, and
 * sweeps the ones earlier shares left.
 *
 * Each share gets a folder of its own, named for when it was written, holding one read-only file
 * under its display name. The app that receives it sees that name both at the end of the URI and
 * as its display name, two shares of the same hike or photo never overwrite each other, and the
 * copy no longer depends on the file it was made from: a Community preview closed or an area
 * search replaced after the share sheet opened leaves it readable.
 *
 * The receiving app reads the file when it gets to it, after the share sheet has closed, and
 * nothing tells OpenHikes when it has. So each share sweeps the folders written more than
 * [RETENTION_MILLIS] before it, and so do the storage upkeep the app runs at startup and the sweep
 * [onWritten] schedules for when the newest share expires ([sweepExpired]), so a copy does not
 * wait for the app to be opened again; the system may clear the cache sooner. A folder whose time
 * can't be read (such as a file earlier versions wrote straight into the folder), or that is dated
 * that far in the future after the clock was turned back, goes too.
 *
 * Only the entries of the share folder itself are swept, and a symbolic link among them is
 * removed without following it, so nothing outside the folder is ever deleted.
 */
internal class ShareFileStore(
    private val shareRoot: () -> File,
    private val clock: OpenHikesClock,
    private val ioDispatcher: CoroutineDispatcher,
    private val onWritten: () -> Unit = {}
) {
    /**
     * Writes a file named [fileName] through [writeContent] off the main thread, then hands it to
     * [finish] (which may throw [IOException] to give the share up) before it is made read-only.
     * [fileName] must be a bare file name, such as the hike's sanitized export name, never a path.
     * A failed write leaves nothing behind.
     */
    suspend fun write(
        fileName: String,
        mimeType: String,
        finish: (File) -> Unit = {},
        writeContent: (OutputStream) -> Unit
    ): Result<PreparedShareFile> {
        if (!isBareFileName(fileName)) {
            return Result.failure(IllegalArgumentException("Not a file name: $fileName"))
        }
        var prepared: PreparedShareFile? = null
        return try {
            withContext(ioDispatcher) {
                writeFile(fileName, mimeType, finish, writeContent).onSuccess {
                    prepared = it
                    currentCoroutineContext().ensureActive()
                }
            }
        } catch (cancelled: CancellationException) {
            // The caller can be cancelled on the way back from IO, before receiving the file.
            prepared?.let { withContext(NonCancellable) { discard(it) } }
            throw cancelled
        }
    }

    private fun writeFile(
        fileName: String,
        mimeType: String,
        finish: (File) -> Unit,
        writeContent: (OutputStream) -> Unit
    ): Result<PreparedShareFile> {
        val root = shareRoot()
        val nowMillis = clock.nowEpochMillis()
        sweep(root, nowMillis)
        val folder = File(root, "$nowMillis-${UUID.randomUUID()}")
        var succeeded = false
        return try {
            if (!folder.mkdirs()) throw IOException("Unable to create a share folder")
            val target = File(folder, fileName)
            target.outputStream().buffered().use { output -> writeContent(output) }
            finish(target)
            target.setReadOnly()
            succeeded = true
            // A sweep that can't be scheduled leaves the copy to the next share or app start.
            runCatching(onWritten)
            Result.success(PreparedShareFile(file = target, displayName = fileName, mimeType = mimeType))
        } catch (error: IOException) {
            Result.failure(error)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: IllegalStateException) {
            Result.failure(error)
        } finally {
            if (!succeeded) {
                folder.deleteRecursively()
            }
        }
    }

    /** Removes an unshared cache copy, leaving any other share's files alone. */
    suspend fun discard(prepared: PreparedShareFile) {
        withContext(ioDispatcher) {
            val file = prepared.file.absoluteFile
            val folder = file.parentFile ?: return@withContext
            val root = shareRoot().absoluteFile
            if (folder.parentFile != root || !isBareFileName(file.name)) return@withContext
            if (Files.isSymbolicLink(root.toPath()) || Files.isSymbolicLink(folder.toPath())) return@withContext
            file.delete()
            folder.delete()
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
        if (Files.isSymbolicLink(root.toPath())) return
        root.listFiles()?.forEach { entry ->
            val writtenAtMillis = entry.name.substringBefore('-').toLongOrNull()
            if (writtenAtMillis == null || abs(nowMillis - writtenAtMillis) >= RETENTION_MILLIS) {
                // A copy that can't be removed now is left to the next sweep.
                runCatching { deleteWithoutFollowingLinks(entry.toPath()) }
            }
        }
    }

    /** Deletes [path] and what it holds, removing a symbolic link itself and never its target. */
    private fun deleteWithoutFollowingLinks(path: Path) {
        if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
            Files.deleteIfExists(path)
            return
        }
        // walkFileTree does not follow links unless asked to, so a link inside goes as a file.
        Files.walkFileTree(
            path,
            object : SimpleFileVisitor<Path>() {
                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    Files.deleteIfExists(file)
                    return FileVisitResult.CONTINUE
                }

                override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                    Files.deleteIfExists(dir)
                    return FileVisitResult.CONTINUE
                }
            }
        )
    }

    private fun isBareFileName(fileName: String): Boolean = fileName.isNotBlank() &&
        fileName != "." &&
        fileName != ".." &&
        fileName.none { it == '/' || it == '\\' || it == '\u0000' }

    companion object {
        /** The folder under the app's cache that the `FileProvider` serves shared hikes from. */
        const val HIKES_DIR = "shared_hikes"

        /** The folder under the app's cache that the `FileProvider` serves shared photos from. */
        const val PHOTOS_DIR = "shared_photos"

        /**
         * How long a shared file is kept for the app that received it: a day.
         *
         * On iOS the share sheet copies the file while it hands it over, so an hour of slack is
         * plenty there. Android hands over a `content:` URI instead, and the grant on it lasts as
         * long as the receiving app's task, so many apps read the file only when they need it:
         * a mail draft with the photo attached reads it when the hiker taps Send, perhaps hours
         * later, and a messenger or upload queued with no signal, which is normal on a hike, reads
         * it when the phone is back in coverage. A day covers a day out of signal. The copy stays
         * in the app's private cache, readable only through that grant, and never backed up;
         * Android may clear it sooner when storage runs low. Keeping it longer would hold on to
         * hike archives of hundreds of megabytes for little gain.
         */
        const val RETENTION_MILLIS = 24 * 60 * 60 * 1_000L
    }
}
