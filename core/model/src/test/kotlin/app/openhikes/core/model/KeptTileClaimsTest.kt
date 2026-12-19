package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class KeptTileClaimsTest {
    private val first = HikeId("first")
    private val second = HikeId("second")

    @Test
    fun aTileNoHikeKeepsNeedsItsBytesOnce() {
        val claims = KeptTileClaims()

        assertThat(claims.decide(first, tile(1))).isEqualTo(KeptTileClaimDecision.NEEDS_BYTES)
        claims.claim(first, tile(1))

        assertThat(claims.decide(first, tile(1))).isEqualTo(KeptTileClaimDecision.ALREADY_CLAIMED)
        assertThat(claims.decide(second, tile(1))).isEqualTo(KeptTileClaimDecision.SHARES_KEPT_TILE)
    }

    @Test
    fun deletingOneHikeKeepsTheTilesAnotherClaims() {
        val claims = KeptTileClaims()
        claims.claim(first, tile(1))
        claims.claim(first, tile(2))
        claims.claim(second, tile(2))

        val orphaned = claims.release(first)

        assertThat(orphaned).containsExactly(tile(1))
        assertThat(claims.isClaimed(tile(2))).isTrue()
        assertThat(claims.claimants(tile(2))).containsExactly(second)
        assertThat(claims.claimCount(first)).isEqualTo(0)
        assertThat(claims.hikes).containsExactly(second)
    }

    @Test
    fun aMovedLineLetsGoOnlyOfWhatItLeft() {
        val claims = KeptTileClaims()
        claims.claim(first, tile(1))
        claims.claim(first, tile(2))
        claims.claim(second, tile(1))

        val orphaned = claims.releaseWhere(first) { it == tile(1) }

        assertThat(orphaned).isEmpty()
        assertThat(claims.claimsOf(first)).containsExactly(tile(2))
        assertThat(claims.claimants(tile(1))).containsExactly(second)
    }

    @Test
    fun theCapRefusesNewTilesButNotSharedOnesAlreadyHeld() {
        val claims = KeptTileClaims(tileCap = 2)
        claims.claim(first, tile(1))
        claims.claim(first, tile(2))
        claims.claim(second, tile(3))

        assertThat(claims.decide(first, tile(3))).isEqualTo(KeptTileClaimDecision.REFUSED_AT_CAP)
        assertThat(claims.decide(first, tile(4))).isEqualTo(KeptTileClaimDecision.REFUSED_AT_CAP)
        assertThat(claims.decide(first, tile(2))).isEqualTo(KeptTileClaimDecision.ALREADY_CLAIMED)
        assertThat(claims.decide(second, tile(4))).isEqualTo(KeptTileClaimDecision.NEEDS_BYTES)
    }

    @Test
    fun theDefaultCapIsThreeThousandTilesPerHike() {
        val claims = KeptTileClaims()
        repeat(KeptTileRules.TILE_CAP_PER_HIKE) { claims.claim(first, tile(it)) }

        assertThat(KeptTileRules.TILE_CAP_PER_HIKE).isEqualTo(3_000)
        assertThat(claims.decide(first, tile(KeptTileRules.TILE_CAP_PER_HIKE))).isEqualTo(
            KeptTileClaimDecision.REFUSED_AT_CAP
        )
    }

    @Test
    fun clearingForgetsEveryClaim() {
        val claims = KeptTileClaims()
        claims.claim(first, tile(1))
        claims.claim(second, tile(2))

        claims.clear()

        assertThat(claims.tiles).isEmpty()
        assertThat(claims.hikes).isEmpty()
    }

    private fun tile(index: Int) = KeptTileKey(KeptTileSource.OPENHIKES_BASEMAP, z = 14, x = index, y = 0)
}
