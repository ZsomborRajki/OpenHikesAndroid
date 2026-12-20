package app.openhikes.wear.trail

import android.content.Context
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.watch.WatchTrailShelfCodec
import app.openhikes.core.model.WatchTrailShelf
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/** What reading the watch's kept trails from disk found. */
sealed interface WatchTrailRead {
    /** The file was read (or is definitely absent, or corrupt), giving [shelf]. */
    data class Loaded(val shelf: WatchTrailShelf) : WatchTrailRead

    /** Disk I/O failed while reading; callers must not treat the shelf as empty or overwrite it. */
    data object Failed : WatchTrailRead
}

/**
 * Where the watch keeps the trails sent from the phone.
 */
interface WatchTrailStore {
    suspend fun read(): WatchTrailRead

    /**
     * Replaces the shelf on disk, or deletes the file when [shelf] is empty. Returns `true` only
     * once the change is durable on disk; `false` leaves the previous file untouched.
     */
    suspend fun write(shelf: WatchTrailShelf): Boolean
}

internal interface WatchTrailFileOps {
    /** Throws [NoSuchFileException] only when [file] is definitely absent. */
    fun readBytes(file: File): ByteArray

    fun writeAndSync(file: File, bytes: ByteArray)

    /** Atomically replaces [target] with [staging], or throws and leaves [target] as it was. */
    fun replace(staging: File, target: File)

    /** `true` when [file] was deleted, `false` when it was definitely absent; throws otherwise. */
    fun delete(file: File): Boolean

    fun syncDirectory(directory: File)
}

internal object DefaultWatchTrailFileOps : WatchTrailFileOps {
    override fun readBytes(file: File): ByteArray = Files.readAllBytes(file.toPath())

    override fun writeAndSync(file: File, bytes: ByteArray) {
        FileOutputStream(file).use { out ->
            out.write(bytes)
            out.flush()
            out.fd.sync()
        }
    }

    // ATOMIC_MOVE is rename(2), which replaces the target in one step. A file system that cannot
    // rename atomically throws AtomicMoveNotSupportedException, and the write fails rather than
    // falling back to a move that could remove the old shelf first.
    override fun replace(staging: File, target: File) {
        Files.move(staging.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
    }

    override fun delete(file: File): Boolean = Files.deleteIfExists(file.toPath())

    override fun syncDirectory(directory: File) {
        FileChannel.open(directory.toPath(), StandardOpenOption.READ).use { it.force(true) }
    }
}

/**
 * One file in `noBackupFilesDir`, which no backup or device transfer reads (and the app opts out
 * of both besides), replaced whole on every write so a crash or failed write leaves the old shelf
 * or the new one: the bytes are synced to a staging file, renamed over the shelf atomically, and
 * the directory synced, as Android's `AtomicFile` does plus the directory sync.
 *
 * A shelf with no trails and nothing remembered deletes the file: once the hiker removes their
 * last trail, nothing of it is left on the watch. A removed trail is rewritten out of the file at
 * once; the file then holds only its id and the time of the copy removed, for a day.
 */
@Singleton
class FileWatchTrailStore internal constructor(
    private val directory: File,
    private val ioDispatcher: CoroutineDispatcher,
    private val fileOps: WatchTrailFileOps = DefaultWatchTrailFileOps
) : WatchTrailStore {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        @IoDispatcher ioDispatcher: CoroutineDispatcher
    ) : this(File(context.noBackupFilesDir, DIRECTORY), ioDispatcher)

    private val file: File
        get() = File(directory, FILE_NAME)

    override suspend fun read(): WatchTrailRead = withContext(ioDispatcher) {
        // Read directly instead of asking File.exists() first, which also answers false when the
        // path cannot be looked up: only a definite "no such file" is an empty shelf.
        val bytes = try {
            fileOps.readBytes(file)
        } catch (_: NoSuchFileException) {
            return@withContext WatchTrailRead.Loaded(WatchTrailShelf())
        } catch (_: IOException) {
            return@withContext WatchTrailRead.Failed
        } catch (_: SecurityException) {
            return@withContext WatchTrailRead.Failed
        }
        WatchTrailRead.Loaded(WatchTrailShelfCodec.decode(bytes) ?: WatchTrailShelf())
    }

    /**
     * The change counts only once the directory is synced after the rename or unlink. A failed
     * sync returns `false` even though the new file may already be visible, so the caller keeps
     * its last durable shelf and writes again rather than answering for a change a power loss can
     * undo.
     */
    override suspend fun write(shelf: WatchTrailShelf): Boolean = withContext(ioDispatcher) {
        if (shelf.trails.isEmpty() && shelf.removed.isEmpty()) {
            return@withContext checked { if (fileOps.delete(file)) fileOps.syncDirectory(directory) }
        }
        val staging = File(directory, "$FILE_NAME.tmp")
        try {
            checked {
                if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) {
                    throw IOException("Cannot create the trail directory")
                }
                fileOps.writeAndSync(staging, WatchTrailShelfCodec.encode(shelf))
                fileOps.replace(staging, file)
                fileOps.syncDirectory(directory)
            }
        } finally {
            discard(staging)
        }
    }

    private fun discard(staging: File) {
        staging.delete()
    }

    private inline fun checked(block: () -> Unit): Boolean = try {
        block()
        true
    } catch (_: IOException) {
        false
    } catch (_: SecurityException) {
        false
    }

    companion object {
        const val DIRECTORY = "trails"
        const val FILE_NAME = "sent-trails.json"
    }
}
