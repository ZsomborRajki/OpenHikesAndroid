package app.openhikes.core.map

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred

/**
 * At most [limit] map requests in flight, handed out as MapLibre Native's own loader hands them
 * out (`OnlineFileSource`'s pending queue): first come first served, except that a waiting request
 * of regular priority always goes before one of low priority. MapLibre marks low the requests that
 * only revalidate a style, TileJSON, sprite or glyph range it already drew from its cache, so those
 * never hold up the tiles of an area the hiker has just moved to.
 *
 * A request cancelled while it waits leaves the queue; one cancelled just as it was handed a slot
 * passes the slot on, so no slot is ever lost.
 */
internal class MapRequestSlots(private val limit: Int) {
    private val lock = Any()
    private var taken = 0
    private val regular = ArrayDeque<CompletableDeferred<Unit>>()
    private val low = ArrayDeque<CompletableDeferred<Unit>>()

    suspend fun <T> withSlot(lowPriority: Boolean, block: suspend () -> T): T {
        acquire(lowPriority)
        try {
            return block()
        } finally {
            release()
        }
    }

    private suspend fun acquire(lowPriority: Boolean) {
        val turn = synchronized(lock) {
            if (taken < limit) {
                taken++
                return
            }
            CompletableDeferred<Unit>().also { (if (lowPriority) low else regular).addLast(it) }
        }
        try {
            turn.await()
        } catch (cancelled: CancellationException) {
            synchronized(lock) {
                // Still queued: it simply leaves. Already handed a slot: the slot goes to the next.
                if (!regular.remove(turn) && !low.remove(turn)) handOnLocked()
            }
            throw cancelled
        }
    }

    private fun release() = synchronized(lock) { handOnLocked() }

    private fun handOnLocked() {
        val next = regular.removeFirstOrNull() ?: low.removeFirstOrNull()
        if (next != null) next.complete(Unit) else taken--
    }
}
