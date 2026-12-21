package app.openhikes.core.network

import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.storage.DirectoryRefetchableCache
import app.openhikes.core.common.storage.RefetchableCache
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The OpenHikes map's tiles the hiker has looked at, so that ground draws again with no signal: the
 * last [MEMORY_CAPACITY] in memory, and all of them in the app's cache directory, which Android may
 * clear.
 *
 * - **Kept seven days**, as long as iOS keeps the tiles it browsed. A tile older than
 *   [EXPIRY_MILLIS] is never answered, and its file goes at the next trim. What a hiker needs for
 *   longer is a downloaded country's or *Auto-Save Tiles*', which are stored apart and never expire.
 * - **Bounded** to [MAX_BYTES] and [MAX_FILES], the tiles fetched longest ago going first. A trim
 *   looks at every file, so it runs at the first write of a launch and then each time
 *   [TRIM_AFTER_BYTES] more have been written, not at every one.
 * - **One copy of each tile, named by its place alone**, with the archive it came from inside. A
 *   planet archive never changes under its name, so a copy from the archive in use is what the
 *   server would answer. The server moves to a new archive about once a week, and an older one's
 *   copy is still the ground the hiker saw: [VectorTileNetworkClient] draws it when it cannot fetch
 *   the new one.
 * - **An empty tile is kept too.** It is the server's answer for ground it has nothing on, and
 *   without it that ground would count as missing once the signal drops.
 *
 * One writer at a time: a write with the trim it sets off, or a clear. So a trim never removes a file
 * written since it listed the directory. A load notes [clears] before it reads or asks for anything,
 * and what it brings back after a later clear is drawn but not kept.
 *
 * Reads and writes of the disk block: [VectorTileNetworkClient] makes them on the I/O dispatcher.
 */
@Singleton
class BrowsedVectorTiles internal constructor(
    directory: File,
    private val clock: OpenHikesClock,
    private val maxBytes: Long,
    private val trimAfterBytes: Long,
    disk: CacheDisk = SystemCacheDisk
) : RefetchableCache {
    @Inject
    constructor(
        @BrowsedVectorTilesDir directory: File,
        clock: OpenHikesClock
    ) : this(directory, clock, maxBytes = MAX_BYTES, trimAfterBytes = TRIM_AFTER_BYTES)

    private val files = CacheDirectory(directory, FILE_EXTENSION, clock, disk = disk)
    private val onDisk = DirectoryRefetchableCache(directory)

    /** Held by whoever changes the disk. */
    private val writing = Mutex()

    /** Starts at the threshold, so a launch's first write trims what expired since the last. */
    private var writtenSinceTrim = trimAfterBytes
    private val memory = object : LinkedHashMap<String, StoredTile>(MEMORY_CAPACITY, LOAD_FACTOR, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, StoredTile>?): Boolean =
            size > MEMORY_CAPACITY
    }

    /** How often the cache was cleared, changed together with [memory]. */
    private var clearCount = 0

    /** What a load passes to [holdInMemory] and [write], read before it looks for its tile. */
    internal fun clears(): Int = synchronized(memory) { clearCount }

    /** The bytes held in memory for [url], empty for an empty tile, or `null` without any under seven days old. */
    internal fun inMemory(url: String): ByteArray? = synchronized(memory) { memory[url] }
        ?.takeUnless { isExpired(it.fetchedAtMillis) }?.bytes

    /** Holds [tile] under [url], unless the cache was cleared since [clearsBefore] was read. */
    internal fun holdInMemory(url: String, tile: StoredTile, clearsBefore: Int) {
        synchronized(memory) { if (clearsBefore == clearCount) memory[url] = tile }
    }

    /** The copy on disk under [name], from whichever archive, or `null` when there is none under seven days old. */
    internal fun read(name: String): StoredTile? {
        files.open()
        val file = files.file(name)
        return try {
            val fetchedAt = file.lastModified()
            if (isExpired(fetchedAt)) null else StoredTile.decode(file.readBytes(), fetchedAt)
        } catch (_: IOException) {
            // No such file, or one cut short.
            null
        }
    }

    /**
     * Keeps [tile] on disk under [name], unless the cache was cleared since [clearsBefore] was read or its
     * archive is no longer the one in use: a slow answer from an older archive would otherwise
     * replace the tile the one in use has given since.
     */
    internal suspend fun write(name: String, tile: StoredTile, clearsBefore: Int, isArchiveInUse: () -> Boolean) {
        val encoded = tile.encode()
        writing.withLock {
            if (clearsBefore != clears() || !isArchiveInUse() || !files.write(name, encoded)) return
            // An empty tile's few bytes still take a block of the disk.
            writtenSinceTrim += maxOf(encoded.size.toLong(), DISK_BLOCK_BYTES)
            if (writtenSinceTrim < trimAfterBytes) return
            writtenSinceTrim = 0L
            files.trim(maxFiles = MAX_FILES, maxBytes = maxBytes, maxAgeMillis = EXPIRY_MILLIS)
        }
    }

    /** By how far from now it was fetched: a clock set back a little makes a tile look newer than now. */
    private fun isExpired(fetchedAtMillis: Long): Boolean =
        abs(clock.nowEpochMillis() - fetchedAtMillis) > EXPIRY_MILLIS

    override suspend fun byteCount(): Long = onDisk.byteCount()

    override suspend fun hasEntries(): Boolean = onDisk.hasEntries()

    /**
     * Forgets the tiles in memory too. Left there they would go on being drawn without being
     * written again, and that ground would be blank at the next launch without a signal.
     */
    override suspend fun clear() {
        writing.withLock {
            synchronized(memory) {
                clearCount++
                memory.clear()
            }
            onDisk.clear()
        }
    }

    /**
     * One tile, whose [bytes] are empty for an empty tile. On disk it is [archiveName], the length of
     * [bytes], and [bytes]; [fetchedAtMillis] is the file's own time.
     */
    internal class StoredTile(val archiveName: String, val bytes: ByteArray, val fetchedAtMillis: Long) {
        fun encode(): ByteArray = ByteArrayOutputStream(bytes.size + HEADER_ALLOWANCE).also { out ->
            DataOutputStream(out).use { data ->
                data.writeUTF(archiveName)
                data.writeInt(bytes.size)
                data.write(bytes)
            }
        }.toByteArray()

        companion object {
            private const val HEADER_ALLOWANCE = 64

            /** Throws [IOException] on a file cut short, as one written just before a power loss can be. */
            fun decode(encoded: ByteArray, fetchedAtMillis: Long): StoredTile =
                DataInputStream(encoded.inputStream()).use { data ->
                    val archiveName = data.readUTF()
                    val size = data.readInt()
                    if (size != data.available()) throw IOException("Expected $size bytes, found ${data.available()}")
                    StoredTile(archiveName, data.readBytes(), fetchedAtMillis)
                }
        }
    }

    companion object {
        const val CACHE_DIR_NAME = "browsed_vector_tiles"
        const val EXPIRY_MILLIS = 7L * 24L * 60L * 60L * 1000L

        /** Some two thousand tiles of a detailed map: a region looked over closely, with its extras. */
        const val MAX_BYTES = 200L * 1024L * 1024L
        internal const val MAX_FILES = 10_000
        internal const val TRIM_AFTER_BYTES = MAX_BYTES / 10L
        internal const val MEMORY_CAPACITY = 128
        internal const val FILE_EXTENSION = ".ohvt"
        private const val DISK_BLOCK_BYTES = 4_096L
        private const val LOAD_FACTOR = 0.75f
    }
}
