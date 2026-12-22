package app.openhikes.core.network

import app.openhikes.core.common.OpenHikesClock
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/**
 * One flat directory of files a network source keeps and can fetch again, each named
 * `<name><extension>`: the elevation, trail cell, routing graph, place and hiking-route squares, the
 * Overpass trails, the Commons photo descriptions, and the map tiles browsed.
 *
 * A file is written to a temporary file of its own, `<name><extension>.<random>.tmp`, and renamed
 * into place, so a reader never opens half a file, and two writers of one file (two fetches under
 * different archive names, or two caches over one directory) never write into each other's: the
 * last rename wins whole. [beforeMoveIntoPlace] runs with a written temporary file just before its
 * rename; only tests pass it, to put a second writer exactly there. [disk] makes the listings,
 * looks and removals of the sweep and the trim; only tests pass one, to count them and to put a
 * rival trim between a listing and a removal.
 *
 * A process killed between the write and the rename leaves its temporary file behind, which no
 * limit counts. Such a leftover is removed when the directory is first opened and every time it is
 * trimmed, once it was last changed more than [LEFTOVER_AFTER_MILLIS] ago by the app's clock. A
 * write sets its temporary file's time to now just before the rename, and a whole write takes
 * milliseconds, so that age tells a leftover from a write under way whoever is writing: another
 * fetch, another instance over the same directory, or another process, with nothing shared between
 * them but the directory. A clock set forward by more than that in the middle of a write costs at
 * most that one write, whose rename then finds no file and keeps nothing.
 */
internal class CacheDirectory(
    private val directory: File,
    private val extension: String,
    private val clock: OpenHikesClock,
    private val beforeMoveIntoPlace: (File) -> Unit = {},
    private val disk: CacheDisk = SystemCacheDisk
) {
    private val opened = AtomicBoolean(false)

    /** The file kept under [name], whether or not it is there. */
    fun file(name: String): File = File(directory, "$name$extension")

    /**
     * Removes leftover temporary files the first time it is called, and nothing after. Every read
     * calls it, off the main thread, so a cache that is only read, as offline, is swept too.
     */
    fun open() {
        if (opened.compareAndSet(false, true)) removeLeftovers(disk.list(directory).orEmpty())
    }

    /** Writes [bytes] whole as the file kept under [name], last changed now; `false` when it could not. */
    fun write(name: String, bytes: ByteArray): Boolean {
        val target = file(name)
        val temporary = File(directory, "${target.name}.${UUID.randomUUID()}$TEMPORARY_SUFFIX")
        val written = runCatching {
            directory.mkdirs()
            Files.newOutputStream(temporary.toPath(), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)
                .use { out -> out.write(bytes) }
            temporary.setLastModified(clock.nowEpochMillis())
            beforeMoveIntoPlace(temporary)
            moveIntoPlace(temporary, target)
        }
        if (written.isFailure) temporary.delete()
        return written.isSuccess
    }

    /**
     * Keeps no more than [maxFiles] files and [maxBytes] bytes, letting the ones written longest ago
     * go first (by name between files written at the same time), none written more than
     * [maxAgeMillis] ago (or, by a clock set back since, ahead), and removes leftover temporary
     * files.
     *
     * It lists the directory once and looks at each kept file and each temporary file at most once.
     * With no byte or age limit, a directory holding no more names than [maxFiles] cannot be over
     * it, so no kept file is looked at. Trims may overlap: two fetches' writes, or two instances over one
     * directory. A file listed here that another trim has removed since counts as removed, so
     * overlapping trims together take the directory down to its limits and never under them.
     */
    fun trim(maxFiles: Int, maxBytes: Long = Long.MAX_VALUE, maxAgeMillis: Long = Long.MAX_VALUE) {
        val entries = disk.list(directory) ?: return
        removeLeftovers(entries)
        val named = entries.filter { it.name.endsWith(extension) }
        val limitsBytes = maxBytes != Long.MAX_VALUE
        if (!limitsBytes && maxAgeMillis == Long.MAX_VALUE && named.size <= maxFiles) return
        val kept = named.mapNotNull { file ->
            disk.attributes(file)?.takeIf { it.isRegularFile }
                ?.let { KeptFile(file, lastModified = it.lastModifiedTime().toMillis(), length = it.size()) }
        }.sortedWith(compareBy<KeptFile> { it.lastModified }.thenBy { it.file.name })
        var count = kept.size
        var bytes = if (limitsBytes) kept.sumOf { it.length } else 0L
        val now = clock.nowEpochMillis()
        for (oldest in kept) {
            val isWithinLimits = count <= maxFiles && bytes <= maxBytes
            if (isWithinLimits && abs(now - oldest.lastModified) <= maxAgeMillis) continue
            if (disk.remove(oldest.file)) {
                count -= 1
                bytes -= oldest.length
            }
        }
    }

    private fun removeLeftovers(entries: Array<out File>) {
        val now = clock.nowEpochMillis()
        for (entry in entries) {
            if (!entry.name.endsWith(TEMPORARY_SUFFIX)) continue
            val attributes = disk.attributes(entry)
            if (attributes != null &&
                attributes.isRegularFile &&
                now - attributes.lastModifiedTime().toMillis() > LEFTOVER_AFTER_MILLIS
            ) {
                disk.remove(entry)
            }
        }
    }

    private fun moveIntoPlace(temporary: File, target: File) {
        try {
            Files.move(
                temporary.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private class KeptFile(val file: File, val lastModified: Long, val length: Long)

    companion object {
        /** How long a temporary file is left for the write that may own it. */
        const val LEFTOVER_AFTER_MILLIS = 60L * 60L * 1000L
        private const val TEMPORARY_SUFFIX = ".tmp"
    }
}
