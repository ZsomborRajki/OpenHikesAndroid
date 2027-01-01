package app.openhikes.core.map

import app.openhikes.core.model.TileAddress
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch

/**
 * The tiles of a geometry source that were answered without a [Square] they need, and when to ask for
 * each again: when one of its squares arrives, when the network comes back, and [RETRY_AFTER_MILLIS]
 * after it was answered, or once the pause its server asked for is over. Shared by the Hiking Routes
 * and the contour lines.
 *
 * A tile is asked for again the first time after [firstRetryMillis], which is shorter where the source
 * may ask for a square that failed at once: one dropped connection then costs seconds, and a server in
 * trouble one more request before the minutes begin.
 *
 * Invalidation waits until the map is visible. It includes tiles that have scrolled away: only then
 * does MapLibre forget what it was answered and ask again once the tile is shown. An invalidated tile
 * out of view asks for nothing until then.
 */
internal class MissingSquareTileRetries<Square>(private val firstRetryMillis: Long = RETRY_AFTER_MILLIS) {
    private class Pending<Square>(val squares: Set<Square>, val retryAfterMillis: Long) {
        var squareArrived = false
        var networkDue = false
    }

    private val lock = Any()
    private val pending = newestTiles<Pending<Square>>()

    /** The tiles asked for again and not read since. */
    private val askedAgain = newestTiles<Unit>()
    private val marked = Channel<Pending<Square>>(MAX_TRACKED_TILES, BufferOverflow.DROP_OLDEST)

    /** [pausedForMillis] is how long the server is still to be left alone, when that is why squares are missing. */
    fun markIncomplete(tile: TileAddress, squares: Set<Square>, pausedForMillis: Long? = null) {
        val entry = synchronized(lock) {
            val retryAfterMillis = when {
                pausedForMillis != null -> pausedForMillis + TileBackoff.PAUSE_MARGIN_MS
                tile in askedAgain -> RETRY_AFTER_MILLIS
                else -> firstRetryMillis
            }
            Pending(squares, retryAfterMillis).also { pending[tile] = it }
        }
        marked.trySend(entry)
    }

    fun markComplete(tile: TileAddress) {
        synchronized(lock) {
            pending.remove(tile)
            askedAgain.remove(tile)
        }
    }

    suspend fun collect(
        liveMap: LiveMapTileRetries,
        arrivals: Flow<Set<Square>>,
        networkAllowed: StateFlow<Boolean>,
        onInvalidate: (TileAddress) -> Unit
    ) = coroutineScope {
        // Arrivals are not replayed and a wait can end under a covering screen. Keep
        // their decisions with the bounded pending entries until the map can use them.
        val changed = Channel<Unit>(Channel.CONFLATED)
        fun note(update: () -> Unit) {
            synchronized(lock, update)
            changed.trySend(Unit)
        }
        launch {
            arrivals.collect { arrived ->
                note { pending.values.filter { it.squares.any(arrived::contains) }.forEach { it.squareArrived = true } }
            }
        }
        launch {
            networkAllowed.drop(1).filter { it }.collect { note { pending.values.forEach { it.networkDue = true } } }
        }
        launch {
            for (entry in marked) {
                launch {
                    delay(entry.retryAfterMillis)
                    note { entry.networkDue = true }
                }
            }
        }
        while (true) {
            // Check visibility after each wakeup, before removing anything. A queued wakeup can
            // run after the last map leaves but before a visibility collector hears about it.
            liveMap.awaitInSight()
            takeWhere { it.squareArrived || (it.networkDue && networkAllowed.value) }.forEach(onInvalidate)
            changed.receive()
        }
    }

    private fun takeWhere(predicate: (Pending<Square>) -> Boolean): List<TileAddress> = synchronized(lock) {
        val taken = pending.filterValues(predicate).keys.toList()
        for (tile in taken) {
            pending.remove(tile)
            askedAgain[tile] = Unit
        }
        taken
    }

    private fun <Value> newestTiles() = object : LinkedHashMap<TileAddress, Value>(
        MAX_TRACKED_TILES + 1,
        LOAD_FACTOR,
        true
    ) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<TileAddress, Value>?): Boolean =
            size > MAX_TRACKED_TILES
    }

    companion object {
        /** A square that failed may be left alone for a minute by its source, so the tile asks again just after. */
        const val RETRY_AFTER_MILLIS = TileBackoff.FIRST_DELAY_MS
        private const val MAX_TRACKED_TILES = 64
        private const val LOAD_FACTOR = 0.75f
    }
}
