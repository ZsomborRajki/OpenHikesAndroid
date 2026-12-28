package app.openhikes.wear.record

import android.content.Context
import app.openhikes.core.common.watch.WaitingWalk
import app.openhikes.core.common.watch.WatchWalkCodec
import app.openhikes.core.common.watch.WatchWalkOutbox
import app.openhikes.core.common.watch.WatchWalkPayload
import app.openhikes.core.common.watch.WatchWalkRefusals
import app.openhikes.core.common.watch.WatchWalkVersion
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

    private val markers = Markers()
    private val pointCounts = DuplicatePointCounts()

    override fun waiting(refusals: WatchWalkRefusals): List<WaitingWalk> = entries()
        .groupBy { it.walk.walkId }
        .values
        .map { versions -> checkNotNull(versions.forTransfer(refusals)).walk }
        .sortedWith(compareBy<WaitingWalk> { it.startedAtEpochMillis }.thenBy { it.walkId })

    override fun read(walkId: String): ByteArray? = entries(walkId).selected(requireAllReadable = true)
        ?.file?.readPayload()?.let { it.bytes ?: byteArrayOf() }

    override fun readForTransfer(walkId: String, refusals: WatchWalkRefusals): WatchWalkPayload? =
        entries(walkId).forTransfer(refusals)?.file?.readPayload()

    private fun List<WalkFile>.forTransfer(refusals: WatchWalkRefusals): WalkFile? = selected { walk, version ->
        refusals.holds(version, rejection(walk.walkId, walk.entryKey))
    }

    override fun put(walk: WatchWalk): String = synchronized(WRITE_LOCK) {
        putWatchWalk(
            walk = walk,
            readExisting = ::read,
            canReplace = { candidate ->
                val destination = File(directory, candidate.fileName())
                !destination.exists() || entries(candidate.id).selected(requireAllReadable = true)?.file == destination
            },
            writeWalk = { toWrite, _ -> writeWalkFile(toWrite) }
        )
    }

    override fun remove(walkId: String) {
        synchronized(WRITE_LOCK) {
            entries(walkId).forEach {
                deleteWalk(it.file)
                markers.clear(it.file.name)
            }
            markers.clear(walkId)
        }
    }

    override fun removeIfUnchanged(walkId: String, version: WatchWalkVersion, refusals: WatchWalkRefusals): Boolean =
        synchronized(WRITE_LOCK) {
            val versions = entries(walkId)
            val file = versions.forTransfer(refusals)?.file ?: return@synchronized false
            if (file.name != version.entryKey || file.readPayload().version != version) return@synchronized false
            deleteWalk(file)
            markers.clear(file.name)
            if (versions.size == 1) markers.clear(walkId)
            true
        }

    private fun deleteWalk(file: File) {
        if (!deleteFile(file) && file.exists()) throw IOException("The walk could not be removed")
    }

    override fun rejection(walkId: String, entryKey: String?): WatchWalkRejection? {
        val lines = markers.read(walkId, entryKey, REJECTED_SUFFIX) ?: return null
        return parseRejection(lines)
    }

    override fun markRejected(walkId: String, rejection: WatchWalkRejection, entryKey: String?) {
        val source = rejection.phoneVersion?.toString() ?: LOCAL
        markers.write(walkId, entryKey, REJECTED_SUFFIX, rejection.digest, "$source\n${rejection.watchVersion}")
    }

    override fun clearRejections(which: (WatchWalkRejection) -> Boolean) {
        // Both legacy id markers and per-file markers carry the phone version. No walk reads or
        // migration needed, even for a sibling that will become visible only after a receipt.
        synchronized(WRITE_LOCK) {
            directory.listFiles().orEmpty().forEach { marker ->
                if (!marker.name.endsWith(REJECTED_SUFFIX)) return@forEach
                val key = marker.name.removeSuffix(REJECTED_SUFFIX)
                if (!WatchWalk.isValidId(key) && parse(key) == null) return@forEach
                val rejection = runCatching { parseRejection(marker.readLines()) }.getOrNull()
                if (rejection != null && which(rejection)) marker.delete()
            }
        }
    }

    override fun retryCount(walkId: String, entryKey: String?): WatchWalkRetryCount? {
        val lines = markers.read(walkId, entryKey, RETRIES_SUFFIX) ?: return null
        val digest = lines.getOrNull(0)
        val attempts = lines.getOrNull(1)?.toIntOrNull()
        return if (digest != null && attempts != null) WatchWalkRetryCount(digest, attempts) else null
    }

    override fun markRetryCount(walkId: String, count: WatchWalkRetryCount, entryKey: String?) {
        markers.write(walkId, entryKey, RETRIES_SUFFIX, count.digest, count.attempts.toString())
    }

    private fun writeWalkFile(walk: WatchWalk) {
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("No outbox directory")
        val target = File(directory, walk.fileName())
        val versions = entries(walk.id)
        val old = versions.selected(requireAllReadable = true)?.file
        if (target.exists() && target != old) throw IOException("Another walk occupies the destination")
        writeAtomicBytes(target, WatchWalkCodec.encode(walk), tempName = "${walk.id}.tmp")
        if (old != null && old != target) deleteWalk(old)
        if (old != null) markers.clear(old.name)
        if (versions.size <= 1) markers.clear(walk.id)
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
            WalkFile(file, walk.copy(byteCount = file.length()), pointCounts)
        }
    }

    /** Each file owns its rejection and retry count, including after interrupted replacements. */
    private inner class Markers {
        fun clear(key: String) {
            deleteFile(sidecar(key, REJECTED_SUFFIX))
            deleteFile(sidecar(key, RETRIES_SUFFIX))
        }

        private fun entry(walkId: String, entryKey: String?, digest: String? = null): File? {
            if (entryKey == null) {
                val versions = entries(walkId)
                return if (digest == null || versions.size <= 1) {
                    versions.forTransfer(WatchWalkRefusals.OnDisk)?.file
                } else {
                    // Without a captured key, only an unambiguous digest identifies the intended file.
                    versions.singleOrNull { it.file.readPayload().digest == digest }?.file
                }
            }
            return File(directory, entryKey).takeIf {
                it.name == entryKey && parse(entryKey)?.walkId == walkId && it.exists()
            }
        }

        /** Old releases shared one marker per id. Only its matching bytes inherit it. */
        private fun legacyMarker(walkId: String, file: File, suffix: String): File? {
            val legacy = sidecar(walkId, suffix)
            if (!legacy.exists()) return null
            return legacy.takeIf { it.readLines().firstOrNull() == file.readPayload().digest }
        }

        fun read(walkId: String, entryKey: String?, suffix: String): List<String>? = runCatching {
            synchronized(WRITE_LOCK) {
                val file = entry(walkId, entryKey) ?: return null
                val current = sidecar(file.name, suffix)
                if (current.exists()) return current.readLines()
                // Migrate once so a listing need not repeatedly hash a large legacy entry.
                val legacy = legacyMarker(walkId, file, suffix) ?: return null
                if (legacy.renameTo(current)) current.readLines() else legacy.readLines()
            }
        }.getOrNull()

        fun write(walkId: String, entryKey: String?, suffix: String, digest: String, text: String) {
            synchronized(WRITE_LOCK) {
                val file = entry(walkId, entryKey, digest) ?: return
                val marker = sidecar(file.name, suffix)
                // A late answer must not replace a marker already written for a repair at the same path.
                val competing = marker.exists() && marker.readLines().firstOrNull() != digest
                if (competing && file.readPayload().digest != digest) return
                writeAtomicBytes(marker, "$digest\n$text".encodeToByteArray())
            }
        }

        /** The small file beside [walkId]'s walk ending in [suffix]. */
        private fun sidecar(walkId: String, suffix: String) = File(directory, "$walkId$suffix")
    }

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

        fun parseRejection(lines: List<String>): WatchWalkRejection? {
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

        fun WatchWalk.fileName() = "$startedAtEpochMillis$SEPARATOR$id$SUFFIX"

        fun parse(name: String): WaitingWalk? {
            if (!name.endsWith(SUFFIX)) return null
            val stem = name.removeSuffix(SUFFIX)
            val startedAt = stem.substringBefore(SEPARATOR).toLongOrNull()
            val walkId = stem.substringAfter(SEPARATOR, missingDelimiterValue = "")
            return if (startedAt != null && WatchWalk.isValidId(walkId)) {
                WaitingWalk(walkId, startedAt, entryKey = name)
            } else {
                null
            }
        }
    }
}

private class WalkFile(val file: File, val walk: WaitingWalk, val pointCounts: DuplicatePointCounts)

/**
 * Relisting after each receipt should not inflate every duplicate again. Keep only the point
 * count for a few exact versions. Always reread the bytes, even after a same-size repair.
 */
private class DuplicatePointCounts {
    private val counts = linkedMapOf<WatchWalkVersion, Int>()

    fun count(walkId: String, payload: WatchWalkPayload): Int {
        synchronized(counts) { counts[payload.version]?.let { return it } }
        val walk = payload.bytes?.let(WatchWalkCodec::decode)
        val count = walk?.takeIf { it.id == walkId }?.points?.size ?: -1
        synchronized(counts) {
            counts[payload.version] = count
            if (counts.size > MAX_ENTRIES) counts.remove(counts.keys.first())
        }
        return count
    }

    private companion object {
        const val MAX_ENTRIES = 16
    }
}

/**
 * A replacement interrupted after the rename can leave several files under one id. List, read
 * and remove the same one. Prefer the fullest matching walk still eligible for transfer, breaking
 * ties oldest first. Once all are refused, show the fullest for confirmed discard. Only
 * competing in-range files need decoding. A transfer can skip an unreadable sibling, but Save
 * and journal recovery need the complete picture before deciding which walk is already kept.
 */
private fun List<WalkFile>.selected(
    requireAllReadable: Boolean = false,
    refused: (WaitingWalk, WatchWalkVersion) -> Boolean = { _, _ -> false }
): WalkFile? {
    val ordered = sortedWith(compareBy<WalkFile> { it.walk.startedAtEpochMillis }.thenBy { it.file.name })
    val candidates = ordered.filterNot { it.walk.invalidSize }
    if (candidates.size <= 1) return candidates.firstOrNull() ?: ordered.firstOrNull()
    val readable = candidates.mapNotNull { candidate ->
        try {
            val payload = candidate.file.readPayload()
            val points = candidate.pointCounts.count(candidate.walk.walkId, payload)
            RankedWalk(candidate, points, refused(candidate.walk, payload.version))
        } catch (failure: IOException) {
            if (requireAllReadable) throw failure
            null
        }
    }
    val ranking = compareBy<RankedWalk> { !it.refused }.thenBy { it.points }
    return readable.maxWithOrNull(ranking)?.entry ?: candidates.first()
}

private class RankedWalk(val entry: WalkFile, val points: Int, val refused: Boolean)

/**
 * A rename cannot change the open file. Check its size on that same handle before allocating,
 * and stream oversized files so a later confirmed discard still checks every byte.
 */
private fun File.readPayload(): WatchWalkPayload = inputStream().use { input ->
    val size = input.channel.size()
    if (size <= WatchWalkTransfer.MAX_WALK_BYTES) {
        val bytes = ByteArray(size.toInt())
        DataInputStream(input).readFully(bytes)
        WatchWalkPayload(name, bytes)
    } else {
        val digest = MessageDigest.getInstance("SHA-256")
        DigestInputStream(input, digest).transferTo(OutputStream.nullOutputStream())
        WatchWalkPayload(name, HexFormat.of().formatHex(digest.digest()), bytes = null)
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
