package app.openhikes.wear.trail

import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.watch.WatchLinkCodec
import app.openhikes.core.common.watch.WatchLinkPaths
import app.openhikes.core.common.watch.WearableMessage
import app.openhikes.core.common.watch.WearableMessageLink
import app.openhikes.core.model.WatchTrailArrival
import app.openhikes.core.model.WatchTrailReceipt
import app.openhikes.core.model.WatchTrailShelf
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The trails the phone sent, kept on the watch: what arrives, what the hiker removes, and asking
 * the phone whether the copies are current.
 *
 * Which copy wins is [WatchTrailShelf]'s decision; this persists it and answers. A trail is
 * acknowledged ([WatchLinkPaths.TRAIL_RECEIVED]) only to a nearby phone and only for the revision
 * the watch now keeps, so the phone says "sent" exactly when it is.
 */
@Singleton
class WatchTrailRepository @Inject constructor(
    private val link: WearableMessageLink,
    private val store: WatchTrailStore,
    private val clock: OpenHikesClock,
    @ApplicationScope private val scope: CoroutineScope
) {
    private val mutex = Mutex()
    private val mutableShelf = MutableStateFlow<WatchTrailShelf?>(null)

    /** `null` until the file has been read. */
    val shelf: StateFlow<WatchTrailShelf?> = mutableShelf.asStateFlow()

    /** The trail being followed, which a full shelf never drops. */
    @Volatile
    var followingHikeId: String? = null

    fun load(): Job = scope.launch { mutex.withLock { loadedLocked() } }

    fun receive(message: WearableMessage): Job = scope.launch {
        when (message.path) {
            WatchLinkPaths.TRAIL -> WatchLinkCodec.decodeTrail(message.payload)?.let { arrived ->
                val kept = mutex.withLock {
                    val current = loadedLocked()
                    val (next, arrival) = current.accept(
                        trail = arrived.trail,
                        nowEpochMillis = clock.now().toEpochMilli(),
                        followingHikeId = followingHikeId,
                        isRefresh = arrived.isRefresh
                    )
                    if (next != current) commitLocked(next)
                    arrival == WatchTrailArrival.KEPT ||
                        (
                            arrival == WatchTrailArrival.ALREADY_HELD &&
                                current.trail(arrived.trail.hikeId)?.revision == arrived.trail.revision
                            )
                }
                if (kept && isNearby(message.sourceNodeId)) {
                    link.send(
                        message.sourceNodeId,
                        WatchLinkPaths.TRAIL_RECEIVED,
                        WatchLinkCodec.encodeTrailReceipt(WatchTrailReceipt.of(arrived.trail))
                    )
                }
            }
            WatchLinkPaths.TRAIL_GONE -> WatchLinkCodec.decodeTrailsGone(message.payload)?.let { gone ->
                mutex.withLock {
                    val now = clock.now().toEpochMilli()
                    val current = loadedLocked()
                    val next = gone.fold(current) { shelf, hikeId -> shelf.remove(hikeId, now) }
                    if (next != current) commitLocked(next)
                }
            }
        }
    }

    /** The hiker took [hikeId] off the watch: the trail is gone from memory and from the file. */
    suspend fun remove(hikeId: String) {
        mutex.withLock {
            val current = loadedLocked()
            val next = current.remove(hikeId, clock.now().toEpochMilli())
            if (next != current) commitLocked(next)
        }
    }

    /**
     * Names the trails kept here to a nearby phone, which answers with newer copies and with the
     * hikes it no longer has. Nothing is asked with no trails, or with no phone in reach.
     */
    fun checkWithPhone(): Job = scope.launch {
        val held = mutex.withLock { loadedLocked() }.trails.map(WatchTrailReceipt::of)
        if (held.isEmpty()) return@launch
        val payload = WatchLinkCodec.encodeTrailCheck(held)
        link.nearbyPeers(WatchLinkPaths.PHONE_CAPABILITY).forEach { link.send(it, WatchLinkPaths.TRAIL_CHECK, payload) }
    }

    private suspend fun loadedLocked(): WatchTrailShelf =
        mutableShelf.value ?: store.read().also { mutableShelf.value = it }

    private suspend fun commitLocked(shelf: WatchTrailShelf) {
        mutableShelf.value = shelf
        store.write(shelf)
    }

    private suspend fun isNearby(nodeId: String): Boolean = nodeId in link.nearbyPeers(WatchLinkPaths.PHONE_CAPABILITY)
}
