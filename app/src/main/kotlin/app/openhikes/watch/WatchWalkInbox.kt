package app.openhikes.watch

import android.content.Context
import app.openhikes.core.common.storage.syncDirectory
import app.openhikes.core.model.WatchWalkChunk
import app.openhikes.core.model.WatchWalkOffer
import app.openhikes.core.model.WatchWalkTransfer
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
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
 * - A stored walk is noted for good by its id and digest, an empty file each, synced before the
 *   watch is told: the same walk sent again after its answer was lost is answered *stored* without
 *   a second hike, even once the hiker has deleted the first, as the iPhone keeps a deleted watch
 *   walk's tombstone. A walk is only ever *stored* in the version the phone has: the same id with
 *   other bytes is another version, kept as a hike of its own ([WatchWalkReceiver]).
 * - Before a walk's hike is written, an intent names it and its hike's id ([beginStoring]), and it
 *   goes once the note above is written ([markStored]). One left behind is a save that a dying
 *   process cut short somewhere, and [WatchWalkReceiver] checks whether the library committed the hike.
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
    private val storing = File(directory, "storing")

    /** A save of the version [digest] of [walkId] as the hike [hikeId], begun and not yet noted. */
    data class PendingStore(val walkId: String, val digest: String, val hikeId: String)

    /** Whether the version of [walkId] whose bytes hash to [digest] is in the library, or was. */
    fun hasStored(walkId: String, digest: String): Boolean = File(File(stored, walkId), digest).isFile

    /** Whether a full note identifies the version behind a short legacy receipt. Null if unreadable. */
    internal fun hasStoredWithPrefix(walkId: String, prefix: String): Boolean? {
        val notes = File(stored, walkId)
        if (Files.notExists(notes.toPath())) return false
        return notes.listFiles()?.any { note ->
            note.name.startsWith(prefix) && WatchWalkTransfer.isValidDigest(note.name) && note.isFile
        }
    }

    /**
     * The library already committed this version. Discard its staged track even when the note
     * cannot be written. Keep the intent until the note is synced so the next launch can repair it.
     */
    fun markStored(walkId: String, digest: String): Boolean = try {
        stagingFile(walkId, digest).delete()
        val directory = File(stored, walkId)
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("No ledger directory")
        writeSynced(File(directory, digest), ByteArray(0))
        syncDirectory(directory)
        syncDirectory(stored)
        File(storing, intentName(walkId, digest)).delete()
        true
    } catch (_: IOException) {
        false
    }

    /**
     * Notes, synced to the disk, that the version of [walkId] with [digest] is about to be written
     * as the hike [hikeId]; `false` when the note could not be written, and then nothing may be.
     */
    fun beginStoring(walkId: String, digest: String, hikeId: String): Boolean = try {
        if (!storing.isDirectory && !storing.mkdirs()) throw IOException("No intent directory")
        writeSynced(File(storing, intentName(walkId, digest)), hikeId.encodeToByteArray())
        syncDirectory(storing)
        true
    } catch (_: IOException) {
        false
    }

    /** Every save begun and not yet noted as stored: a process that died partway, or a failed note. */
    fun pendingStores(): List<PendingStore> = storing.listFiles().orEmpty().mapNotNull { file ->
        val walkId = file.name.substringBeforeLast(INTENT_SEPARATOR, missingDelimiterValue = "")
        val digest = file.name.substringAfterLast(INTENT_SEPARATOR, missingDelimiterValue = "")
        val hikeId = runCatching { file.readText() }.getOrNull()
        if (walkId.isNotEmpty() && digest.isNotEmpty() && !hikeId.isNullOrBlank()) {
            PendingStore(walkId, digest, hikeId)
        } else {
            null
        }
    }

    /** Lets go of an intent whose hike was never written. */
    fun forgetStoring(walkId: String, digest: String) {
        File(storing, intentName(walkId, digest)).delete()
    }

    private fun intentName(walkId: String, digest: String) = "$walkId$INTENT_SEPARATOR$digest"

    private fun writeSynced(file: File, bytes: ByteArray) {
        FileOutputStream(file).use { out ->
            out.write(bytes)
            out.fd.sync()
        }
    }

    /**
     * How many chunks of [offer] have arrived whole, after cutting off a torn chunk and letting go
     * of any other version of the walk and of transfers long abandoned.
     */
    fun stagedChunks(offer: WatchWalkOffer): Int {
        pruneStaging(offer)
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

    private fun stagingFile(offer: WatchWalkOffer) = stagingFile(offer.walkId, offer.digest)

    private fun stagingFile(walkId: String, digest: String) = File(staging, "$walkId-$digest.part")

    /**
     * On launch, also clear bytes left behind after the receipt was synced but before deletion.
     * During a transfer only the offered walk supersedes other versions of itself. Walk ids may
     * contain hyphens, so only the last one separates the digest.
     */
    fun pruneStaging(offer: WatchWalkOffer? = null) {
        val staleBefore = nowEpochMillis() - TimeUnit.DAYS.toMillis(STALE_STAGING_DAYS)
        staging.listFiles()?.forEach { file ->
            val walkId = file.nameWithoutExtension.substringBeforeLast('-')
            val digest = file.nameWithoutExtension.substringAfterLast('-')
            val obsolete = if (offer == null) {
                hasStored(walkId, digest)
            } else {
                walkId == offer.walkId && digest != offer.digest
            }
            if (obsolete || file.lastModified() <= staleBefore) file.delete()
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

        /** Between a walk's id (letters, digits, hyphens) and its digest in an intent's name. */
        const val INTENT_SEPARATOR = "_"
    }
}
