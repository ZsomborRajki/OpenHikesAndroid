package app.openhikes.wear.record

import android.content.Context
import app.openhikes.core.common.watch.WaitingWalk
import app.openhikes.core.common.watch.WatchWalkCodec
import app.openhikes.core.common.watch.WatchWalkOutbox
import app.openhikes.core.model.WatchWalk
import app.openhikes.core.model.WatchWalkRejection
import app.openhikes.core.model.WatchWalkRetryCount
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [WatchWalkOutbox] as one file a walk in the app's no-backup files, named by when the walk began
 * and its id so the oldest goes first, each holding the walk as [WatchWalkCodec] encodes it.
 * Written to a temporary file, synced, and renamed into place. A walk the phone rejected has a
 * small file beside it saying so, and one the background retry tried has another holding its count
 * of attempts; both go with the walk.
 */
@Singleton
class FileWatchWalkOutbox internal constructor(private val directory: File, private val deleteFile: (File) -> Boolean) :
    WatchWalkOutbox {
    constructor(directory: File) : this(directory, File::delete)

    @Inject
    constructor(@ApplicationContext context: Context) : this(File(context.noBackupFilesDir, DIRECTORY))

    override fun waiting(): List<WaitingWalk> = directory.listFiles().orEmpty()
        .mapNotNull { file -> parse(file.name) }
        .sortedWith(compareBy<WaitingWalk> { it.startedAtEpochMillis }.thenBy { it.walkId })

    override fun read(walkId: String): ByteArray? = fileOf(walkId)?.readBytes()

    override fun put(walk: WatchWalk) {
        if (fileOf(walk.id) != null) return
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("No outbox directory")
        val target = File(directory, "${walk.startedAtEpochMillis}$SEPARATOR${walk.id}$SUFFIX")
        val temporary = File(directory, "${walk.id}.tmp")
        try {
            FileOutputStream(temporary).use { out ->
                out.write(WatchWalkCodec.encode(walk))
                out.fd.sync()
            }
            if (!temporary.renameTo(target)) throw IOException("The walk could not be put in place")
        } finally {
            temporary.delete()
        }
        try {
            FileChannel.open(directory.toPath(), StandardOpenOption.READ).use { it.force(true) }
        } catch (_: IOException) {
            // Not every file system lets a directory be synced; the rename is still atomic.
        }
    }

    override fun remove(walkId: String) {
        val file = fileOf(walkId)
        if (file != null && !deleteFile(file) && file.exists()) {
            throw IOException("The walk could not be removed")
        }
        deleteFile(rejectionFile(walkId))
        deleteFile(retryCountFile(walkId))
    }

    override fun rejection(walkId: String): WatchWalkRejection? {
        val lines = runCatching { rejectionFile(walkId).readLines() }.getOrNull() ?: return null
        val digest = lines.getOrNull(0)
        val phoneVersion = lines.getOrNull(1)?.toLongOrNull()
        val watchVersion = lines.getOrNull(2)?.toLongOrNull()
        return if (digest != null && phoneVersion != null && watchVersion != null) {
            WatchWalkRejection(digest, phoneVersion, watchVersion)
        } else {
            null
        }
    }

    override fun markRejected(walkId: String, rejection: WatchWalkRejection) {
        if (fileOf(walkId) == null) return
        val text = listOf(rejection.digest, rejection.phoneVersion, rejection.watchVersion).joinToString("\n")
        val temporary = File(directory, "$walkId$REJECTED_SUFFIX.tmp")
        try {
            FileOutputStream(temporary).use { out ->
                out.write(text.encodeToByteArray())
                out.fd.sync()
            }
            if (!temporary.renameTo(rejectionFile(walkId))) throw IOException("The rejection could not be put in place")
        } finally {
            temporary.delete()
        }
    }

    override fun clearRejection(walkId: String) {
        rejectionFile(walkId).delete()
    }

    override fun retryCount(walkId: String): WatchWalkRetryCount? {
        val lines = runCatching { retryCountFile(walkId).readLines() }.getOrNull() ?: return null
        val digest = lines.getOrNull(0)
        val attempts = lines.getOrNull(1)?.toIntOrNull()
        return if (digest != null && attempts != null) WatchWalkRetryCount(digest, attempts) else null
    }

    override fun markRetryCount(walkId: String, count: WatchWalkRetryCount) {
        if (fileOf(walkId) == null) return
        writeWhole(retryCountFile(walkId), "${count.digest}\n${count.attempts}")
    }

    /** Writes [text] to [target] through a synced temporary file, so it is there whole or not at all. */
    private fun writeWhole(target: File, text: String) {
        val temporary = File(directory, "${target.name}.tmp")
        try {
            FileOutputStream(temporary).use { out ->
                out.write(text.encodeToByteArray())
                out.fd.sync()
            }
            if (!temporary.renameTo(target)) throw IOException("${target.name} could not be put in place")
        } finally {
            temporary.delete()
        }
    }

    private fun rejectionFile(walkId: String) = File(directory, "$walkId$REJECTED_SUFFIX")

    private fun retryCountFile(walkId: String) = File(directory, "$walkId$RETRIES_SUFFIX")

    private fun fileOf(walkId: String): File? =
        directory.listFiles().orEmpty().firstOrNull { parse(it.name)?.walkId == walkId }

    private fun parse(name: String): WaitingWalk? {
        if (!name.endsWith(SUFFIX)) return null
        val stem = name.removeSuffix(SUFFIX)
        val startedAt = stem.substringBefore(SEPARATOR).toLongOrNull()
        val walkId = stem.substringAfter(SEPARATOR, missingDelimiterValue = "")
        return if (startedAt != null && WatchWalk.isValidId(walkId)) WaitingWalk(walkId, startedAt) else null
    }

    private companion object {
        const val DIRECTORY = "walks"
        const val SEPARATOR = "_"
        const val SUFFIX = ".walk"

        /** Beside a walk, what the watch remembers of the phone rejecting it. */
        const val REJECTED_SUFFIX = ".rejected"

        /** Beside a walk, the background attempts spent on it. */
        const val RETRIES_SUFFIX = ".retries"
    }
}
