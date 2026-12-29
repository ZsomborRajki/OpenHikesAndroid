package app.openhikes.core.common.pmtiles

import app.openhikes.core.testing.pmtiles.InMemoryPMTilesByteReader
import app.openhikes.core.testing.pmtiles.PMTilesWriter
import com.google.common.truth.Truth.assertThat
import java.io.File
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PMTilesArchiveTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun rejectsTilesPastTheDeclaredEndEvenWhenTheirBytesArePresent() {
        val bytes = twoTileArchive()
        val header = PMTilesHeader.parse(bytes)
        for (length in listOf(0L, header.tileDataLength - 1)) {
            header.copy(tileDataLength = length).toByteArray().copyInto(bytes)
            PMTilesArchive.open(InMemoryPMTilesByteReader(bytes)).use { archive ->
                val zoom = if (length == 0L) 0 else 1
                assertThrows(PMTilesException.Corrupt::class.java) { archive.contains(zoom, 0, 0) }
                assertThrows(PMTilesException.Corrupt::class.java) { archive.tile(zoom, 0, 0) }
            }
        }
    }

    @Test
    fun checksLeafAndTileEndsInclusively() {
        val bytes = twoTileArchive(leafSize = 1)
        val header = PMTilesHeader.parse(bytes)
        PMTilesArchive.open(InMemoryPMTilesByteReader(bytes)).use { archive ->
            assertThat(archive.tile(1, 0, 0)).isEqualTo(byteArrayOf(2, 3))
        }
        header.copy(leafDirectoryLength = header.leafDirectoryLength - 1).toByteArray().copyInto(bytes)
        PMTilesArchive.open(InMemoryPMTilesByteReader(bytes)).use { archive ->
            assertThat(archive.tile(0, 0, 0)).isEqualTo(byteArrayOf(1))
            assertThrows(PMTilesException.Corrupt::class.java) { archive.tile(1, 0, 0) }
        }
        header.copy(leafDirectoryLength = 0L).toByteArray().copyInto(bytes)
        PMTilesArchive.open(InMemoryPMTilesByteReader(bytes)).use { archive ->
            assertThrows(PMTilesException.Corrupt::class.java) { archive.contains(0, 0, 0) }
        }
    }

    @Test
    fun rejectsAnOversizedPointerToACachedLeaf() {
        val bytes = archiveWithLeafAlias { it.leafDirectoryLength + 1 }
        PMTilesArchive.open(InMemoryPMTilesByteReader(bytes)).use { archive ->
            assertThat(archive.contains(0, 0, 0)).isTrue()
            assertThrows(PMTilesException.Corrupt::class.java) { archive.contains(1, 0, 0) }
        }
    }

    @Test
    fun membershipRejectsAShortLeafEvenAfterCachingTheFullLeaf() {
        PMTilesArchive.open(InMemoryPMTilesByteReader(archiveWithLeafAlias { 1L })).use { archive ->
            assertThrows(PMTilesException.Corrupt::class.java) { archive.contains(1, 0, 0) }
            assertThat(archive.contains(0, 0, 0)).isTrue()
            assertThrows(PMTilesException.Corrupt::class.java) { archive.contains(1, 0, 0) }
        }
    }

    @Test
    fun tileRejectsAShortLeafEvenAfterCachingTheFullLeaf() {
        PMTilesArchive.open(InMemoryPMTilesByteReader(archiveWithLeafAlias { 1L })).use { archive ->
            assertThrows(PMTilesException.Corrupt::class.java) { archive.tile(1, 0, 0) }
            assertThat(archive.tile(0, 0, 0)).isEqualTo(byteArrayOf(1))
            assertThrows(PMTilesException.Corrupt::class.java) { archive.tile(1, 0, 0) }
        }
    }

    private fun archiveWithLeafAlias(length: (PMTilesHeader) -> Long): ByteArray {
        val bytes = twoTileArchive(leafSize = 1)
        val header = PMTilesHeader.parse(bytes)
        val start = header.rootDirectoryOffset.toInt()
        val root = PMTilesDirectory.decode(bytes.copyOfRange(start, start + header.rootDirectoryLength.toInt()))
        val alias = root.last().copy(offset = 0L, length = length(header))
        PMTilesDirectory.encode(listOf(root.first(), alias)).copyInto(bytes, start)
        return bytes
    }

    @Test
    fun rejectsAnEntryWhoseRelativeEndOverflows() {
        val bytes = twoTileArchive()
        val header = PMTilesHeader.parse(bytes)
        val root = PMTilesDirectory.encode(listOf(PMTilesEntry(0L, Long.MAX_VALUE, 2L, 1L)))
        val archiveBytes = bytes.copyOf(bytes.size + root.size)
        header.copy(rootDirectoryOffset = bytes.size.toLong(), rootDirectoryLength = root.size.toLong())
            .toByteArray().copyInto(archiveBytes)
        root.copyInto(archiveBytes, bytes.size)
        PMTilesArchive.open(InMemoryPMTilesByteReader(archiveBytes)).use { archive ->
            assertThrows(PMTilesException.Corrupt::class.java) { archive.contains(0, 0, 0) }
        }
    }

    private fun twoTileArchive(leafSize: Int? = null) = PMTilesWriter.buildArchive(
        tiles = listOf(
            PMTilesWriter.TileSpec(0, 0, 0, byteArrayOf(1)),
            PMTilesWriter.TileSpec(1, 0, 0, byteArrayOf(2, 3))
        ),
        compressTiles = false,
        forceLeafSize = leafSize
    )

    @Test
    fun readsGzippedTilesFromFileChannelAcrossLeafDirectories() {
        val specs = (0 until 12).map { index ->
            PMTilesWriter.TileSpec(
                z = 4,
                x = index,
                y = index,
                payload = "tile-payload-$index".encodeToByteArray()
            )
        }
        val archiveBytes = PMTilesWriter.buildArchive(
            tiles = specs,
            compressInternal = true,
            compressTiles = true,
            forceLeafSize = 3
        )
        val file = File(tempFolder.root, "AT-20261117.pmtiles").apply { writeBytes(archiveBytes) }

        PMTilesArchive.open(file).use { archive ->
            assertThat(archive.header.leafDirectoryLength).isGreaterThan(0L)
            for (index in 0 until 12) {
                assertThat(archive.contains(4, index, index)).isTrue()
                assertThat(archive.tile(4, index, index)).isEqualTo("tile-payload-$index".encodeToByteArray())
            }
            assertThat(archive.contains(4, 15, 15)).isFalse()
            assertThat(archive.tile(4, 15, 15)).isNull()
            assertThat(archive.tile(15, 0, 0)).isNull()
        }
    }

    @Test
    fun openingRejectsUnsupportedTileCompressionEvenWithAGzippedRoot() {
        val bytes = PMTilesWriter.buildArchive(
            tiles = listOf(PMTilesWriter.TileSpec(0, 0, 0, byteArrayOf(1))),
            compressInternal = true
        )
        val header = PMTilesHeader.parse(bytes)
        for (code in listOf(PMTilesCompression.BROTLI.code, PMTilesCompression.ZSTD.code, 255)) {
            header.copy(tileCompression = code).toByteArray().copyInto(bytes)
            val failure = assertThrows(PMTilesException.UnsupportedCompression::class.java) {
                PMTilesArchive.open(InMemoryPMTilesByteReader(bytes))
            }
            assertThat(failure.rawValue).isEqualTo(code)
        }
    }

    @Test
    fun supportsRunLengthEntriesAndRejectsTruncatedArchive() {
        val sharedPayload = "ocean-empty-tile".encodeToByteArray()
        val archiveBytes = PMTilesWriter.buildArchive(
            tiles = listOf(
                PMTilesWriter.TileSpec(z = 1, x = 0, y = 0, payload = sharedPayload, runLength = 4L)
            ),
            compressInternal = false,
            compressTiles = false
        )

        PMTilesArchive.open(InMemoryPMTilesByteReader(archiveBytes)).use { archive ->
            assertThat(archive.tile(1, 0, 0)).isEqualTo(sharedPayload)
            assertThat(archive.tile(1, 0, 1)).isEqualTo(sharedPayload)
            assertThat(archive.tile(1, 1, 1)).isEqualTo(sharedPayload)
            assertThat(archive.tile(1, 1, 0)).isEqualTo(sharedPayload)
        }

        val truncated = archiveBytes.copyOf(archiveBytes.size - 5)
        assertThrows(PMTilesException.Truncated::class.java) {
            PMTilesArchive.open(InMemoryPMTilesByteReader(truncated))
        }
    }
}
