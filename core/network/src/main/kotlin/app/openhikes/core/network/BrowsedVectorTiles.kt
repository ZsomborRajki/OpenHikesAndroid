package app.openhikes.core.network

import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.storage.DirectoryRefetchableCache
import app.openhikes.core.common.storage.RefetchableCache
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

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
 * Reads and writes of the disk block: [VectorTileNetworkClient] makes them on the I/O dispatcher.
 */
@Singleton
class BrowsedVectorTiles internal constructor(
    directory: File,
    private val clock: OpenHikesClock,
    private val maxBytes: Long,
    private val trimAfterBytes: Long
) : RefetchableCache {
    @Inject
    constructor(
        @BrowsedVectorTilesDir directory: File,
        clock: OpenHikesClock
    ) : this(directory, clock, maxBytes = MAX_BYTES, trimAfterBytes = TRIM_AFTER_BYTES)

    private val files = CacheDirectory(directory, FILE_EXTENSION, clock)
    private val onDisk = DirectoryRefetchableCache(directory)

    /** Starts at the threshold, so a launch's first write trims what expired since the last. */
    private val writtenSinceTrim = AtomicLong(trimAfterBytes)
    private val memory = object : LinkedHashMap<String, ByteArray>(MEMORY_CAPACITY, LOAD_FACTOR, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ByteArray>?): Boolean =
            size > MEMORY_CAPACITY
    }

    /** The bytes held in memory for [url], empty for an empty tile, or `null`. */
    internal fun inMemory(url: String): ByteArray? = synchronized(memory) { memory[url] }

    internal fun holdInMemory(url: String, bytes: ByteArray) {
        synchronized(memory) { memory[url] = bytes }
    }

    /** The copy on disk under [name], from whichever archive, or `null` when there is none under seven days old. */
    internal fun read(name: String): StoredTile? {
        files.open()
        val file = files.file(name)
        return try {
            val age = clock.nowEpochMillis() - file.lastModified()
            // A clock set back a little makes a copy look newer than now, which it may well be.
            if (abs(age) > EXPIRY_MILLIS) null else StoredTile.decode(file.readBytes())
        } catch (_: IOException) {
            // No such file, or one cut short.
            null
        }
    }

    internal fun write(name: String, tile: StoredTile) {
        val encoded = tile.encode()
        if (!files.write(name, encoded)) return
        // An empty tile's few bytes still take a block of the disk.
        if (writtenSinceTrim.addAndGet(maxOf(encoded.size.toLong(), DISK_BLOCK_BYTES)) < trimAfterBytes) return
        writtenSinceTrim.set(0L)
        files.trim(maxFiles = MAX_FILES, maxBytes = maxBytes, maxAgeMillis = EXPIRY_MILLIS)
    }

    override suspend fun byteCount(): Long = onDisk.byteCount()

    override suspend fun hasEntries(): Boolean = onDisk.hasEntries()

    /**
     * Forgets the tiles in memory too. Left there they would go on being drawn without being
     * written again, and that ground would be blank at the next launch without a signal.
     */
    override suspend fun clear() {
        synchronized(memory) { memory.clear() }
        onDisk.clear()
    }

    /** One tile as it is on disk: [archiveName], the length of [bytes], and [bytes], empty for an empty tile. */
    internal class StoredTile(val archiveName: String, val bytes: ByteArray) {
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
            fun decode(encoded: ByteArray): StoredTile = DataInputStream(encoded.inputStream()).use { data ->
                val archiveName = data.readUTF()
                val size = data.readInt()
                if (size != data.available()) throw IOException("Expected $size bytes, found ${data.available()}")
                StoredTile(archiveName, data.readBytes())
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
