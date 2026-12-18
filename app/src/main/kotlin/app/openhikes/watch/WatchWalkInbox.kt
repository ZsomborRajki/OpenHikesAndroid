package app.openhikes.watch

import android.content.Context
import app.openhikes.core.model.WatchWalkChunk
import app.openhikes.core.model.WatchWalkOffer
import app.openhikes.core.model.WatchWalkTransfer
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Where the phone keeps a walk recorded on the watch while its chunks arrive, and the ids of the
 * walks it has stored.
 *
 * Both live in the app's no-backup files and outside the library's databases: a part-received walk
 * is never a hike, and nothing here is backed up or carried to another phone.
 *
 * - A walk part-way across is one file per walk and version (its id and digest), its chunks
 *   appended strictly in order, so its length says how many arrived and a transfer cut short
 *   resumes at the next. A chunk torn by a process that died writing it is cut off when the walk is
 *   next offered; a part-received walk the watch stops offering is let go after
 *   [STALE_STAGING_DAYS].
 * - A stored walk's id is kept for good, an empty file each: a walk the watch sends again after its
 *   answer was lost is answered *stored* without a second hike, even once the hiker has deleted
 *   the first, as the iPhone keeps a deleted watch walk's tombstone.
 *
 * Not thread-safe: [WatchWalkReceiver] calls it under its lock.
 */
@Singleton
class WatchWalkInbox(directory: File, private val nowEpochMillis: () -> Long) {
    @Inject
    constructor(@ApplicationContext context: Context) :
        this(File(context.noBackupFilesDir, DIRECTORY), System::currentTimeMillis)

    private val staging = File(directory, "staging")
    private val stored = File(directory, "stored")

    fun hasStored(walkId: String): Boolean = File(stored, walkId).isFile

    /** Notes that [walkId] is in the library; `false` when the note could not be written. */
    fun markStored(walkId: String): Boolean = try {
        stored.mkdirs()
        val marker = File(stored, walkId)
        marker.createNewFile() || marker.isFile
    } catch (_: IOException) {
        false
    }

    /**
     * How many chunks of [offer] have arrived whole, after cutting off a torn chunk and letting go
     * of any other version of the walk and of transfers long abandoned.
     */
    fun stagedChunks(offer: WatchWalkOffer): Int {
        pruneStaging(keep = offer)
        val file = stagingFile(offer)
        val length = file.length()
        val (chunks, wholeBytes) = if (length >= offer.byteCount) {
            offer.chunkCount to offer.byteCount.toLong()
        } else {
            val whole = (length / WatchWalkTransfer.CHUNK_BYTES).toInt()
            whole to whole.toLong() * WatchWalkTransfer.CHUNK_BYTES
        }
        return when {
            length == wholeBytes -> chunks
            truncate(file, wholeBytes) -> chunks
            else -> 0
        }
    }

    /** Appends [chunk], which must be the next one; `false` when it could not be written. */
    fun append(chunk: WatchWalkChunk): Boolean = try {
        staging.mkdirs()
        val file = stagingFile(chunk.offer)
        FileOutputStream(file, true).use { out ->
            out.write(chunk.bytes)
            out.fd.sync()
        }
        true
    } catch (_: IOException) {
        false
    }

    /** Every byte of [offer], once all of it has arrived; `null` otherwise. */
    fun read(offer: WatchWalkOffer): ByteArray? = try {
        stagingFile(offer).takeIf { it.length() == offer.byteCount.toLong() }?.readBytes()
    } catch (_: IOException) {
        null
    }

    fun discard(offer: WatchWalkOffer) {
        stagingFile(offer).delete()
    }

    private fun stagingFile(offer: WatchWalkOffer) = File(staging, "${offer.walkId}-${offer.digest}.part")

    private fun pruneStaging(keep: WatchWalkOffer) {
        val keptName = stagingFile(keep).name
        val staleBefore = nowEpochMillis() - TimeUnit.DAYS.toMillis(STALE_STAGING_DAYS)
        staging.listFiles()?.forEach { file ->
            val otherVersion = file.name.startsWith("${keep.walkId}-") && file.name != keptName
            if (file.name != keptName && (otherVersion || file.lastModified() < staleBefore)) file.delete()
        }
    }

    /** Cuts [file] back to [length]; a file that cannot be cut is deleted, to start over. */
    private fun truncate(file: File, length: Long): Boolean = try {
        RandomAccessFile(file, "rw").use { it.setLength(length) }
        true
    } catch (_: IOException) {
        file.delete()
        false
    }

    private companion object {
        const val DIRECTORY = "watch-walks"
        const val STALE_STAGING_DAYS = 30L
    }
}
