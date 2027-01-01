package app.openhikes.core.map

import android.os.SystemClock
import app.openhikes.core.model.TileAddress
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.network.TileNetworkPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import org.maplibre.compose.sources.TileCoordinate
import org.maplibre.compose.sources.VectorTileProvider

/**
 * The composed tiles of one source drawn without their extras because the extras could not be read,
 * and when to ask for each again: as [TileBackoff] says while online, and once the network returns
 * while offline. Shared by the composed water, path and name sources.
 *
 * Such a tile was answered, so invalidating it asks for that tile alone, and it stays drawn as it is
 * until the new one replaces it. A tile whose basemap could not be read is not here: nothing of it is
 * drawn, and [LiveMapTileRetries] keeps its request open.
 */
internal class ExtrasTileRetryTracker(
    private val tileNetworkPolicy: TileNetworkPolicy,
    private val nowMs: () -> Long = SystemClock::elapsedRealtime
) {
    /** [retryAtMs] is `null` while the tile is being asked for again. */
    private class Pending(val backoff: TileBackoff, var retryAtMs: Long?)

    private val lock = Any()
    private val pending: MutableMap<TileCoordinate, Pending> =
        object : LinkedHashMap<TileCoordinate, Pending>(CAPACITY, LOAD_FACTOR, false) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<TileCoordinate, Pending>?): Boolean =
                size > MAX_PENDING_TILES
        }

    /** Notes that [tile] is answered with [extras], as [loadExtras] read them; `null` where it needs none. */
    suspend fun record(tile: TileCoordinate, extras: Result<ByteArray>?) {
        val failure = extras?.exceptionOrNull()
        if (failure == null) {
            synchronized(lock) { pending.remove(tile) }
            return
        }
        val isOnline = tileNetworkPolicy.awaitDecision(TileNetworkPurpose.INTERACTIVE).isAllowed
        synchronized(lock) {
            val entry = pending.getOrPut(tile) { Pending(TileBackoff(), retryAtMs = null) }
            // Offline it is due at once: nothing is asked for until the network is back.
            entry.retryAtMs = nowMs() + if (isOnline) entry.backoff.delayAfter(failure) else 0L
        }
    }

    /**
     * Hands [onInvalidate] each visible tile whose turn has come, for as long as the network may be
     * used: at once when it comes back, then every [RETRY_POLL_INTERVAL_MS].
     */
    suspend fun collectInvalidations(
        isTileVisible: (TileCoordinate) -> Boolean,
        onInvalidate: (TileCoordinate) -> Unit
    ) {
        tileNetworkPolicy.allowsInteractiveRequests.collectLatest { isAllowed ->
            while (isAllowed) {
                popDueRetries(isTileVisible).forEach(onInvalidate)
                delay(RETRY_POLL_INTERVAL_MS)
            }
        }
    }

    /** The visible tiles whose turn has come. One out of view keeps its turn until it is back in view. */
    fun popDueRetries(isTileVisible: (TileCoordinate) -> Boolean): List<TileCoordinate> = synchronized(lock) {
        val currentMs = nowMs()
        val due = pending.filter { (tile, entry) ->
            entry.retryAtMs?.let { it <= currentMs } == true && isTileVisible(tile)
        }
        due.values.forEach { it.retryAtMs = null }
        due.keys.toList()
    }

    private companion object {
        const val RETRY_POLL_INTERVAL_MS = 5_000L
        const val MAX_PENDING_TILES = 256
        const val CAPACITY = 64
        const val LOAD_FACTOR = 0.75f
    }
}

/** The extras at [tile], or why they could not be read: a composed tile is drawn without them. */
internal suspend fun VectorTileProvider.loadExtras(tile: TileCoordinate): Result<ByteArray> =
    runCatching { loadTile(tile) }.onFailure { if (it is CancellationException) throw it }

/**
 * The extras tile that holds this tile's extras: itself down to [extrasMaxZoom], the deepest zoom the
 * extras have, and below that the tile there it lies in, whose extras are cut to it.
 */
internal fun TileCoordinate.extrasTile(extrasMaxZoom: Int): TileCoordinate = if (zoomLevel <= extrasMaxZoom) {
    this
} else {
    val shift = (zoomLevel - extrasMaxZoom).coerceAtMost(MAX_PARENT_SHIFT)
    TileCoordinate(zoomLevel = extrasMaxZoom, x = x shr shift, y = y shr shift)
}

internal fun TileCoordinate.toTileAddress(): TileAddress = TileAddress(z = zoomLevel, x = x.toInt(), y = y.toInt())

internal fun TileAddress.toTileCoordinate(): TileCoordinate =
    TileCoordinate(zoomLevel = z, x = x.toLong(), y = y.toLong())

private const val MAX_PARENT_SHIFT = 22
