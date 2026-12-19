package app.openhikes.core.testing

import app.openhikes.core.common.watch.WaitingWalk
import app.openhikes.core.common.watch.WatchWalkCodec
import app.openhikes.core.common.watch.WatchWalkOutbox
import app.openhikes.core.model.WatchWalk
import app.openhikes.core.model.WatchWalkRejection
import app.openhikes.core.model.WatchWalkRetryCount
import java.io.IOException

/** [WatchWalkOutbox] in memory, oldest first. */
class InMemoryWatchWalkOutbox : WatchWalkOutbox {
    private val walks = linkedMapOf<String, Pair<Long, ByteArray>>()
    var failWrites = false
    var failRemovals = false

    val walkIds: List<String>
        get() = waiting().map { it.walkId }

    fun walk(walkId: String): WatchWalk? = walks[walkId]?.second?.let(WatchWalkCodec::decode)

    override fun waiting(): List<WaitingWalk> = synchronized(walks) {
        walks.map { (id, entry) -> WaitingWalk(id, entry.first) }.sortedBy { it.startedAtEpochMillis }
    }

    override fun read(walkId: String): ByteArray? = synchronized(walks) { walks[walkId]?.second }

    override fun put(walk: WatchWalk) {
        if (failWrites) throw IOException("full")
        synchronized(walks) { walks.getOrPut(walk.id) { walk.startedAtEpochMillis to WatchWalkCodec.encode(walk) } }
    }

    override fun remove(walkId: String) {
        if (failRemovals) throw IOException("cannot remove")
        synchronized(walks) {
            walks.remove(walkId)
            rejections.remove(walkId)
            retryCounts.remove(walkId)
        }
    }

    private val rejections = mutableMapOf<String, WatchWalkRejection>()

    override fun rejection(walkId: String): WatchWalkRejection? = synchronized(walks) { rejections[walkId] }

    override fun markRejected(walkId: String, rejection: WatchWalkRejection) {
        if (failWrites) throw IOException("full")
        synchronized(walks) { if (walkId in walks) rejections[walkId] = rejection }
    }

    override fun clearRejection(walkId: String) {
        synchronized(walks) { rejections.remove(walkId) }
    }

    private val retryCounts = mutableMapOf<String, WatchWalkRetryCount>()

    override fun retryCount(walkId: String): WatchWalkRetryCount? = synchronized(walks) { retryCounts[walkId] }

    override fun markRetryCount(walkId: String, count: WatchWalkRetryCount) {
        if (failWrites) throw IOException("full")
        synchronized(walks) { if (walkId in walks) retryCounts[walkId] = count }
    }
}
