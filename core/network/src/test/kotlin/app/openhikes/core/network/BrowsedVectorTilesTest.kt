package app.openhikes.core.network

import app.openhikes.core.network.BrowsedVectorTiles.StoredTile
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.time.Duration
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BrowsedVectorTilesTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val clock = TestClock(1_780_000_000_000L)
    private val directory by lazy { File(tempFolder.root, "browsed") }

    @Test
    fun aTileIsReadBackWholeWithItsArchiveUntilItIsSevenDaysOld() {
        tiles().write("basemap-4-8-5", StoredTile("planet-20261118", byteArrayOf(1, 2, 3)))
        tiles().write("extras-4-8-5", StoredTile("extras-20261122-00", ByteArray(0)))

        val stored = checkNotNull(tiles().read("basemap-4-8-5"))
        assertThat(stored.archiveName).isEqualTo("planet-20261118")
        assertThat(stored.bytes).isEqualTo(byteArrayOf(1, 2, 3))
        assertThat(tiles().read("extras-4-8-5")?.bytes).isEmpty()
        assertThat(tiles().read("basemap-4-8-6")).isNull()

        clock.advanceBy(Duration.ofMillis(BrowsedVectorTiles.EXPIRY_MILLIS))
        assertThat(tiles().read("basemap-4-8-5")).isNotNull()
        clock.advanceBy(Duration.ofMillis(1))
        assertThat(tiles().read("basemap-4-8-5")).isNull()
    }

    @Test
    fun aClockSetBackALittleHidesNothing() {
        tiles().write("basemap-4-8-5", StoredTile("planet-20261118", byteArrayOf(1)))

        clock.advanceBy(Duration.ofHours(-3))

        assertThat(tiles().read("basemap-4-8-5")).isNotNull()
    }

    @Test
    fun aFileCutShortIsNoTile() {
        tiles().write("basemap-4-8-5", StoredTile("planet-20261118", byteArrayOf(1, 2, 3)))
        val file = directory.listFiles().orEmpty().single()
        val written = file.lastModified()
        for (length in 0 until file.length().toInt()) {
            val whole = file.readBytes()
            file.writeBytes(whole.copyOf(length))
            file.setLastModified(written)
            assertThat(tiles().read("basemap-4-8-5")).isNull()
            file.writeBytes(whole)
        }
        file.setLastModified(written)
        assertThat(tiles().read("basemap-4-8-5")).isNotNull()
    }

    @Test
    fun theTilesFetchedLongestAgoGoOnceTheLimitIsPassed() {
        val tiles = tiles(maxBytes = 3L * TILE_FILE_BYTES, trimAfterBytes = 1L)
        for (x in 0..4) {
            tiles.write("basemap-14-$x-0", tileOf(TILE_FILE_BYTES))
            clock.advanceBy(Duration.ofSeconds(1))
        }

        assertThat(names()).containsExactly("basemap-14-2-0.ohvt", "basemap-14-3-0.ohvt", "basemap-14-4-0.ohvt")
    }

    @Test
    fun aLaunchsFirstWriteRemovesWhatExpiredAndTheNextWaitsForMoreToBeWritten() {
        tiles().write("basemap-14-0-0", tileOf(TILE_FILE_BYTES))
        clock.advanceBy(Duration.ofMillis(BrowsedVectorTiles.EXPIRY_MILLIS + 1L))
        val nextLaunch = tiles(trimAfterBytes = 2L * TILE_FILE_BYTES)

        nextLaunch.write("basemap-14-1-0", tileOf(TILE_FILE_BYTES))
        assertThat(names()).containsExactly("basemap-14-1-0.ohvt")

        clock.advanceBy(Duration.ofMillis(BrowsedVectorTiles.EXPIRY_MILLIS + 1L))
        nextLaunch.write("basemap-14-2-0", tileOf(TILE_FILE_BYTES))
        assertThat(names()).containsExactly("basemap-14-1-0.ohvt", "basemap-14-2-0.ohvt")
        nextLaunch.write("basemap-14-3-0", tileOf(TILE_FILE_BYTES))
        assertThat(names()).containsExactly("basemap-14-2-0.ohvt", "basemap-14-3-0.ohvt")
    }

    @Test
    fun clearingEmptiesTheDiskAndTheMemory() = runTest {
        val tiles = tiles()
        tiles.write("basemap-14-0-0", tileOf(TILE_FILE_BYTES))
        tiles.holdInMemory("https://tiles.example/planet/14/0/0.mvt", byteArrayOf(1))
        assertThat(tiles.byteCount()).isEqualTo(TILE_FILE_BYTES.toLong())
        assertThat(tiles.hasEntries()).isTrue()

        tiles.clear()

        assertThat(tiles.byteCount()).isEqualTo(0L)
        assertThat(tiles.hasEntries()).isFalse()
        assertThat(tiles.inMemory("https://tiles.example/planet/14/0/0.mvt")).isNull()
    }

    private fun tiles(
        maxBytes: Long = BrowsedVectorTiles.MAX_BYTES,
        trimAfterBytes: Long = BrowsedVectorTiles.TRIM_AFTER_BYTES
    ) = BrowsedVectorTiles(directory, clock, maxBytes = maxBytes, trimAfterBytes = trimAfterBytes)

    /** A tile whose file is [fileBytes] long, header included. */
    private fun tileOf(fileBytes: Int): StoredTile {
        val header = StoredTile(ARCHIVE, ByteArray(0)).encode().size
        return StoredTile(ARCHIVE, ByteArray(fileBytes - header))
    }

    private fun names(): List<String> = directory.list().orEmpty().toList()

    private companion object {
        const val ARCHIVE = "planet-20261118"
        const val TILE_FILE_BYTES = 8_192
    }
}
