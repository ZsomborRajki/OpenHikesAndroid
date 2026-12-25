package app.openhikes.core.testing.pmtiles

import app.openhikes.core.common.pmtiles.PMTilesByteReader
import app.openhikes.core.common.pmtiles.PMTilesException

/**
 * Byte reader for a synthetic archive.
 */
class InMemoryPMTilesByteReader(private val bytes: ByteArray) : PMTilesByteReader {
    override val size: Long = bytes.size.toLong()

    override fun read(offset: Long, length: Int): ByteArray {
        if (offset < 0L || length < 0 || offset > size - length) {
            throw PMTilesException.Truncated()
        }
        return bytes.copyOfRange(offset.toInt(), (offset + length).toInt())
    }

    override fun close() = Unit
}
