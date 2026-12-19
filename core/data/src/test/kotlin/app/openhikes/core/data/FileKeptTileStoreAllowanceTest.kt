package app.openhikes.core.data

import app.openhikes.core.model.HikeId
import app.openhikes.core.model.KeptTileKey
import app.openhikes.core.model.KeptTileQuota
import app.openhikes.core.model.KeptTileRoom
import app.openhikes.core.model.KeptTileSource
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * What the store remembers when a map's allowance for kept tiles has no room: which hike was refused
 * which tiles, until the hike keeps them or lets go of them, and, for each hike, how much of what it
 * misses the room left now would hold and whether other hikes hold tiles that deleting would free.
 * The allowance is a few bytes here, so "full" takes two tiles. What happens on disk across a
 * relaunch is [FileKeptTileStoreRefusalFileTest]'s.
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
        assertThat(usage.shortfall(later) { true }?.room).isEqualTo(KeptTileRoom.NONE)
        assertThat(usage.quotasWithNoRoom { true }).containsExactly(KeptTileQuota.STADIA)
        assertThat(usage.tileCount(earlier)).isEqualTo(2)
    }

    @Test
    fun anAllowanceAtItsLimitThatRefusedNothingIsNotFull() = runTest {
        val store = store(tempFolder.newFolder("kept"))
        store.keep(earlier, stadia(x = 1), TILE_BYTES)
        store.keep(earlier, stadia(x = 2), TILE_BYTES)

        assertThat(store.usage.value.bytes(KeptTileQuota.STADIA)).isEqualTo(QUOTA_BYTES)
        assertThat(store.usage.value.quotasWithNoRoom { true }).isEmpty()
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
        assertThat(reopened.usage.value.shortfall(later) { true }?.room).isEqualTo(KeptTileRoom.NONE)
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

        assertThat(store.usage.value.shortfall(later) { true }?.room).isEqualTo(KeptTileRoom.ALL)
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
        assertThat(store.usage.value.shortfall(later) { true }?.room).isEqualTo(KeptTileRoom.ALL)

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
        assertThat(store.usage.value.quotasWithNoRoom { true }).isEmpty()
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
        assertThat(store.usage.value.quotasWithNoRoom { true }).isEmpty()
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
    fun refusalsCountOnlyAsFarAsClaimsMadeSinceLeaveTheCapRoom() = runTest {
        val store = store(tempFolder.newFolder("kept"), tileCap = 3, quotaBytes = 3L * TILE_BYTES.size)
        val third = HikeId("third-hike")
        store.keep(later, stadia(x = 1), TILE_BYTES)
        store.keep(earlier, stadia(x = 2), TILE_BYTES)
        store.keep(third, stadia(x = 5), TILE_BYTES)
        store.keep(later, stadia(x = 3), TILE_BYTES)
        store.keep(later, stadia(x = 4), TILE_BYTES)
        // A tile of a map with no allowance takes the cap's last place but one.
        store.keep(later, KeptTileKey(KeptTileSource.OPENHIKES_BASEMAP, z = 14, x = 1, y = 1), TILE_BYTES)

        store.releaseHike(earlier)
        store.releaseHike(third)

        // Room for both refused tiles in the allowance, but the cap lets the hike keep only one more.
        val shortfall = store.usage.value.shortfall(later) { true }
        assertThat(shortfall?.tileCount).isEqualTo(1)
        assertThat(shortfall?.room).isEqualTo(KeptTileRoom.ALL)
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
        assertThat(store.usage.value.quotasWithNoRoom { true }).isEmpty()
        assertThat(root.walk().filter { it.isFile }.toList()).isEmpty()
    }

    @Test
    fun roomIsWorkedOutForEachHikeFromItsOwnMissingTiles() = runTest {
        val store = store(tempFolder.newFolder("kept"), quotaBytes = 8L)
        val first = HikeId("first-hike")
        val third = HikeId("third-hike")
        store.keep(first, stadia(x = 1), bytes(3))
        store.keep(earlier, stadia(x = 2), bytes(5))
        store.keep(later, stadia(x = 3), bytes(6))
        store.keep(third, stadia(x = 4), bytes(2))

        assertThat(store.releaseHike(first).isSuccess).isTrue()

        // Three bytes are free: room for the third hike's two-byte tile, none for the later one's six.
        assertThat(store.usage.value.shortfall(third) { true }?.room).isEqualTo(KeptTileRoom.ALL)
        assertThat(store.usage.value.shortfall(later) { true }?.room).isEqualTo(KeptTileRoom.NONE)
        assertThat(store.usage.value.quotasWithNoRoom { true }).containsExactly(KeptTileQuota.STADIA)

        assertThat(store.keep(later, stadia(x = 3), bytes(6))).isEqualTo(KeepTileOutcome.REFUSED_BY_QUOTA)

        assertThat(store.usage.value.shortfall(later) { true }?.room).isEqualTo(KeptTileRoom.NONE)
    }

    @Test
    fun aHikeWithRoomForOnlyPartOfWhatItMissesSaysSoAndNamesThatMap() = runTest {
        val store = store(tempFolder.newFolder("kept"), quotaBytes = 8L)
        store.keep(earlier, stadia(x = 1), bytes(4))
        store.keep(earlier, stadia(x = 2), bytes(4))
        store.keep(later, stadia(x = 3), bytes(6))
        store.keep(later, terrain(x = 4), bytes(2))
        store.releaseHike(earlier)
        assertThat(store.usage.value.shortfall(later) { true }?.room).isEqualTo(KeptTileRoom.ALL)

        store.keep(HikeId("third-hike"), stadia(x = 5), bytes(4))

        // Four bytes are free: the two-byte Stamen Terrain tile fits, the six-byte Stadia Outdoors one does not.
        val shortfall = store.usage.value.shortfall(later) { true }
        assertThat(shortfall?.room).isEqualTo(KeptTileRoom.SOME)
        assertThat(shortfall?.roomSources).containsExactly(KeptTileSource.STAMEN_TERRAIN)
        assertThat(shortfall?.tileCount).isEqualTo(2)
    }

    @Test
    fun aTileRefusedAgainAtAnotherSizeIsWorkedOutAtThatSize() = runTest {
        val root = tempFolder.newFolder("kept")
        val store = store(root, quotaBytes = 8L)
        val refused = stadia(x = 3)
        store.keep(earlier, stadia(x = 1), bytes(4))
        store.keep(earlier, stadia(x = 2), bytes(4))
        store.keep(later, refused, bytes(3))
        store.releaseHike(earlier)
        store.keep(HikeId("third-hike"), stadia(x = 1), bytes(4))
        assertThat(store.usage.value.shortfall(later) { true }?.room).isEqualTo(KeptTileRoom.ALL)

        // The provider's copy grew: what was room for it is not any more, and the hike must not say there is.
        assertThat(store.keep(later, refused, bytes(5))).isEqualTo(KeepTileOutcome.REFUSED_BY_QUOTA)

        assertThat(store.usage.value.shortfall(later) { true }?.room).isEqualTo(KeptTileRoom.NONE)
        assertThat(store(root, quotaBytes = 8L).apply { load() }.usage.value.shortfall(later) { true }?.room)
            .isEqualTo(KeptTileRoom.NONE)
    }

    @Test
    fun aHikeKnowsWhetherOtherHikesHoldTilesUnderTheAllowance() = runTest {
        val store = store(tempFolder.newFolder("kept"))
        val shared = stadia(x = 1)
        val third = HikeId("third-hike")
        store.keep(later, shared, TILE_BYTES)
        store.keep(later, stadia(x = 2), TILE_BYTES)
        // Tiles of a map with no allowance free no room in it.
        store.keep(earlier, KeptTileKey(KeptTileSource.OPENHIKES_BASEMAP, z = 14, x = 1, y = 1), TILE_BYTES)
        store.keep(later, stadia(x = 3), TILE_BYTES)

        // The later hike fills the allowance alone: deleting another hike's tiles would free nothing.
        assertThat(store.usage.value.shortfall(later) { true }?.othersHoldTiles).isFalse()

        // A tile it shares with another hike stays when that hike's tiles go, so it frees nothing either.
        store.keep(earlier, shared, bytes = null)
        assertThat(store.usage.value.shortfall(later) { true }?.othersHoldTiles).isFalse()

        // For a hike that keeps none of them, deleting the others' tiles is what frees room.
        assertThat(store.keep(third, stadia(x = 3), TILE_BYTES)).isEqualTo(KeepTileOutcome.REFUSED_BY_QUOTA)
        assertThat(store.usage.value.shortfall(third) { true }?.othersHoldTiles).isTrue()
    }

    private fun TestScope.store(root: File, tileCap: Int = 3_000, quotaBytes: Long = QUOTA_BYTES) = FileKeptTileStore(
        root = root,
        ioDispatcher = StandardTestDispatcher(testScheduler),
        freeBytes = { Long.MAX_VALUE },
        tileCap = tileCap,
        quotaLimit = { quotaBytes }
    )

    private fun stadia(x: Int) = KeptTileKey(KeptTileSource.STADIA_OUTDOORS, z = 15, x = x, y = 1)

    private fun bytes(size: Int) = ByteArray(size) { 5 }

    private fun terrain(x: Int) = KeptTileKey(KeptTileSource.STAMEN_TERRAIN, z = 15, x = x, y = 1)

    private companion object {
        val TILE_BYTES = byteArrayOf(1, 2, 3, 4)
        val QUOTA_BYTES = 2L * TILE_BYTES.size
    }
}
