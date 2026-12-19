package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** What a hike says is missing because a map's allowance for kept tiles had no room for it. */
class KeptTileShortfallTest {
    private val refusedHike = HikeId("refused")
    private val completeHike = HikeId("complete")
    private val keys = MapProviderKeys(stadiaApiKey = "demo-key", thunderforestApiKey = "demo-key")

    @Test
    fun onlyTheHikeTheAllowanceRefusedSaysPartOfItsMapIsMissing() {
        val usage = KeptTileUsage(
            tilesByHike = mapOf(completeHike to 40, refusedHike to 3),
            refusedByHike = mapOf(refusedHike to mapOf(KeptTileQuota.STADIA to refusal(KeptTileRoom.NONE))),
            isMeasured = true
        )

        assertThat(usage.shortfall(refusedHike) { true }).isEqualTo(
            KeptTileShortfall(quota = KeptTileQuota.STADIA, tileCount = 12, room = KeptTileRoom.NONE)
        )
        assertThat(usage.shortfall(completeHike) { true }).isNull()
        assertThat(usage.quotasWithNoRoom { true }).containsExactly(KeptTileQuota.STADIA)
    }

    @Test
    fun anAllowanceIsOutOfRoomOnlyForAHikeNoneOfWhoseMissingTilesFit() {
        val other = HikeId("other")
        val usage = KeptTileUsage(
            refusedByHike = mapOf(
                refusedHike to mapOf(KeptTileQuota.STADIA to refusal(KeptTileRoom.ALL)),
                other to mapOf(KeptTileQuota.STADIA to refusal(KeptTileRoom.SOME))
            ),
            isMeasured = true
        )

        assertThat(usage.shortfall(refusedHike) { true }?.room).isEqualTo(KeptTileRoom.ALL)
        assertThat(usage.shortfall(refusedHike) { true }?.tileCount).isEqualTo(12)
        assertThat(usage.quotasWithNoRoom { true }).isEmpty()
    }

    @Test
    fun aHikeAtTheTileCapMissesNothingForTheAllowance() {
        val usage = KeptTileUsage(
            tilesByHike = mapOf(refusedHike to KeptTileRules.TILE_CAP_PER_HIKE),
            refusedByHike = mapOf(refusedHike to mapOf(KeptTileQuota.STADIA to refusal(KeptTileRoom.NONE))),
            isMeasured = true
        )

        assertThat(usage.shortfall(refusedHike) { true }).isNull()
        assertThat(usage.quotasWithNoRoom { true }).isEmpty()
    }

    @Test
    fun aMapTheHikerCannotUseNowSaysNothing() {
        val usage = KeptTileUsage(
            refusedByHike = mapOf(refusedHike to mapOf(KeptTileQuota.STADIA to refusal(KeptTileRoom.NONE))),
            isMeasured = true
        )

        assertThat(usage.shortfall(refusedHike) { it.isDrawable(keys, ProEntitlement.NOT_ENTITLED) }).isNull()
        assertThat(usage.shortfall(refusedHike) { it.isDrawable(MapProviderKeys.Empty, ProEntitlement.ENTITLED) })
            .isNull()
        assertThat(usage.quotasWithNoRoom { it.isDrawable(keys, ProEntitlement.NOT_ENTITLED) }).isEmpty()
        assertThat(usage.shortfall(refusedHike) { it.isDrawable(keys, ProEntitlement.ENTITLED) }).isNotNull()
    }

    @Test
    fun roomIsWorkedOutFromTheHikesOwnMissingTiles() {
        val outdoors = KeptTileKey(KeptTileSource.STADIA_OUTDOORS, z = 15, x = 1, y = 1)
        val terrain = KeptTileKey(KeptTileSource.STAMEN_TERRAIN, z = 15, x = 2, y = 1)
        val missing = mapOf(outdoors to 6L, terrain to 3L)

        fun sumUp(roomBytes: Long, onDevice: Set<KeptTileKey> = emptySet()) =
            KeptTileRefusal.of(missing, roomBytes, onDevice::contains, othersHoldTiles = true)

        assertThat(sumUp(roomBytes = 2L).room).isEqualTo(KeptTileRoom.NONE)
        assertThat(sumUp(roomBytes = 2L).roomSources).isEmpty()
        // Only the smaller tile fits, so only its map fills the gap.
        assertThat(sumUp(roomBytes = 3L).room).isEqualTo(KeptTileRoom.SOME)
        assertThat(sumUp(roomBytes = 3L).roomSources).containsExactly(KeptTileSource.STAMEN_TERRAIN)
        // Each fits alone, but not both together.
        assertThat(sumUp(roomBytes = 8L).room).isEqualTo(KeptTileRoom.SOME)
        assertThat(sumUp(roomBytes = 9L).room).isEqualTo(KeptTileRoom.ALL)
        // A tile another hike keeps costs no room, even in an allowance with none left.
        assertThat(sumUp(roomBytes = 0L, onDevice = setOf(outdoors)).room).isEqualTo(KeptTileRoom.SOME)
        assertThat(sumUp(roomBytes = -1L, onDevice = missing.keys).room).isEqualTo(KeptTileRoom.ALL)
        assertThat(sumUp(roomBytes = 3L, onDevice = setOf(outdoors)).room).isEqualTo(KeptTileRoom.ALL)
        assertThat(sumUp(roomBytes = 9L).tileCount).isEqualTo(2)
    }

    @Test
    fun stadiasAllowanceIsDrawnOnlyWithItsKeyAndPro() {
        assertThat(KeptTileQuota.STADIA.styles.map { it.id })
            .containsExactly(MapStyleId.STADIA_OUTDOORS, MapStyleId.STAMEN_TERRAIN)
            .inOrder()
        assertThat(KeptTileQuota.STADIA.isDrawable(keys, ProEntitlement.ENTITLED)).isTrue()
        assertThat(KeptTileQuota.STADIA.isDrawable(keys, ProEntitlement.NOT_ENTITLED)).isFalse()
        assertThat(KeptTileQuota.STADIA.isDrawable(MapProviderKeys.Empty, ProEntitlement.ENTITLED)).isFalse()
        assertThat(
            KeptTileQuota.STADIA.isDrawable(MapProviderKeys(thunderforestApiKey = "demo-key"), ProEntitlement.ENTITLED)
        ).isFalse()
    }

    private fun refusal(room: KeptTileRoom) =
        KeptTileRefusal(tileCount = 12, room = room, roomSources = emptySet(), othersHoldTiles = true)
}
