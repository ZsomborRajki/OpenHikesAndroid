package app.openhikes.core.common.pmtiles

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption

/**
 * Random-access byte source underlying a [PMTilesArchive] (local `FileChannel`, in-memory buffer,
 * or HTTP Range reader).
 */
interface PMTilesByteReader : Closeable {
    val size: Long

    /**
     * Reads exactly [length] bytes starting at [offset], throwing [PMTilesException.Truncated] if
     * the range exceeds [size] or cannot be satisfied completely.
     */
    fun read(offset: Long, length: Int): ByteArray
}

/**
 * Thread-safe positional [PMTilesByteReader] backed by a local read-only [FileChannel].
 */
class FileChannelPMTilesByteReader(file: File) : PMTilesByteReader {
    private val channel: FileChannel = FileChannel.open(file.toPath(), StandardOpenOption.READ)
    override val size: Long = channel.size()

    override fun read(offset: Long, length: Int): ByteArray {
        if (offset < 0L || length < 0 || !fitsInSize(offset, length.toLong(), size)) {
            throw PMTilesException.Truncated()
        }
        val result = ByteArray(length)
        val buffer = ByteBuffer.wrap(result)
        var position = offset
        while (buffer.hasRemaining()) {
            val readCount = readChunk(buffer, position)
            if (readCount <= 0) throw PMTilesException.Truncated()
            position += readCount
        }
        return result
    }

    private fun readChunk(buffer: ByteBuffer, position: Long): Int = try {
        channel.read(buffer, position)
    } catch (ex: IOException) {
        throw PMTilesException.Truncated("Failed reading PMTiles file: ${ex.message}", ex)
    }

    override fun close() {
        channel.close()
    }
}

/**
 * Random-access PMTiles v3 reader safe for concurrent map render threads.
 *
 * Reads the 127-byte header and root directory on open (in a single initial read when they fit in
 * 16 KiB), caches up to [MAX_KEPT_LEAF_DIRECTORIES] decoded leaf directories in FIFO order, and
 * validates every section and entry range before reading bytes.
 */
class PMTilesArchive private constructor(
    private val reader: PMTilesByteReader,
    val header: PMTilesHeader,
    private val rootEntries: List<PMTilesEntry>
) : Closeable {
    // Opening must fail before an installer replaces a working map, even with a readable root.
    private val decodeTile = PMTilesGzip.decoderFor(header.tileCompression)
    private val lock = Any()
    private val leafCache = LinkedHashMap<LeafRange, List<PMTilesEntry>>()

    private data class LeafRange(val offset: Long, val length: Int)

    /**
     * Returns the unpacked tile bytes at `(z, x, y)`, or `null` when the archive does not contain it.
     */
    fun tile(z: Int, x: Int, y: Int): ByteArray? {
        val entry = findEntry(z, x, y) ?: return null
        val raw = reader.read(checkedAdd(header.tileDataOffset, entry.offset), entry.length.toInt())
        return decodeTile(raw)
    }

    /**
     * Checks directory membership at `(z, x, y)` without reading or decompressing tile bytes.
     */
    fun contains(z: Int, x: Int, y: Int): Boolean = findEntry(z, x, y) != null

    override fun close() {
        synchronized(lock) {
            leafCache.clear()
            reader.close()
        }
    }

    private fun findEntry(z: Int, x: Int, y: Int): PMTilesEntry? = if (!isValidCoordinate(z, x, y)) {
        null
    } else {
        searchDirectories(PMTilesTileId.id(z = z, x = x, y = y))
    }

    private fun isValidCoordinate(z: Int, x: Int, y: Int): Boolean {
        val zoomInRange = z in header.minimumZoom..header.maximumZoom && z <= PMTilesTileId.MAXIMUM_ZOOM
        if (!zoomInRange) return false
        val limit = 1L shl z
        return x.toLong() in 0L until limit && y.toLong() in 0L until limit
    }

    private fun searchDirectories(tileId: Long): PMTilesEntry? {
        var entries = rootEntries
        repeat(MAX_DIRECTORY_DEPTH) {
            val found = PMTilesDirectory.entryHolding(tileId, entries) ?: return null
            validateEntry(found)
            if (!found.isLeaf) return found
            entries = loadLeafDirectory(found)
        }
        throw PMTilesException.TooDeep()
    }

    private fun loadLeafDirectory(entry: PMTilesEntry): List<PMTilesEntry> {
        val range = LeafRange(checkedAdd(header.leafDirectoryOffset, entry.offset), entry.length.toInt())
        synchronized(lock) {
            leafCache[range]?.let { return it }
        }
        val raw = reader.read(range.offset, range.length)
        val unpacked = PMTilesGzip.unpack(raw, header.internalCompression)
        val decoded = PMTilesDirectory.decode(unpacked)
        synchronized(lock) {
            leafCache[range] = decoded
            if (leafCache.size > MAX_KEPT_LEAF_DIRECTORIES) {
                val oldestKey = leafCache.keys.first()
                leafCache.remove(oldestKey)
            }
        }
        return decoded
    }

    // The sections themselves were checked against the file on open. Check each pointer
    // before even a membership query or a cache hit can accept it.
    private fun validateEntry(entry: PMTilesEntry) {
        if (entry.offset < 0L || entry.length < 0L || entry.length > PMTilesGzip.MAX_BODY_BYTES.toLong()) {
            throw PMTilesException.Corrupt("PMTiles entry length out of bounds: ${entry.length}")
        }
        val sectionLength = if (entry.isLeaf) header.leafDirectoryLength else header.tileDataLength
        if (!fitsInSize(entry.offset, entry.length, sectionLength)) {
            throw PMTilesException.Corrupt("PMTiles entry exceeds its section")
        }
    }

    companion object {
        const val MAX_KEPT_LEAF_DIRECTORIES = 64
        const val MAX_DIRECTORY_DEPTH = 4

        fun open(file: File): PMTilesArchive {
            val reader = FileChannelPMTilesByteReader(file)
            var opened: PMTilesArchive? = null
            try {
                opened = open(reader)
                return opened
            } finally {
                if (opened == null) runCatching { reader.close() }
            }
        }

        fun open(reader: PMTilesByteReader): PMTilesArchive {
            val initialLength = minOf(reader.size, PMTilesHeader.ROOT_READ_BYTES.toLong()).toInt()
            if (initialLength < PMTilesHeader.BYTE_COUNT) throw PMTilesException.Truncated()
            val initialBytes = reader.read(0L, initialLength)
            val header = PMTilesHeader.parse(initialBytes)
            validateHeaderSections(header, reader.size)

            val rootEnd = checkedAdd(header.rootDirectoryOffset, header.rootDirectoryLength)
            val rootBytes = if (rootEnd <= initialBytes.size.toLong()) {
                initialBytes.copyOfRange(header.rootDirectoryOffset.toInt(), rootEnd.toInt())
            } else {
                if (header.rootDirectoryLength > PMTilesGzip.MAX_BODY_BYTES.toLong()) {
                    throw PMTilesException.Corrupt("Root directory exceeds maximum size")
                }
                reader.read(header.rootDirectoryOffset, header.rootDirectoryLength.toInt())
            }
            val unpackedRoot = PMTilesGzip.unpack(rootBytes, header.internalCompression)
            val rootEntries = PMTilesDirectory.decode(unpackedRoot)
            return PMTilesArchive(reader = reader, header = header, rootEntries = rootEntries)
        }

        private fun validateHeaderSections(header: PMTilesHeader, fileSize: Long) {
            val valid = fitsInSize(header.rootDirectoryOffset, header.rootDirectoryLength, fileSize) &&
                fitsInSize(header.leafDirectoryOffset, header.leafDirectoryLength, fileSize) &&
                fitsInSize(header.tileDataOffset, header.tileDataLength, fileSize) &&
                fitsInSize(header.metadataOffset, header.metadataLength, fileSize)
            if (!valid) throw PMTilesException.Truncated()
        }
    }
}

private fun fitsInSize(offset: Long, length: Long, totalSize: Long): Boolean {
    if (offset < 0L || length < 0L || totalSize < 0L) return false
    val end = offset.toULong() + length.toULong()
    val overflow = end < offset.toULong()
    return !overflow && end <= totalSize.toULong()
}

private fun checkedAdd(a: Long, b: Long): Long {
    if (a < 0L || b < 0L) throw PMTilesException.Corrupt("Negative PMTiles offset")
    val sum = a.toULong() + b.toULong()
    if (sum < a.toULong() || sum > Long.MAX_VALUE.toULong()) {
        throw PMTilesException.Corrupt("PMTiles offset overflow")
    }
    return sum.toLong()
}
