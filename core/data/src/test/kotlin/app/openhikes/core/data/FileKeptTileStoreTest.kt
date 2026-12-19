package app.openhikes.core.data

import app.openhikes.core.model.HikeId
import app.openhikes.core.model.KeptTileCorridor
import app.openhikes.core.model.KeptTileKey
import app.openhikes.core.model.KeptTileSource
import app.openhikes.core.model.RouteCoordinate
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.tan
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FileKeptTileStoreTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val first = HikeId("first-hike")
    private val second = HikeId("second-hike")

    @Test
    fun aKeptTileIsReadAfterTheAppStartsAgainWithNoSignal() = runTest {
        val root = tempFolder.newFolder("kept")
        val key = basemap(x = 8_700, y = 5_700)
        store(root).keep(first, key, TILE_BYTES)

        val reopened = store(root)
        reopened.load()

        assertThat(reopened.read(key)).isEqualTo(TILE_BYTES)
        assertThat(reopened.usage.value.isMeasured).isTrue()
        assertThat(reopened.usage.value.tileCount(first)).isEqualTo(1)
        assertThat(reopened.usage.value.bytes(first)).isEqualTo(TILE_BYTES.size.toLong())
        assertThat(reopened.usage.value.totalBytes).isEqualTo(TILE_BYTES.size.toLong())
    }

    @Test
    fun twoHikesShareOneFileAndDeletingOneKeepsItForTheOther() = runTest {
        val root = tempFolder.newFolder("kept")
        val store = store(root)
        val shared = basemap(x = 1, y = 1)
        val onlyFirst = basemap(x = 2, y = 2)
        store.keep(first, shared, TILE_BYTES)
        store.keep(first, onlyFirst, TILE_BYTES)

        assertThat(store.keep(second, shared, bytes = null)).isEqualTo(KeepTileOutcome.KEPT)
        assertThat(store.usage.value.totalBytes).isEqualTo(2L * TILE_BYTES.size)

        assertThat(store.releaseHike(first).isSuccess).isTrue()

        assertThat(store.read(shared)).isEqualTo(TILE_BYTES)
        assertThat(store.read(onlyFirst)).isNull()
        assertThat(store.usage.value.tileCount(first)).isEqualTo(0)
        assertThat(store.usage.value.tileCount(second)).isEqualTo(1)

        val reopened = store(root)
        reopened.load()
        assertThat(reopened.read(shared)).isEqualTo(TILE_BYTES)
        assertThat(reopened.usage.value.tileCount(first)).isEqualTo(0)
        assertThat(reopened.usage.value.tileCount(second)).isEqualTo(1)
    }

    @Test
    fun anEditedLineLetsGoOfTheTilesItMovedAwayFrom() = runTest {
        val root = tempFolder.newFolder("kept")
        val store = store(root)
        val near = tileAt(latitude = 47.0, longitude = 11.0)
        val farAway = tileAt(latitude = 47.5, longitude = 11.0)
        store.keep(first, near, TILE_BYTES)
        store.keep(first, farAway, TILE_BYTES)
        store.keep(second, farAway, bytes = null)
        val editedLine = listOf(RouteCoordinate(47.0, 11.0), RouteCoordinate(47.01, 11.0))

        store.releaseOutside(first, KeptTileCorridor.around(editedLine))

        assertThat(store.usage.value.tileCount(first)).isEqualTo(1)
        assertThat(store.read(near)).isEqualTo(TILE_BYTES)
        assertThat(store.read(farAway)).isEqualTo(TILE_BYTES)

        store.releaseOutside(second, KeptTileCorridor.around(editedLine))

        assertThat(store.read(farAway)).isNull()
        val reopened = store(root)
        reopened.load()
        assertThat(reopened.usage.value.tileCount(first)).isEqualTo(1)
        assertThat(reopened.usage.value.tileCount(second)).isEqualTo(0)
    }

    @Test
    fun theCapStopsANewTileButKeepsWhatIsThere() = runTest {
        val store = store(tempFolder.newFolder("kept"), tileCap = 2)
        store.keep(first, basemap(x = 1, y = 1), TILE_BYTES)
        store.keep(first, basemap(x = 2, y = 2), TILE_BYTES)

        assertThat(store.keep(first, basemap(x = 3, y = 3), TILE_BYTES)).isEqualTo(KeepTileOutcome.REFUSED_AT_CAP)
        assertThat(store.read(basemap(x = 3, y = 3))).isNull()
        assertThat(store.usage.value.tileCount(first)).isEqualTo(2)
        assertThat(store.keep(first, basemap(x = 1, y = 1), TILE_BYTES)).isEqualTo(KeepTileOutcome.ALREADY_KEPT)
    }

    @Test
    fun aNearlyFullDiskKeepsNothingAndTheMapGoesOn() = runTest {
        val root = tempFolder.newFolder("kept")
        val store = store(root, freeBytes = 1_024L)
        val key = basemap(x = 1, y = 1)

        assertThat(store.keep(first, key, TILE_BYTES)).isEqualTo(KeepTileOutcome.NO_ROOM)
        assertThat(store.read(key)).isNull()
        assertThat(store.usage.value.totalBytes).isEqualTo(0L)
        assertThat(root.walk().filter { it.isFile }.toList()).isEmpty()
    }

    @Test
    fun aFailedWriteKeepsNothingAndLosesNothing() = runTest {
        val root = tempFolder.newFolder("kept")
        val store = store(root)
        val kept = basemap(x = 1, y = 1)
        store.keep(first, kept, TILE_BYTES)
        // A file where the next tile's folder would go makes the write fail.
        File(root, "tiles/openhikes-basemap/14/9").writeBytes(byteArrayOf(0))

        assertThat(store.keep(first, basemap(x = 9, y = 9), TILE_BYTES)).isEqualTo(KeepTileOutcome.FAILED)
        assertThat(store.read(kept)).isEqualTo(TILE_BYTES)
        assertThat(store.usage.value.tileCount(first)).isEqualTo(1)
    }

    @Test
    fun loadSweepsWhatACrashLeftBehind() = runTest {
        val root = tempFolder.newFolder("kept")
        store(root).keep(first, basemap(x = 1, y = 1), TILE_BYTES)
        val unclaimed = File(root, "tiles/openhikes-basemap/14/5/5.tile").apply {
            parentFile?.mkdirs()
            writeBytes(TILE_BYTES)
        }
        val halfWritten = File(root, "tiles/openhikes-basemap/14/6/6.tile.tmp").apply {
            parentFile?.mkdirs()
            writeBytes(TILE_BYTES)
        }
        val claimsFile = root.resolve("claims").listFiles().orEmpty().single()
        claimsFile.appendText("openhikes-basemap 14 7 7\nopenhikes-basem")

        val reopened = store(root)
        reopened.load()

        assertThat(unclaimed.exists()).isFalse()
        assertThat(halfWritten.exists()).isFalse()
        assertThat(reopened.usage.value.tileCount(first)).isEqualTo(1)
        assertThat(reopened.read(basemap(x = 1, y = 1))).isEqualTo(TILE_BYTES)
    }

    @Test
    fun loadDeletesTheTilesOfMapsNoLongerKeptAndLeavesTheOpenHikesMap() = runTest {
        val root = tempFolder.newFolder("kept")
        val kept = basemap(x = 1, y = 1)
        store(root).keep(first, kept, TILE_BYTES)
        // What an earlier version kept of the Stadia Maps and Thunderforest maps, which are gone.
        val removedMaps = listOf("stadia-outdoors", "stamen-terrain", "thunderforest-outdoors")
        val removedTiles = removedMaps.map { name ->
            File(root, "tiles/$name/15/1/1.tile").apply {
                parentFile?.mkdirs()
                writeBytes(TILE_BYTES)
            }
        }
        val claimsFile = root.resolve("claims").listFiles().orEmpty().single()
        claimsFile.appendText(removedMaps.joinToString(separator = "") { "$it 15 1 1\n" })
        // A claim file is named by its hike's id in hexadecimal: this one is "second-hike"'s.
        val onlyRemoved = File(root, "claims/7365636f6e642d68696b65.claims").apply {
            writeText("stadia-outdoors 15 1 1\n")
        }

        val reopened = store(root)
        reopened.load()

        removedTiles.forEach { assertThat(it.exists()).isFalse() }
        removedMaps.forEach { assertThat(File(root, "tiles/$it").exists()).isFalse() }
        assertThat(claimsFile.readText()).isEqualTo("openhikes-basemap 14 1 1\n")
        assertThat(onlyRemoved.exists()).isFalse()
        assertThat(reopened.read(kept)).isEqualTo(TILE_BYTES)
        assertThat(reopened.usage.value.totalBytes).isEqualTo(TILE_BYTES.size.toLong())
        assertThat(reopened.usage.value.bytesBySource.keys).containsExactly(KeptTileSource.OPENHIKES_BASEMAP)
    }

    @Test
    fun aTileNoHikeKeepsAsksForItsBytes() = runTest {
        val store = store(tempFolder.newFolder("kept"))

        assertThat(store.keep(first, basemap(x = 1, y = 1), bytes = null)).isEqualTo(KeepTileOutcome.NEEDS_BYTES)
        assertThat(store.usage.value.tileCount(first)).isEqualTo(0)
    }

    @Test
    fun theOpenHikesMapKeepsNothingDeeperThanItsServerServes() = runTest {
        val store = store(tempFolder.newFolder("kept"))
        val trailReading = KeptTileKey(KeptTileSource.OPENHIKES_BASEMAP, z = 15, x = 1, y = 1)
        val deeper = KeptTileKey(KeptTileSource.OPENHIKES_BASEMAP, z = 16, x = 1, y = 1)

        assertThat(store.keep(first, trailReading, TILE_BYTES)).isEqualTo(KeepTileOutcome.KEPT)
        assertThat(store.keep(first, deeper, TILE_BYTES)).isEqualTo(KeepTileOutcome.NOT_KEPT_AT_THIS_ZOOM)
    }

    @Test
    fun aReleasedHikeTakesNoClaimsQueuedBeforeItsRelease() = runTest {
        val store = store(tempFolder.newFolder("kept"))
        store.keep(first, basemap(x = 1, y = 1), TILE_BYTES)

        store.releaseHike(first)

        assertThat(store.keep(first, basemap(x = 2, y = 2), TILE_BYTES)).isEqualTo(KeepTileOutcome.REFUSED_RELEASED)
        assertThat(store.usage.value.totalBytes).isEqualTo(0L)
        assertThat(store.hasReleased(first)).isTrue()

        store.readmit(first)

        assertThat(store.keep(first, basemap(x = 2, y = 2), TILE_BYTES)).isEqualTo(KeepTileOutcome.KEPT)
    }

    @Test
    fun anEditedLineTakesNoClaimsOutsideItsNewCorridor() = runTest {
        val store = store(tempFolder.newFolder("kept"))
        val start = tileAt(47.0, 11.0)
        val cutEnd = tileAt(47.3, 11.0)
        store.keep(first, start, TILE_BYTES)

        store.releaseOutside(first, KeptTileCorridor.around(listOf(RouteCoordinate(47.0, 11.0))))

        // An offer queued for the old line, near its cut end, comes after the edit.
        assertThat(store.keep(first, cutEnd, TILE_BYTES)).isEqualTo(KeepTileOutcome.REFUSED_RELEASED)
        assertThat(store.keep(second, cutEnd, TILE_BYTES)).isEqualTo(KeepTileOutcome.KEPT)
        assertThat(store.keep(first, tileAt(47.001, 11.001, z = 15), TILE_BYTES)).isEqualTo(KeepTileOutcome.KEPT)
    }

    @Test
    fun clearingDeletesEveryKeptTile() = runTest {
        val root = tempFolder.newFolder("kept")
        val store = store(root)
        store.keep(first, basemap(x = 1, y = 1), TILE_BYTES)
        store.keep(second, basemap(x = 2, y = 2), TILE_BYTES)

        assertThat(store.clear().isSuccess).isTrue()

        assertThat(store.usage.value.totalBytes).isEqualTo(0L)
        assertThat(store.read(basemap(x = 1, y = 1))).isNull()
        assertThat(root.walk().filter { it.isFile }.toList()).isEmpty()
    }

    @Test
    fun aDeleteAllThatCouldNotDeleteEverythingShowsWhatIsLeft() = runTest {
        val root = tempFolder.newFolder("kept")
        val store = store(root)
        val stuck = basemap(x = 1, y = 1)
        store.keep(first, stuck, TILE_BYTES)
        store.keep(second, basemap(x = 2, y = 2), TILE_BYTES)
        val claimsDir = File(root, "claims")
        val stuckDir = File(root, "tiles/openhikes-basemap/14/1")
        claimsDir.setWritable(false)
        stuckDir.setWritable(false)
        try {
            assertThat(store.clear().isFailure).isTrue()

            assertThat(store.usage.value.tileCount(first)).isEqualTo(1)
            assertThat(store.usage.value.totalBytes).isEqualTo(TILE_BYTES.size.toLong())
            assertThat(store.read(stuck)).isEqualTo(TILE_BYTES)
        } finally {
            claimsDir.setWritable(true)
            stuckDir.setWritable(true)
        }
    }

    private fun TestScope.store(root: File, freeBytes: Long = Long.MAX_VALUE, tileCap: Int = 3_000) = FileKeptTileStore(
        root = root,
        ioDispatcher = StandardTestDispatcher(testScheduler),
        freeBytes = { freeBytes },
        tileCap = tileCap
    )

    private fun basemap(x: Int, y: Int) = KeptTileKey(KeptTileSource.OPENHIKES_BASEMAP, z = 14, x = x, y = y)

    private fun tileAt(latitude: Double, longitude: Double, z: Int = 14): KeptTileKey {
        val n = (1 shl z).toDouble()
        val x = floor((longitude + 180.0) / 360.0 * n).toInt()
        val radians = latitude * PI / 180.0
        val y = floor((1.0 - ln(tan(radians) + 1.0 / cos(radians)) / PI) / 2.0 * n).toInt()
        return KeptTileKey(KeptTileSource.OPENHIKES_BASEMAP, z, x, y)
    }

    private companion object {
        val TILE_BYTES = byteArrayOf(1, 2, 3, 4)
    }
}
