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
                    val current = loadedLocked() ?: return@withLock false
                    val (next, arrival) = current.accept(
                        trail = arrived.trail,
                        nowEpochMillis = clock.now().toEpochMilli(),
                        followingHikeId = followingHikeId,
                        isRefresh = arrived.isRefresh
                    )
                    val committed = if (next != current) commitLocked(next) else true
                    when (arrival) {
                        WatchTrailArrival.KEPT -> committed
                        WatchTrailArrival.ALREADY_HELD ->
                            current.trail(arrived.trail.hikeId)?.revision == arrived.trail.revision
                        else -> false
                    }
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
                    val current = loadedLocked() ?: return@withLock
                    val next = gone.fold(current) { shelf, hikeId -> shelf.remove(hikeId, now) }
                    if (next != current) commitLocked(next)
                }
            }
        }
    }

    /**
     * The hiker took [hikeId] off the watch: returns `true` only once the removal is on disk (or
     * when the trail was already absent). A failed write leaves the shelf unchanged and returns
     * `false`.
     */
    suspend fun remove(hikeId: String): Boolean = mutex.withLock {
        val current = loadedLocked() ?: return@withLock false
        val next = current.remove(hikeId, clock.now().toEpochMilli())
        if (next != current) commitLocked(next) else true
    }

    /**
     * Names the trails kept here to a nearby phone, which answers with newer copies and with the
     * hikes it no longer has. Nothing is asked with no trails, or with no phone in reach.
     */
    fun checkWithPhone(): Job = scope.launch {
        val held = mutex.withLock { loadedLocked() }?.trails?.map(WatchTrailReceipt::of).orEmpty()
        if (held.isEmpty()) return@launch
        val payload = WatchLinkCodec.encodeTrailCheck(held)
        link.nearbyPeers(WatchLinkPaths.PHONE_CAPABILITY).forEach { link.send(it, WatchLinkPaths.TRAIL_CHECK, payload) }
    }

    private suspend fun loadedLocked(): WatchTrailShelf? {
        mutableShelf.value?.let { return it }
        return when (val result = store.read()) {
            is WatchTrailRead.Loaded -> result.shelf.also { mutableShelf.value = it }
            WatchTrailRead.Failed -> null
        }
    }

    private suspend fun commitLocked(shelf: WatchTrailShelf): Boolean {
        if (!store.write(shelf)) return false
        mutableShelf.value = shelf
        return true
    }

    private suspend fun isNearby(nodeId: String): Boolean = nodeId in link.nearbyPeers(WatchLinkPaths.PHONE_CAPABILITY)
}
