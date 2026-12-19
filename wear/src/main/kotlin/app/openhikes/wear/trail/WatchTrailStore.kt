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
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/** What reading the watch's kept trails from disk found. */
sealed interface WatchTrailRead {
    /** The file was read (or was absent or corrupt), giving [shelf]. */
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
    fun readBytes(file: File): ByteArray

    fun writeAndSync(file: File, bytes: ByteArray)

    fun replace(staging: File, target: File)

    fun delete(file: File): Boolean

    fun syncDirectory(directory: File)
}

internal object DefaultWatchTrailFileOps : WatchTrailFileOps {
    override fun readBytes(file: File): ByteArray = file.readBytes()

    override fun writeAndSync(file: File, bytes: ByteArray) {
        FileOutputStream(file).use { out ->
            out.write(bytes)
            out.flush()
            out.fd.sync()
        }
    }

    override fun replace(staging: File, target: File) {
        try {
            Files.move(
                staging.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(staging.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    override fun delete(file: File): Boolean = !file.exists() || (file.delete() && !file.exists())

    override fun syncDirectory(directory: File) {
        try {
            FileChannel.open(directory.toPath(), StandardOpenOption.READ).use { it.force(true) }
        } catch (_: IOException) {
            // Not every file system lets a directory be synced; the replace or delete is already checked.
        }
    }
}

/**
 * One file in `noBackupFilesDir`, which no backup or device transfer reads (and the app opts out
 * of both besides), replaced whole on every write so a crash or failed write leaves the old shelf
 * or the new one.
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
        if (!file.exists()) return@withContext WatchTrailRead.Loaded(WatchTrailShelf())
        val bytes = try {
            fileOps.readBytes(file)
        } catch (_: IOException) {
            return@withContext WatchTrailRead.Failed
        } catch (_: SecurityException) {
            return@withContext WatchTrailRead.Failed
        }
        WatchTrailRead.Loaded(WatchTrailShelfCodec.decode(bytes) ?: WatchTrailShelf())
    }

    override suspend fun write(shelf: WatchTrailShelf): Boolean = withContext(ioDispatcher) {
        if (shelf.trails.isEmpty() && shelf.removed.isEmpty()) {
            val deleted = try {
                fileOps.delete(file)
            } catch (_: IOException) {
                false
            } catch (_: SecurityException) {
                false
            }
            if (deleted && directory.isDirectory) fileOps.syncDirectory(directory)
            return@withContext deleted
        }
        val staging = File(directory, "$FILE_NAME.tmp")
        try {
            if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) {
                return@withContext false
            }
            fileOps.writeAndSync(staging, WatchTrailShelfCodec.encode(shelf))
            fileOps.replace(staging, file)
            fileOps.syncDirectory(directory)
            true
        } catch (_: IOException) {
            false
        } catch (_: SecurityException) {
            false
        } finally {
            if (staging.exists()) staging.delete()
        }
    }

    companion object {
        const val DIRECTORY = "trails"
        const val FILE_NAME = "sent-trails.json"
    }
}
