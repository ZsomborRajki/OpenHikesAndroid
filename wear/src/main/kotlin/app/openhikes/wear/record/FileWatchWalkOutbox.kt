package app.openhikes.wear.record

import android.content.Context
import app.openhikes.core.common.watch.WaitingWalk
import app.openhikes.core.common.watch.WatchWalkCodec
import app.openhikes.core.common.watch.WatchWalkOutbox
import app.openhikes.core.common.watch.WatchWalkPayload
import app.openhikes.core.common.watch.putWatchWalk
import app.openhikes.core.model.WatchWalk
import app.openhikes.core.model.WatchWalkRejection
import app.openhikes.core.model.WatchWalkRetryCount
import app.openhikes.core.model.WatchWalkTransfer
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.DataInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.HexFormat
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [WatchWalkOutbox] as one file a walk in the app's no-backup files, named by when the walk began
 * and its id so the oldest goes first, each holding the walk as [WatchWalkCodec] encodes it.
 * Written to a temporary file, synced, and renamed into place. A rejected walk has a
 * small file beside it saying so, and one the background retry tried has another holding its count
 * of attempts; both go with the walk.
 */
@Singleton
class FileWatchWalkOutbox internal constructor(private val directory: File, private val deleteFile: (File) -> Boolean) :
    WatchWalkOutbox {
    constructor(directory: File) : this(directory, File::delete)

    @Inject
    constructor(@ApplicationContext context: Context) : this(File(context.noBackupFilesDir, DIRECTORY))

    override fun waiting(): List<WaitingWalk> = entries()
        .groupBy { it.walk.walkId }
        .values
        .mapNotNull { it.selected()?.walk }
        .sortedWith(compareBy<WaitingWalk> { it.startedAtEpochMillis }.thenBy { it.walkId })

    override fun read(walkId: String): ByteArray? = readForTransfer(walkId)?.let { it.bytes ?: byteArrayOf() }

    override fun readForTransfer(walkId: String): WatchWalkPayload? = entries(walkId).selected()?.file?.readPayload()

    override fun put(walk: WatchWalk): String = synchronized(WRITE_LOCK) {
        putWatchWalk(
            walk = walk,
            readExisting = ::read,
            writeWalk = { toWrite, replacing -> writeWalkFile(toWrite, clearSidecars = replacing) }
        )
    }

    override fun remove(walkId: String) {
        synchronized(WRITE_LOCK) {
            entries(walkId).forEach { deleteWalk(it.file) }
            deleteFile(sidecar(walkId, REJECTED_SUFFIX))
            deleteFile(sidecar(walkId, RETRIES_SUFFIX))
        }
    }

    override fun removeIfUnchanged(walkId: String, digest: String): Boolean = synchronized(WRITE_LOCK) {
        val versions = entries(walkId)
        val file = versions.selected()?.file ?: return@synchronized false
        if (file.readPayload().digest != digest) return@synchronized false

        deleteWalk(file)
        // The sidecars are named by id, but may belong to a surviving version.
        if (versions.size == 1 || rejection(walkId)?.digest == digest) deleteFile(sidecar(walkId, REJECTED_SUFFIX))
        if (versions.size == 1 || retryCount(walkId)?.digest == digest) deleteFile(sidecar(walkId, RETRIES_SUFFIX))
        true
    }

    private fun deleteWalk(file: File) {
        if (!deleteFile(file) && file.exists()) throw IOException("The walk could not be removed")
    }

    override fun rejection(walkId: String): WatchWalkRejection? {
        val lines = runCatching { sidecar(walkId, REJECTED_SUFFIX).readLines() }.getOrNull() ?: return null
        val digest = lines.getOrNull(0)
        val source = lines.getOrNull(1)
        val phoneVersion = source?.toLongOrNull()
        val watchVersion = lines.getOrNull(2)?.toLongOrNull()
        val knownSource = source == LOCAL || phoneVersion != null
        return if (digest != null && knownSource && watchVersion != null) {
            WatchWalkRejection(digest, phoneVersion, watchVersion)
        } else {
            null
        }
    }

    override fun markRejected(walkId: String, rejection: WatchWalkRejection) {
        if (entries(walkId).isEmpty()) return
        val source = rejection.phoneVersion?.toString() ?: LOCAL
        val text = listOf(rejection.digest, source, rejection.watchVersion).joinToString("\n")
        writeAtomicBytes(sidecar(walkId, REJECTED_SUFFIX), text.encodeToByteArray())
    }

    override fun clearRejection(walkId: String) {
        sidecar(walkId, REJECTED_SUFFIX).delete()
    }

    override fun retryCount(walkId: String): WatchWalkRetryCount? {
        val lines = runCatching { sidecar(walkId, RETRIES_SUFFIX).readLines() }.getOrNull() ?: return null
        val digest = lines.getOrNull(0)
        val attempts = lines.getOrNull(1)?.toIntOrNull()
        return if (digest != null && attempts != null) WatchWalkRetryCount(digest, attempts) else null
    }

    override fun markRetryCount(walkId: String, count: WatchWalkRetryCount) {
        if (entries(walkId).isEmpty()) return
        writeAtomicBytes(sidecar(walkId, RETRIES_SUFFIX), "${count.digest}\n${count.attempts}".encodeToByteArray())
    }

    private fun writeWalkFile(walk: WatchWalk, clearSidecars: Boolean) {
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("No outbox directory")
        val target = File(directory, "${walk.startedAtEpochMillis}$SEPARATOR${walk.id}$SUFFIX")
        // A rename onto the same name already replaces one version. A repair under a new
        // name supersedes only the one we read, never every other file sharing its id.
        val old = if (target.exists()) null else entries(walk.id).selected()?.file
        writeAtomicBytes(target, WatchWalkCodec.encode(walk), tempName = "${walk.id}.tmp")
        if (old != null && old.exists() && !old.delete()) {
            throw IOException("The replaced walk could not be removed")
        }
        if (clearSidecars) {
            sidecar(walk.id, REJECTED_SUFFIX).delete()
            sidecar(walk.id, RETRIES_SUFFIX).delete()
        }
        try {
            FileChannel.open(directory.toPath(), StandardOpenOption.READ).use { it.force(true) }
        } catch (_: IOException) {
            // Not every file system lets a directory be synced; the rename is still atomic.
        }
    }

    private fun entries(walkId: String? = null): List<WalkFile> {
        if (!directory.exists()) return emptyList()
        if (!directory.isDirectory) throw IOException("Outbox path is not a directory")
        val files = directory.listFiles() ?: throw IOException("Outbox directory could not be listed")
        return files.mapNotNull { file ->
            val walk = parse(file.name) ?: return@mapNotNull null
            if (walkId != null && walk.walkId != walkId) return@mapNotNull null
            WalkFile(file, walk.copy(byteCount = file.length()))
        }
    }

    /** The small file beside [walkId]'s walk ending in [suffix]. */
    private fun sidecar(walkId: String, suffix: String) = File(directory, "$walkId$suffix")

    private companion object {
        const val DIRECTORY = "walks"
        const val SEPARATOR = "_"
        const val SUFFIX = ".walk"

        /** Beside a walk, its rejection by the phone or the watch. */
        const val REJECTED_SUFFIX = ".rejected"
        const val LOCAL = "local"

        /** Beside a walk, the background attempts spent on it. */
        const val RETRIES_SUFFIX = ".retries"

        /**
         * Held by every write that replaces or deletes a walk, so the phone's answer for one version
         * ([removeIfUnchanged]) never deletes the version a Save put in its place meanwhile.
         */
        val WRITE_LOCK = Any()

        fun parse(name: String): WaitingWalk? {
            if (!name.endsWith(SUFFIX)) return null
            val stem = name.removeSuffix(SUFFIX)
            val startedAt = stem.substringBefore(SEPARATOR).toLongOrNull()
            val walkId = stem.substringAfter(SEPARATOR, missingDelimiterValue = "")
            return if (startedAt != null && WatchWalk.isValidId(walkId)) WaitingWalk(walkId, startedAt) else null
        }
    }
}

private class WalkFile(val file: File, val walk: WaitingWalk)

/**
 * A replacement interrupted after the rename can leave several files under one id. List, read
 * and remove the same one. Prefer the fullest matching walk, breaking ties oldest first. Only
 * competing in-range files need decoding, so a listing never hashes an oversized file.
 */
private fun List<WalkFile>.selected(): WalkFile? {
    if (size <= 1) return firstOrNull()
    val ordered = sortedWith(compareBy<WalkFile> { it.walk.startedAtEpochMillis }.thenBy { it.file.name })
    val candidates = ordered.filterNot { it.walk.invalidSize }
    return candidates.maxByOrNull { candidate ->
        val walk = candidate.file.readPayload().bytes?.let(WatchWalkCodec::decode)
        walk?.takeIf { it.id == candidate.walk.walkId }?.points?.size ?: -1
    } ?: ordered.first()
}

/**
 * A rename cannot change the open file. Check its size on that same handle before allocating,
 * and stream oversized files so a later confirmed discard still checks every byte.
 */
private fun File.readPayload(): WatchWalkPayload = inputStream().use { input ->
    val size = input.channel.size()
    if (size <= WatchWalkTransfer.MAX_WALK_BYTES) {
        val bytes = ByteArray(size.toInt())
        DataInputStream(input).readFully(bytes)
        WatchWalkPayload(bytes)
    } else {
        val digest = MessageDigest.getInstance("SHA-256")
        DigestInputStream(input, digest).transferTo(OutputStream.nullOutputStream())
        WatchWalkPayload(HexFormat.of().formatHex(digest.digest()), bytes = null)
    }
}

/** Writes [bytes] to [target] through a synced temporary file, so it is there whole or not at all. */
private fun writeAtomicBytes(target: File, bytes: ByteArray, tempName: String = "${target.name}.tmp") {
    val temporary = File(target.parentFile, tempName)
    try {
        FileOutputStream(temporary).use { out ->
            out.write(bytes)
            out.fd.sync()
        }
        if (!temporary.renameTo(target)) throw IOException("${target.name} could not be put in place")
    } finally {
        temporary.delete()
    }
}
