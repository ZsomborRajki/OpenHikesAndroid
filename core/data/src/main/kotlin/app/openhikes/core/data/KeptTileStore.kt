package app.openhikes.core.data

import app.openhikes.core.model.HikeId
import app.openhikes.core.model.KeptTileCorridor
import app.openhikes.core.model.KeptTileKey
import app.openhikes.core.model.KeptTileUsage
import kotlinx.coroutines.flow.StateFlow

/**
 * The map tiles *Auto-Save Tiles* kept near the hikes, so the map around a hike draws with no
 * signal. Device-bound: it lives outside every backup and transfer, and nothing in a hike's
 * portable data names a tile.
 *
 * Tiles are claimed per hike. A tile two hikes claim is stored once, and it is deleted only when
 * the last hike claiming it lets it go: when a hike is deleted ([releaseHike]), when its line is
 * edited and moves away from the tile ([releaseOutside]), or when the hiker deletes every kept tile
 * ([clear]). Nothing else deletes a kept tile: not clearing the map cache, and not a launch whose
 * library could not be opened and reads empty.
 *
 * Every write may fail (a full disk, a folder that cannot be made). A failed keep leaves the map
 * as it was: the tile is simply not kept.
 *
 * A new tile its map's allowance has no room for ([KeepTileOutcome.REFUSED_BY_QUOTA]) is remembered
 * for the hike that was refused it, at the size it was last refused, across launches, until that
 * hike keeps it after all or lets go of it ([KeptTileUsage.refusedByHike]): so the hike can say that
 * part of the map around it is not saved and whether there is room for it now, and a hike whose
 * tiles were all kept says nothing. A larger fresh copy the allowance
 * refuses is not remembered, as the older copy stays and nothing is missing.
 *
 * A hike that let go of its tiles takes no new claims for the rest of the launch, whatever was
 * queued for it before: a deleted hike's offers in flight, or, after a route edit, offers for ground
 * outside its new line. Only [readmit], once the hike was read back from the library afresh, lets it
 * claim again (a hike restored under the same id, or one whose tiles the hiker deleted).
 */
interface KeptTileStore {
    /** What the kept tiles take. [KeptTileUsage.isMeasured] is false until [load] has finished. */
    val usage: StateFlow<KeptTileUsage>

    /** Reads what is kept from disk, once; later calls return at once. */
    suspend fun load()

    /** The kept bytes of [key], or `null` when no hike keeps it. */
    suspend fun read(key: KeptTileKey): ByteArray?

    /**
     * Whether some hike keeps [key], answered from memory without waiting: `false` until [load] has
     * finished. For deciding, on the thread that loads a tile, whether the tile is kept already.
     */
    fun isKept(key: KeptTileKey): Boolean

    /**
     * Claims [key] for [hikeId]. When no hike keeps the tile yet its [bytes] are written first;
     * without them the outcome is [KeepTileOutcome.NEEDS_BYTES] and nothing changes.
     */
    suspend fun keep(hikeId: HikeId, key: KeptTileKey, bytes: ByteArray?): KeepTileOutcome

    /**
     * A fresh copy of [key] just downloaded: it replaces the kept bytes, whichever hikes keep the
     * tile. Nothing happens to a tile no hike keeps. A copy that cannot be written (no room, the
     * provider's quota, a failed write) leaves the older one, except for a source kept only until
     * a fresh copy comes ([app.openhikes.core.model.KeptTileSource.keptOnlyUntilFresh]), whose
     * older copy is then deleted with every claim on it.
     */
    suspend fun refresh(key: KeptTileKey, bytes: ByteArray)

    /** Lets go of every tile [hikeId] keeps, deleting those no other hike claims. */
    suspend fun releaseHike(hikeId: HikeId): Result<Unit>

    /**
     * Lets go of the tiles [hikeId] keeps that lie outside [corridor], its edited line's, deleting
     * those no other hike claims.
     */
    suspend fun releaseOutside(hikeId: HikeId, corridor: KeptTileCorridor): Result<Unit>

    /** Whether [hikeId] let go of its tiles this launch and takes no claims until [readmit]. */
    fun hasReleased(hikeId: HikeId): Boolean

    /** Lets [hikeId], read back from the library after it let go of its tiles, claim tiles again. */
    fun readmit(hikeId: HikeId)

    /**
     * Deletes every kept tile of every hike. On a failure, what could not be deleted is read back
     * from disk, so [usage] shows what is really left.
     */
    suspend fun clear(): Result<Unit>
}

/** What [KeptTileStore.keep] did with one viewed tile. */
enum class KeepTileOutcome {
    /** The tile is now kept for the hike. */
    KEPT,

    /** The hike kept the tile already. */
    ALREADY_KEPT,

    /** No hike keeps the tile and no bytes came with it, so nothing changed. */
    NEEDS_BYTES,

    /** The tile is deeper than its map is ever read offline, so keeping it would waste room. */
    NOT_KEPT_AT_THIS_ZOOM,

    /** The hike keeps as many tiles as one hike may. */
    REFUSED_AT_CAP,

    /**
     * The map's provider allows no more on this device. The store remembers the tile for the hike
     * ([KeptTileUsage.refusedByHike]) until it keeps it or lets go of it.
     */
    REFUSED_BY_QUOTA,

    /**
     * The hike let go of its tiles this launch (it was deleted, or the tile lies outside its edited
     * line), so the offer came from before that and is not kept.
     */
    REFUSED_RELEASED,

    /** The disk is nearly full; tiles are not kept until there is room again. */
    NO_ROOM,

    /** Writing failed. Nothing was kept, and nothing that was kept is lost. */
    FAILED
}
