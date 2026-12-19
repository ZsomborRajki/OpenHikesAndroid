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
            refusedByHike = mapOf(refusedHike to mapOf(KeptTileQuota.STADIA to 12)),
            fullQuotas = setOf(KeptTileQuota.STADIA),
            isMeasured = true
        )

        assertThat(usage.shortfall(refusedHike) { true })
            .isEqualTo(KeptTileShortfall(quota = KeptTileQuota.STADIA, tileCount = 12, isFull = true))
        assertThat(usage.shortfall(completeHike) { true }).isNull()
    }

    @Test
    fun onceThereIsRoomAgainTheHikeStillMissesWhatItHasNotKeptSince() {
        val usage = KeptTileUsage(
            refusedByHike = mapOf(refusedHike to mapOf(KeptTileQuota.STADIA to 12)),
            isMeasured = true
        )

        assertThat(usage.shortfall(refusedHike) { true }?.isFull).isFalse()
        assertThat(usage.shortfall(refusedHike) { true }?.tileCount).isEqualTo(12)
    }

    @Test
    fun aHikeAtTheTileCapMissesNothingForTheAllowance() {
        val usage = KeptTileUsage(
            tilesByHike = mapOf(refusedHike to KeptTileRules.TILE_CAP_PER_HIKE),
            refusedByHike = mapOf(refusedHike to mapOf(KeptTileQuota.STADIA to 1)),
            fullQuotas = setOf(KeptTileQuota.STADIA),
            isMeasured = true
        )

        assertThat(usage.shortfall(refusedHike) { true }).isNull()
    }

    @Test
    fun aMapTheHikerCannotUseNowSaysNothing() {
        val usage = KeptTileUsage(
            refusedByHike = mapOf(refusedHike to mapOf(KeptTileQuota.STADIA to 12)),
            fullQuotas = setOf(KeptTileQuota.STADIA),
            isMeasured = true
        )

        assertThat(usage.shortfall(refusedHike) { it.isDrawable(keys, ProEntitlement.NOT_ENTITLED) }).isNull()
        assertThat(usage.shortfall(refusedHike) { it.isDrawable(MapProviderKeys.Empty, ProEntitlement.ENTITLED) })
            .isNull()
        assertThat(usage.shortfall(refusedHike) { it.isDrawable(keys, ProEntitlement.ENTITLED) }).isNotNull()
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
}
