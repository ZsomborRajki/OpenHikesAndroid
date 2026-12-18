package app.openhikes.wear.record

import android.content.Context
import app.openhikes.core.common.watch.WatchJournalCodec
import app.openhikes.core.common.watch.WatchJournalRead
import app.openhikes.core.model.WatchJournalEntry
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The journal of the walk this watch is recording: at most one, written as the walk goes, so that
 * a process that dies, a watch that restarts, or a battery that runs flat loses at most the entry
 * being written at that moment.
 *
 * Every call may block on the disk, and every failure is an [IOException]: the caller decides what
 * it means for the walk.
 */
interface WatchJournalStore {
    /**
     * What the journal holds, or `null` when there is none. A torn last line is cut off here, so
     * the next entry is appended after the last whole one.
     */
    fun read(): WatchJournalRead?

    /** Starts the journal of a new walk with [began], whole or not at all. */
    fun begin(began: WatchJournalEntry.Began)

    /** Appends [entry]; on a failure the journal is left as it was before. */
    fun append(entry: WatchJournalEntry)

    /** Deletes the journal; throws when it is still there afterwards. */
    fun remove()
}

/**
 * [WatchJournalStore] as one file of JSON lines ([WatchJournalCodec]) in the app's no-backup files.
 *
 * The first line is written to a temporary file that is renamed into place, so a journal is never
 * half-begun. Each later entry is appended and synced to the disk before the walk takes it in, one
 * entry a write: a fix every few seconds is a write the watch's flash storage handles without
 * notice, and buffering several would lose them all to a flat battery. A failed append is cut back
 * to the journal's length before it, so a full disk leaves no torn line behind.
 */
@Singleton
class FileWatchJournalStore(private val directory: File) : WatchJournalStore {
    @Inject
    constructor(@ApplicationContext context: Context) : this(File(context.noBackupFilesDir, DIRECTORY))

    private val file = File(directory, FILE_NAME)

    override fun read(): WatchJournalRead? {
        if (!file.exists()) return null
        val bytes = file.readBytes()
        val read = WatchJournalCodec.decode(bytes)
        if (read is WatchJournalRead.Entries && read.validByteCount < bytes.size) {
            RandomAccessFile(file, "rw").use { it.setLength(read.validByteCount.toLong()) }
        }
        return read
    }

    override fun begin(began: WatchJournalEntry.Began) {
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("No journal directory")
        val temporary = File(directory, "$FILE_NAME.tmp")
        FileOutputStream(temporary).use { out ->
            out.write(WatchJournalCodec.encodeLine(began))
            out.fd.sync()
        }
        if (!temporary.renameTo(file)) {
            temporary.delete()
            throw IOException("The journal could not be put in place")
        }
        syncDirectory()
    }

    override fun append(entry: WatchJournalEntry) {
        val line = WatchJournalCodec.encodeLine(entry)
        RandomAccessFile(file, "rw").use { journal ->
            val before = journal.length()
            try {
                journal.seek(before)
                journal.write(line)
                journal.fd.sync()
            } catch (failure: IOException) {
                runCatching { journal.setLength(before) }
                throw failure
            }
        }
    }

    override fun remove() {
        if (file.exists() && !file.delete() && file.exists()) throw IOException("The journal could not be deleted")
    }

    /** Makes the rename itself durable, as far as the platform allows. */
    private fun syncDirectory() {
        try {
            FileChannel.open(directory.toPath(), StandardOpenOption.READ).use { it.force(true) }
        } catch (_: IOException) {
            // Not every file system lets a directory be synced; the rename is still atomic.
        }
    }

    private companion object {
        const val DIRECTORY = "recording"
        const val FILE_NAME = "journal.jsonl"
    }
}
