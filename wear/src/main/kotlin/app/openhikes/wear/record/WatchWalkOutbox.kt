package app.openhikes.wear.record

import android.content.Context
import app.openhikes.core.common.watch.WatchWalkCodec
import app.openhikes.core.model.WatchWalk
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import javax.inject.Inject
import javax.inject.Singleton

/** A stopped walk the watch keeps until the phone has stored it. */
data class WaitingWalk(val walkId: String, val startedAtEpochMillis: Long)

/**
 * The stopped walks this watch keeps for its phone, each written whole before anything tries to
 * send it, and deleted only once the phone says it stored it. Blocking, and failing with
 * [IOException], like [WatchJournalStore].
 */
interface WatchWalkOutbox {
    /** Every waiting walk, oldest first. */
    fun waiting(): List<WaitingWalk>

    /** The walk's encoded bytes, fixed since it was saved; `null` when it is not here. */
    fun read(walkId: String): ByteArray?

    /** Keeps [walk], whole or not at all. Keeping one already here changes nothing. */
    fun put(walk: WatchWalk)

    fun remove(walkId: String)
}

/**
 * [WatchWalkOutbox] as one file a walk in the app's no-backup files, named by when the walk began
 * and its id so the oldest goes first, each holding the walk as [WatchWalkCodec] encodes it.
 * Written to a temporary file, synced, and renamed into place.
 */
@Singleton
class FileWatchWalkOutbox(private val directory: File) : WatchWalkOutbox {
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
        fileOf(walkId)?.delete()
    }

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
    }
}
