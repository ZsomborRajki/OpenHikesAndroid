package app.openhikes.core.network

import app.openhikes.core.network.BrowsedVectorTiles.StoredTile
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.time.Duration
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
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
    fun aTileIsReadBackWholeWithItsArchiveUntilItIsSevenDaysOld() = runTest {
        tiles().put("basemap-4-8-5", StoredTile("planet-20261118", byteArrayOf(1, 2, 3), clock.nowEpochMillis()))
        tiles().put("extras-4-8-5", StoredTile("extras-20261122-00", ByteArray(0), clock.nowEpochMillis()))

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
    fun aClockSetBackALittleHidesNothing() = runTest {
        tiles().put("basemap-4-8-5", StoredTile("planet-20261118", byteArrayOf(1), clock.nowEpochMillis()))

        clock.advanceBy(Duration.ofHours(-3))

        assertThat(tiles().read("basemap-4-8-5")).isNotNull()
    }

    @Test
    fun aFileCutShortIsNoTile() = runTest {
        tiles().put("basemap-4-8-5", StoredTile("planet-20261118", byteArrayOf(1, 2, 3), clock.nowEpochMillis()))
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
    fun theTilesFetchedLongestAgoGoOnceTheLimitIsPassed() = runTest {
        val tiles = tiles(maxBytes = 3L * TILE_FILE_BYTES, trimAfterBytes = 1L)
        for (x in 0..4) {
            tiles.put("basemap-14-$x-0", tileOf(TILE_FILE_BYTES))
            clock.advanceBy(Duration.ofSeconds(1))
        }

        assertThat(names()).containsExactly("basemap-14-2-0.ohvt", "basemap-14-3-0.ohvt", "basemap-14-4-0.ohvt")
    }

    @Test
    fun aLaunchsFirstWriteRemovesWhatExpiredAndTheNextWaitsForMoreToBeWritten() = runTest {
        tiles().put("basemap-14-0-0", tileOf(TILE_FILE_BYTES))
        clock.advanceBy(Duration.ofMillis(BrowsedVectorTiles.EXPIRY_MILLIS + 1L))
        val nextLaunch = tiles(trimAfterBytes = 2L * TILE_FILE_BYTES)

        nextLaunch.put("basemap-14-1-0", tileOf(TILE_FILE_BYTES))
        assertThat(names()).containsExactly("basemap-14-1-0.ohvt")

        clock.advanceBy(Duration.ofMillis(BrowsedVectorTiles.EXPIRY_MILLIS + 1L))
        nextLaunch.put("basemap-14-2-0", tileOf(TILE_FILE_BYTES))
        assertThat(names()).containsExactly("basemap-14-1-0.ohvt", "basemap-14-2-0.ohvt")
        nextLaunch.put("basemap-14-3-0", tileOf(TILE_FILE_BYTES))
        assertThat(names()).containsExactly("basemap-14-2-0.ohvt", "basemap-14-3-0.ohvt")
    }

    @Test
    fun clearingEmptiesTheDiskAndTheMemory() = runTest {
        val tiles = tiles()
        tiles.put("basemap-14-0-0", tileOf(TILE_FILE_BYTES))
        tiles.holdInMemory("https://tiles.example/planet/14/0/0.mvt", tileOf(TILE_FILE_BYTES), tiles.clears())
        assertThat(tiles.byteCount()).isEqualTo(TILE_FILE_BYTES.toLong())
        assertThat(tiles.hasEntries()).isTrue()

        tiles.clear()

        assertThat(tiles.byteCount()).isEqualTo(0L)
        assertThat(tiles.hasEntries()).isFalse()
        assertThat(tiles.inMemory("https://tiles.example/planet/14/0/0.mvt")).isNull()
    }

    @Test
    fun whatALoadBringsBackAfterAClearIsNotKept() = runTest {
        val tiles = tiles()
        val url = "https://tiles.example/planet/14/0/0.mvt"
        val beforeClear = tiles.clears()

        tiles.clear()
        tiles.holdInMemory(url, tileOf(TILE_FILE_BYTES), beforeClear)
        tiles.write("basemap-14-0-0", tileOf(TILE_FILE_BYTES), beforeClear) { true }

        assertThat(tiles.inMemory(url)).isNull()
        assertThat(tiles.hasEntries()).isFalse()
    }

    @Test
    fun aTrimLeavesATileFetchedAgainWhileItRuns() = runTest {
        tiles().put("basemap-14-0-0", tileOf(TILE_FILE_BYTES))
        clock.advanceBy(Duration.ofMillis(BrowsedVectorTiles.EXPIRY_MILLIS + 1L))
        lateinit var nextLaunch: BrowsedVectorTiles
        var fetchedAgain: Job? = null
        val disk = object : CacheDisk by SystemCacheDisk {
            // The trim has listed and looked at the expired file, and is about to remove it.
            override fun remove(file: File): Boolean {
                fetchedAgain = launch(start = CoroutineStart.UNDISPATCHED) {
                    nextLaunch.put("basemap-14-0-0", tileOf(TILE_FILE_BYTES))
                }
                return SystemCacheDisk.remove(file)
            }
        }
        nextLaunch = tiles(disk = disk)

        nextLaunch.put("basemap-14-1-0", tileOf(TILE_FILE_BYTES))
        checkNotNull(fetchedAgain).join()

        assertThat(names()).containsExactly("basemap-14-0-0.ohvt", "basemap-14-1-0.ohvt")
    }

    private suspend fun BrowsedVectorTiles.put(name: String, tile: StoredTile) = write(name, tile, clears()) { true }

    private fun tiles(
        maxBytes: Long = BrowsedVectorTiles.MAX_BYTES,
        trimAfterBytes: Long = BrowsedVectorTiles.TRIM_AFTER_BYTES,
        disk: CacheDisk = SystemCacheDisk
    ) = BrowsedVectorTiles(directory, clock, maxBytes = maxBytes, trimAfterBytes = trimAfterBytes, disk = disk)

    /** A tile whose file is [fileBytes] long, header included. */
    private fun tileOf(fileBytes: Int): StoredTile {
        val header = StoredTile(ARCHIVE, ByteArray(0), clock.nowEpochMillis()).encode().size
        return StoredTile(ARCHIVE, ByteArray(fileBytes - header), clock.nowEpochMillis())
    }

    private fun names(): List<String> = directory.list().orEmpty().toList()

    private companion object {
        const val ARCHIVE = "planet-20261118"
        const val TILE_FILE_BYTES = 8_192
    }
}
