package app.openhikes.core.testing

import app.openhikes.core.common.watch.WaitingWalk
import app.openhikes.core.common.watch.WatchWalkCodec
import app.openhikes.core.common.watch.WatchWalkOutbox
import app.openhikes.core.common.watch.WatchWalkPayload
import app.openhikes.core.common.watch.WatchWalkRefusals
import app.openhikes.core.common.watch.WatchWalkVersion
import app.openhikes.core.common.watch.putWatchWalk
import app.openhikes.core.model.WatchWalk
import app.openhikes.core.model.WatchWalkRejection
import app.openhikes.core.model.WatchWalkRetryCount
import java.io.IOException

/** [WatchWalkOutbox] in memory, oldest first. */
class InMemoryWatchWalkOutbox : WatchWalkOutbox {
    private val walks = linkedMapOf<String, Pair<Long, ByteArray>>()
    var onRead: (String) -> Unit = {}
    var failWrites = false
    var failRemovals = false
    var failReads = false
    var failListing = false

    val walkIds: List<String>
        get() = waiting().map { it.walkId }

    fun walk(walkId: String): WatchWalk? = walks[walkId]?.second?.let(WatchWalkCodec::decode)

    /** Places raw [bytes] directly under [walkId] to test unreadable or misnamed outbox entries. */
    fun putRaw(walkId: String, startedAtEpochMillis: Long, bytes: ByteArray) {
        synchronized(walks) { walks[walkId] = startedAtEpochMillis to bytes }
    }

    override fun waiting(refusals: WatchWalkRefusals): List<WaitingWalk> = synchronized(walks) {
        if (failListing) throw IOException("unreadable")
        walks.map { (id, entry) -> WaitingWalk(id, entry.first, entry.second.size.toLong()) }
            .sortedWith(compareBy<WaitingWalk> { it.startedAtEpochMillis }.thenBy { it.walkId })
    }

    override fun read(walkId: String): ByteArray? = synchronized(walks) {
        if (failReads) throw IOException("unreadable")
        onRead(walkId)
        walks[walkId]?.second
    }

    override fun readForTransfer(walkId: String, refusals: WatchWalkRefusals): WatchWalkPayload? = synchronized(walks) {
        read(walkId)?.let { WatchWalkPayload(checkNotNull(key(walkId)), it) }
    }

    override fun put(walk: WatchWalk): String = synchronized(walks) {
        putWatchWalk(
            walk = walk,
            readExisting = { id ->
                if (failReads) throw IOException("unreadable")
                walks[id]?.second
            },
            writeWalk = { toWrite, replacing ->
                if (failWrites) throw IOException("full")
                walks[toWrite.id] = toWrite.startedAtEpochMillis to WatchWalkCodec.encode(toWrite)
                if (replacing) {
                    rejections.remove(toWrite.id)
                    retryCounts.remove(toWrite.id)
                }
            }
        )
    }

    override fun remove(walkId: String) {
        if (failRemovals) throw IOException("cannot remove")
        synchronized(walks) {
            walks.remove(walkId)
            rejections.remove(walkId)
            retryCounts.remove(walkId)
        }
    }

    override fun removeIfUnchanged(walkId: String, version: WatchWalkVersion, refusals: WatchWalkRefusals): Boolean =
        synchronized(walks) {
            val entry = walks[walkId] ?: return@synchronized false
            if (key(walkId) != version.entryKey || WatchWalkCodec.digest(entry.second) != version.digest) {
                return@synchronized false
            }
            remove(walkId)
            true
        }

    private fun key(walkId: String): String? = walks[walkId]?.let { WaitingWalk(walkId, it.first).entryKey }

    private fun matches(walkId: String, entryKey: String?) =
        walkId in walks && (entryKey == null || key(walkId) == entryKey)

    private val rejections = mutableMapOf<String, WatchWalkRejection>()

    override fun rejection(walkId: String, entryKey: String?): WatchWalkRejection? = synchronized(walks) {
        rejections[walkId].takeIf { matches(walkId, entryKey) }
    }

    override fun markRejected(walkId: String, rejection: WatchWalkRejection, entryKey: String?) {
        if (failWrites) throw IOException("full")
        synchronized(walks) { if (matches(walkId, entryKey)) rejections[walkId] = rejection }
    }

    override fun clearRejections(which: (WatchWalkRejection) -> Boolean) {
        synchronized(walks) {
            rejections.values.removeAll(which)
        }
    }

    private val retryCounts = mutableMapOf<String, WatchWalkRetryCount>()

    override fun retryCount(walkId: String, entryKey: String?): WatchWalkRetryCount? = synchronized(walks) {
        retryCounts[walkId].takeIf { matches(walkId, entryKey) }
    }

    override fun markRetryCount(walkId: String, count: WatchWalkRetryCount, entryKey: String?) {
        if (failWrites) throw IOException("full")
        synchronized(walks) { if (matches(walkId, entryKey)) retryCounts[walkId] = count }
    }
}
