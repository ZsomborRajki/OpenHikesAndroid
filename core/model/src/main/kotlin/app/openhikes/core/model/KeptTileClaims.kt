package app.openhikes.core.model

/**
 * Which hikes keep which tiles. A tile is one file however many hikes claim it, and it goes only
 * when the last of them lets it go, so deleting one hike never takes a tile another still uses.
 *
 * Not thread-safe: the store that owns it serializes every change.
 */
class KeptTileClaims(private val tileCap: Int = KeptTileRules.TILE_CAP_PER_HIKE) {
    private val hikesByTile = HashMap<KeptTileKey, MutableSet<HikeId>>()
    private val tilesByHike = HashMap<HikeId, MutableSet<KeptTileKey>>()

    /** What a claim by [hikeId] on [key] would do. */
    fun decide(hikeId: HikeId, key: KeptTileKey): KeptTileClaimDecision {
        val claimants = hikesByTile[key]
        return when {
            claimants != null && hikeId in claimants -> KeptTileClaimDecision.ALREADY_CLAIMED
            claimCount(hikeId) >= tileCap -> KeptTileClaimDecision.REFUSED_AT_CAP
            claimants.isNullOrEmpty() -> KeptTileClaimDecision.NEEDS_BYTES
            else -> KeptTileClaimDecision.SHARES_KEPT_TILE
        }
    }

    /** Records [hikeId]'s claim on [key]. The caller decided first and kept the bytes. */
    fun claim(hikeId: HikeId, key: KeptTileKey) {
        hikesByTile.getOrPut(key) { LinkedHashSet() } += hikeId
        tilesByHike.getOrPut(hikeId) { LinkedHashSet() } += key
    }

    /** Drops every claim [hikeId] holds and returns the tiles no hike claims any longer. */
    fun release(hikeId: HikeId): Set<KeptTileKey> = releaseWhere(hikeId) { true }

    /**
     * Drops [hikeId]'s claims on the tiles [shouldRelease] picks, for a hike whose line moved, and
     * returns the tiles no hike claims any longer.
     */
    fun releaseWhere(hikeId: HikeId, shouldRelease: (KeptTileKey) -> Boolean): Set<KeptTileKey> {
        val held = tilesByHike[hikeId] ?: return emptySet()
        val released = held.filter(shouldRelease)
        val orphaned = LinkedHashSet<KeptTileKey>()
        for (key in released) {
            held -= key
            val claimants = hikesByTile[key] ?: continue
            claimants -= hikeId
            if (claimants.isEmpty()) {
                hikesByTile -= key
                orphaned += key
            }
        }
        if (held.isEmpty()) tilesByHike -= hikeId
        return orphaned
    }

    /** Forgets every claim, for deleting every kept tile. */
    fun clear() {
        hikesByTile.clear()
        tilesByHike.clear()
    }

    fun claimCount(hikeId: HikeId): Int = tilesByHike[hikeId]?.size ?: 0

    fun claimsOf(hikeId: HikeId): Set<KeptTileKey> = tilesByHike[hikeId]?.toSet().orEmpty()

    fun claimants(key: KeptTileKey): Set<HikeId> = hikesByTile[key]?.toSet().orEmpty()

    fun isClaimed(key: KeptTileKey): Boolean = !hikesByTile[key].isNullOrEmpty()

    val hikes: Set<HikeId>
        get() = tilesByHike.keys.toSet()

    val tiles: Set<KeptTileKey>
        get() = hikesByTile.keys.toSet()
}

/** What [KeptTileClaims.decide] found for one viewed tile. */
enum class KeptTileClaimDecision {
    /** The hike keeps the tile already; nothing to do. */
    ALREADY_CLAIMED,

    /** Another hike keeps the tile: claiming it costs no bytes. */
    SHARES_KEPT_TILE,

    /** No hike keeps the tile: its bytes must be written before it is claimed. */
    NEEDS_BYTES,

    /** The hike keeps [KeptTileRules.TILE_CAP_PER_HIKE] tiles already. */
    REFUSED_AT_CAP
}
