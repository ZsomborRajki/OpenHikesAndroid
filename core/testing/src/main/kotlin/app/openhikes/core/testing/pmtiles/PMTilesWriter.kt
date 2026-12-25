package app.openhikes.core.testing.pmtiles

import app.openhikes.core.common.pmtiles.PMTilesCompression
import app.openhikes.core.common.pmtiles.PMTilesDirectory
import app.openhikes.core.common.pmtiles.PMTilesEntry
import app.openhikes.core.common.pmtiles.PMTilesGzip
import app.openhikes.core.common.pmtiles.PMTilesHeader
import app.openhikes.core.common.pmtiles.PMTilesTileId
import java.io.ByteArrayOutputStream

/**
 * Deterministic PMTiles v3 writer used for generating test archives and verifying round-trips.
 */
object PMTilesWriter {
    private const val INITIAL_LEAF_ENTRIES = 4_096

    data class TileSpec(val z: Int, val x: Int, val y: Int, val payload: ByteArray, val runLength: Long = 1L)

    fun buildArchive(
        tiles: List<TileSpec>,
        metadataJson: ByteArray = "{}".encodeToByteArray(),
        compressInternal: Boolean = false,
        compressTiles: Boolean = true,
        forceLeafSize: Int? = null
    ): ByteArray {
        val packed = encodeTiles(tiles, compressTiles)
        val (rootBytes, leafBytes) = layoutDirectories(packed.entries, compressInternal, forceLeafSize)
        val encodedMeta = if (compressInternal) PMTilesGzip.compress(metadataJson) else metadataJson
        val rootOffset = PMTilesHeader.BYTE_COUNT.toLong()
        val metaOffset = rootOffset + rootBytes.size
        val leafOffset = metaOffset + encodedMeta.size
        val dataOffset = leafOffset + leafBytes.size
        val header = PMTilesHeader(
            rootDirectoryOffset = rootOffset,
            rootDirectoryLength = rootBytes.size.toLong(),
            metadataOffset = metaOffset,
            metadataLength = encodedMeta.size.toLong(),
            leafDirectoryOffset = leafOffset,
            leafDirectoryLength = leafBytes.size.toLong(),
            tileDataOffset = dataOffset,
            tileDataLength = packed.dataBytes.size.toLong(),
            addressedTiles = packed.entries.sumOf { it.runLength },
            tileEntries = packed.entries.size.toLong(),
            tileContents = packed.entries.size.toLong(),
            isClustered = true,
            internalCompression = compressionCode(compressInternal),
            tileCompression = compressionCode(compressTiles),
            tileType = PMTilesHeader.TILE_TYPE_MVT,
            minimumZoom = packed.minZoom,
            maximumZoom = packed.maxZoom
        )
        return ByteArrayOutputStream().apply {
            write(header.toByteArray())
            write(rootBytes)
            write(encodedMeta)
            write(leafBytes)
            write(packed.dataBytes)
        }.toByteArray()
    }

    private class PackedTiles(
        val entries: List<PMTilesEntry>,
        val dataBytes: ByteArray,
        val minZoom: Int,
        val maxZoom: Int
    )

    private fun compressionCode(gzip: Boolean): Int =
        if (gzip) PMTilesCompression.GZIP.code else PMTilesCompression.UNCOMPRESSED.code

    private fun encodeTiles(tiles: List<TileSpec>, compressTiles: Boolean): PackedTiles {
        val sortedTiles = tiles.sortedBy { PMTilesTileId.id(it.z, it.x, it.y).toULong() }
        val tileData = ByteArrayOutputStream()
        val entries = ArrayList<PMTilesEntry>(sortedTiles.size)
        var minZoom = Int.MAX_VALUE
        var maxZoom = 0
        for (spec in sortedTiles) {
            if (spec.z < minZoom) minZoom = spec.z
            if (spec.z > maxZoom) maxZoom = spec.z
            val encodedPayload = if (compressTiles) PMTilesGzip.compress(spec.payload) else spec.payload
            val offset = tileData.size().toLong()
            tileData.write(encodedPayload)
            entries.add(
                PMTilesEntry(
                    tileId = PMTilesTileId.id(spec.z, spec.x, spec.y),
                    offset = offset,
                    length = encodedPayload.size.toLong(),
                    runLength = spec.runLength
                )
            )
        }
        return PackedTiles(
            entries = entries,
            dataBytes = tileData.toByteArray(),
            minZoom = if (sortedTiles.isEmpty()) 0 else minZoom,
            maxZoom = if (sortedTiles.isEmpty()) 0 else maxZoom
        )
    }

    private fun layoutDirectories(
        entries: List<PMTilesEntry>,
        compressInternal: Boolean,
        forceLeafSize: Int?
    ): Pair<ByteArray, ByteArray> {
        val rootLimit = PMTilesHeader.ROOT_READ_BYTES - PMTilesHeader.BYTE_COUNT
        val pack: (ByteArray) -> ByteArray = { raw -> if (compressInternal) PMTilesGzip.compress(raw) else raw }
        val whole = pack(PMTilesDirectory.encode(entries))
        if (forceLeafSize == null && whole.size <= rootLimit) {
            return whole to ByteArray(0)
        }
        var leafSize = forceLeafSize ?: INITIAL_LEAF_ENTRIES
        while (true) {
            val leavesStream = ByteArrayOutputStream()
            val pointers = ArrayList<PMTilesEntry>()
            var start = 0
            while (start < entries.size) {
                val end = minOf(start + leafSize, entries.size)
                val leaf = pack(PMTilesDirectory.encode(entries.subList(start, end)))
                pointers.add(
                    PMTilesEntry(
                        tileId = entries[start].tileId,
                        offset = leavesStream.size().toLong(),
                        length = leaf.size.toLong(),
                        runLength = 0L
                    )
                )
                leavesStream.write(leaf)
                start = end
            }
            val root = pack(PMTilesDirectory.encode(pointers))
            if (root.size <= rootLimit || forceLeafSize != null) {
                return root to leavesStream.toByteArray()
            }
            leafSize *= 2
        }
    }
}
