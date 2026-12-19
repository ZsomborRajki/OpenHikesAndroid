package app.openhikes.core.data

import app.openhikes.core.model.HikeId
import app.openhikes.core.model.KeptTileCorridor
import app.openhikes.core.model.KeptTileKey
import app.openhikes.core.model.KeptTileQuota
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

/**
 * What the store remembers when a map's allowance for kept tiles has no room: which hike was refused
 * which tiles, until the hike keeps them or lets go of them, and whether the allowance is full. The
 * allowance is a few bytes here, so "full" takes two tiles.
 */
class FileKeptTileStoreAllowanceTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val earlier = HikeId("earlier-hike")
    private val later = HikeId("later-hike")

    @Test
    fun onlyTheHikeRefusedSaysPartOfItsMapIsMissing() = runTest {
        val store = store(tempFolder.newFolder("kept"))
        store.keep(earlier, stadia(x = 1), TILE_BYTES)
        store.keep(earlier, stadia(x = 2), TILE_BYTES)

        assertThat(store.keep(later, stadia(x = 3), TILE_BYTES)).isEqualTo(KeepTileOutcome.REFUSED_BY_QUOTA)
        assertThat(store.keep(later, terrain(x = 4), TILE_BYTES)).isEqualTo(KeepTileOutcome.REFUSED_BY_QUOTA)
        // Offered again while still full: one tile, counted once.
        store.keep(later, stadia(x = 3), TILE_BYTES)

        val usage = store.usage.value
        assertThat(usage.refusedTileCount(later, KeptTileQuota.STADIA)).isEqualTo(2)
        assertThat(usage.refusedTileCount(earlier, KeptTileQuota.STADIA)).isEqualTo(0)
        assertThat(usage.isFull(KeptTileQuota.STADIA)).isTrue()
        assertThat(usage.tileCount(earlier)).isEqualTo(2)
    }

    @Test
    fun anAllowanceAtItsLimitThatRefusedNothingIsNotFull() = runTest {
        val store = store(tempFolder.newFolder("kept"))
        store.keep(earlier, stadia(x = 1), TILE_BYTES)
        store.keep(earlier, stadia(x = 2), TILE_BYTES)

        assertThat(store.usage.value.bytes(KeptTileQuota.STADIA)).isEqualTo(QUOTA_BYTES)
        assertThat(store.usage.value.fullQuotas).isEmpty()
        assertThat(store.usage.value.refusedByHike).isEmpty()
    }

    @Test
    fun aRefusalOutlivesARelaunch() = runTest {
        val root = tempFolder.newFolder("kept")
        val store = store(root)
        store.keep(earlier, stadia(x = 1), TILE_BYTES)
        store.keep(earlier, stadia(x = 2), TILE_BYTES)
        store.keep(later, stadia(x = 3), TILE_BYTES)

        val reopened = store(root)
        reopened.load()

        assertThat(reopened.usage.value.refusedTileCount(later, KeptTileQuota.STADIA)).isEqualTo(1)
        assertThat(reopened.usage.value.isFull(KeptTileQuota.STADIA)).isTrue()
    }

    @Test
    fun freeingRoomLeavesTheTilesMissingUntilTheHikeKeepsThem() = runTest {
        val root = tempFolder.newFolder("kept")
        val store = store(root)
        val refused = stadia(x = 3)
        store.keep(earlier, stadia(x = 1), TILE_BYTES)
        store.keep(earlier, stadia(x = 2), TILE_BYTES)
        store.keep(later, refused, TILE_BYTES)

        store.releaseHike(earlier)

        assertThat(store.usage.value.isFull(KeptTileQuota.STADIA)).isFalse()
        assertThat(store.usage.value.refusedTileCount(later, KeptTileQuota.STADIA)).isEqualTo(1)

        assertThat(store.keep(later, refused, TILE_BYTES)).isEqualTo(KeepTileOutcome.KEPT)

        assertThat(store.usage.value.refusedByHike).isEmpty()
        val reopened = store(root)
        reopened.load()
        assertThat(reopened.usage.value.refusedByHike).isEmpty()
        assertThat(reopened.usage.value.tileCount(later)).isEqualTo(1)
    }

    @Test
    fun aRefusedTileAnotherHikeKeptSinceCostsNoRoom() = runTest {
        val store = store(tempFolder.newFolder("kept"), quotaBytes = TILE_BYTES.size.toLong())
        val first = stadia(x = 1)
        val second = stadia(x = 2)
        val third = HikeId("third-hike")
        store.keep(earlier, first, TILE_BYTES)
        store.keep(later, second, TILE_BYTES)
        store.releaseHike(earlier)
        store.keep(third, second, TILE_BYTES)

        // The allowance is full again, but the tile the later hike misses is on the device already.
        assertThat(store.usage.value.bytes(KeptTileQuota.STADIA)).isEqualTo(TILE_BYTES.size.toLong())
        assertThat(store.usage.value.isFull(KeptTileQuota.STADIA)).isFalse()

        assertThat(store.keep(later, second, bytes = null)).isEqualTo(KeepTileOutcome.KEPT)
        assertThat(store.usage.value.refusedByHike).isEmpty()
    }

    @Test
    fun aMapWithNoAllowanceIsNeverRefusedForOne() = runTest {
        val store = store(tempFolder.newFolder("kept"), quotaBytes = 1L)
        val thunderforest = KeptTileKey(KeptTileSource.THUNDERFOREST_OUTDOORS, z = 15, x = 1, y = 1)
        val openHikes = KeptTileKey(KeptTileSource.OPENHIKES_BASEMAP, z = 14, x = 1, y = 1)

        assertThat(store.keep(later, thunderforest, TILE_BYTES)).isEqualTo(KeepTileOutcome.KEPT)
        assertThat(store.keep(later, openHikes, TILE_BYTES)).isEqualTo(KeepTileOutcome.KEPT)
        assertThat(store.usage.value.refusedByHike).isEmpty()
        assertThat(store.usage.value.fullQuotas).isEmpty()
    }

    @Test
    fun aLargerFreshCopyTheAllowanceRefusesLeavesNothingMissing() = runTest {
        val store = store(tempFolder.newFolder("kept"))
        val key = stadia(x = 1)
        store.keep(earlier, key, TILE_BYTES)
        store.keep(earlier, stadia(x = 2), TILE_BYTES)

        store.refresh(key, ByteArray(TILE_BYTES.size * 2) { 7 })

        assertThat(store.read(key)).isEqualTo(TILE_BYTES)
        assertThat(store.usage.value.refusedByHike).isEmpty()
        assertThat(store.usage.value.fullQuotas).isEmpty()
    }

    @Test
    fun aHikeRemembersNoMoreRefusalsThanItsCapLeavesRoomFor() = runTest {
        val store = store(tempFolder.newFolder("kept"), tileCap = 2)
        store.keep(earlier, stadia(x = 1), TILE_BYTES)
        store.keep(earlier, stadia(x = 2), TILE_BYTES)
        assertThat(store.keep(later, stadia(x = 1), bytes = null)).isEqualTo(KeepTileOutcome.KEPT)

        assertThat(store.keep(later, stadia(x = 3), TILE_BYTES)).isEqualTo(KeepTileOutcome.REFUSED_BY_QUOTA)
        assertThat(store.keep(later, stadia(x = 4), TILE_BYTES)).isEqualTo(KeepTileOutcome.REFUSED_BY_QUOTA)

        // One claim and one refusal fill a cap of two: the second refusal could never be kept anyway.
        assertThat(store.usage.value.refusedTileCount(later, KeptTileQuota.STADIA)).isEqualTo(1)
        assertThat(store.keep(earlier, stadia(x = 3), TILE_BYTES)).isEqualTo(KeepTileOutcome.REFUSED_AT_CAP)
        assertThat(store.usage.value.refusedTileCount(earlier, KeptTileQuota.STADIA)).isEqualTo(0)
    }

    @Test
    fun anEditedLineForgetsWhatWasRefusedAwayFromIt() = runTest {
        val root = tempFolder.newFolder("kept")
        val store = store(root)
        store.keep(earlier, stadiaAt(46.0, 10.0), TILE_BYTES)
        store.keep(earlier, stadiaAt(46.5, 10.0), TILE_BYTES)
        store.keep(later, stadiaAt(47.0, 11.0), TILE_BYTES)
        store.keep(later, stadiaAt(47.3, 11.0), TILE_BYTES)
        assertThat(store.usage.value.refusedTileCount(later, KeptTileQuota.STADIA)).isEqualTo(2)

        val editedLine = listOf(RouteCoordinate(47.0, 11.0), RouteCoordinate(47.01, 11.0))
        assertThat(store.releaseOutside(later, KeptTileCorridor.around(editedLine)).isSuccess).isTrue()

        assertThat(store.usage.value.refusedTileCount(later, KeptTileQuota.STADIA)).isEqualTo(1)
        val reopened = store(root)
        reopened.load()
        assertThat(reopened.usage.value.refusedTileCount(later, KeptTileQuota.STADIA)).isEqualTo(1)
    }

    @Test
    fun deletingAHikesTilesOrEveryTileForgetsItsRefusals() = runTest {
        val root = tempFolder.newFolder("kept")
        val store = store(root)
        val third = HikeId("third-hike")
        store.keep(earlier, stadia(x = 1), TILE_BYTES)
        store.keep(earlier, stadia(x = 2), TILE_BYTES)
        store.keep(later, stadia(x = 3), TILE_BYTES)
        store.keep(third, stadia(x = 4), TILE_BYTES)

        assertThat(store.releaseHike(later).isSuccess).isTrue()

        assertThat(store.usage.value.refusedTileCount(later, KeptTileQuota.STADIA)).isEqualTo(0)
        assertThat(store.usage.value.refusedTileCount(third, KeptTileQuota.STADIA)).isEqualTo(1)
        assertThat(store(root).apply { load() }.usage.value.refusedTileCount(later, KeptTileQuota.STADIA))
            .isEqualTo(0)

        assertThat(store.clear().isSuccess).isTrue()

        assertThat(store.usage.value.refusedByHike).isEmpty()
        assertThat(store.usage.value.fullQuotas).isEmpty()
        assertThat(root.walk().filter { it.isFile }.toList()).isEmpty()
    }

    @Test
    fun loadSkipsARefusalLineACrashCutShort() = runTest {
        val root = tempFolder.newFolder("kept")
        val store = store(root)
        store.keep(earlier, stadia(x = 1), TILE_BYTES)
        store.keep(earlier, stadia(x = 2), TILE_BYTES)
        store.keep(later, stadia(x = 3), TILE_BYTES)
        val refusals = root.resolve("refused").listFiles().orEmpty().single()
        refusals.appendText("stadia-outdoors 15 4 1 4\nstadia-outd")
        File(root, "refused/not-a-hike.tmp").writeText("stadia-outdoors 15 5 1 4\n")

        val reopened = store(root)
        reopened.load()

        assertThat(reopened.usage.value.refusedTileCount(later, KeptTileQuota.STADIA)).isEqualTo(2)
        assertThat(File(root, "refused/not-a-hike.tmp").exists()).isFalse()
    }

    private fun TestScope.store(root: File, tileCap: Int = 3_000, quotaBytes: Long = QUOTA_BYTES) = FileKeptTileStore(
        root = root,
        ioDispatcher = StandardTestDispatcher(testScheduler),
        freeBytes = { Long.MAX_VALUE },
        tileCap = tileCap,
        quotaLimit = { quotaBytes }
    )

    private fun stadia(x: Int) = KeptTileKey(KeptTileSource.STADIA_OUTDOORS, z = 15, x = x, y = 1)

    private fun terrain(x: Int) = KeptTileKey(KeptTileSource.STAMEN_TERRAIN, z = 15, x = x, y = 1)

    private fun stadiaAt(latitude: Double, longitude: Double, z: Int = 14): KeptTileKey {
        val n = (1 shl z).toDouble()
        val x = floor((longitude + 180.0) / 360.0 * n).toInt()
        val radians = latitude * PI / 180.0
        val y = floor((1.0 - ln(tan(radians) + 1.0 / cos(radians)) / PI) / 2.0 * n).toInt()
        return KeptTileKey(KeptTileSource.STADIA_OUTDOORS, z, x, y)
    }

    private companion object {
        val TILE_BYTES = byteArrayOf(1, 2, 3, 4)
        val QUOTA_BYTES = 2L * TILE_BYTES.size
    }
}
