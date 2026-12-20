package app.openhikes.wear.trail

import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.watch.WatchLinkCodec
import app.openhikes.core.common.watch.WatchLinkPaths
import app.openhikes.core.common.watch.WearableMessage
import app.openhikes.core.common.watch.WearableMessageLink
import app.openhikes.core.model.WatchTrail
import app.openhikes.core.model.WatchTrailArrival
import app.openhikes.core.model.WatchTrailReceipt
import app.openhikes.core.model.WatchTrailShelf
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The trails the phone sent, kept on the watch: what arrives, what the hiker removes, and asking
 * the phone whether the copies are current.
 *
 * Which copy wins is [WatchTrailShelf]'s decision; this persists it and answers. A trail is
 * acknowledged ([WatchLinkPaths.TRAIL_RECEIVED]) only to a nearby phone and only for the revision
 * the watch now keeps on disk, so the phone says "sent" exactly when it is.
 *
 * Every change is planned, written, published, and answered under one mutex, so nothing can
 * change the shelf between a write and the receipt for it. The shelf in memory is always the last
 * one durably written: a failed write keeps it, and the next change, receipt, or removal writes
 * again rather than trusting it. A write finishes and publishes even when its caller is cancelled,
 * so memory and disk never part. A follow starts only through [startFollowing], which refuses a
 * trail the write under way drops, so a full shelf never drops a trail whose follow just began.
 */
@Singleton
class WatchTrailRepository @Inject constructor(
    private val link: WearableMessageLink,
    private val store: WatchTrailStore,
    private val clock: OpenHikesClock,
    @ApplicationScope private val scope: CoroutineScope
) {
    private val mutex = Mutex()

    /** Guards [mutableShelf]'s publication, [committing], and [followingHikeId] together. */
    private val followLock = Any()
    private val mutableShelf = MutableStateFlow<WatchTrailShelf?>(null)

    /** The shelf being written, while a write is under way. */
    private var committing: WatchTrailShelf? = null

    /** A write failed since the shelf was last durable; read and written under [mutex]. */
    private var unsynced = false

    /** `null` until the file has been read. */
    val shelf: StateFlow<WatchTrailShelf?> = mutableShelf.asStateFlow()

    /** The trail being followed, which a full shelf never drops. */
    @Volatile
    var followingHikeId: String? = null
        private set

    fun load(): Job = scope.launch { mutex.withLock { loadedLocked() } }

    /**
     * Marks [hikeId] as followed and returns its trail, or `null` (marking nothing) when the
     * shelf does not keep it, [admit] refuses it, or the write under way drops it.
     */
    fun startFollowing(hikeId: String, admit: (WatchTrail) -> Boolean = { true }): WatchTrail? =
        synchronized(followLock) {
            val trail = mutableShelf.value?.trail(hikeId)?.takeIf(admit) ?: return null
            val writing = committing
            if (writing != null && writing.trail(hikeId) == null) return null
            followingHikeId = hikeId
            trail
        }

    fun stopFollowing() {
        synchronized(followLock) { followingHikeId = null }
    }

    fun receive(message: WearableMessage): Job = scope.launch {
        when (message.path) {
            WatchLinkPaths.TRAIL -> WatchLinkCodec.decodeTrail(message.payload)?.let { arrived ->
                // Asked before taking the mutex; the receipt itself goes out under it, after the
                // shelf is checked, so no change can slip between the check and the answer.
                val nearby = isNearby(message.sourceNodeId)
                mutex.withLock {
                    val current = loadedLocked() ?: return@withLock
                    val (next, arrival) = synchronized(followLock) {
                        current.accept(
                            trail = arrived.trail,
                            nowEpochMillis = clock.now().toEpochMilli(),
                            followingHikeId = followingHikeId,
                            isRefresh = arrived.isRefresh
                        ).also { (planned, _) -> committing = planned }
                    }
                    val committed = commitIfNeededLocked(current, next)
                    val keepsThisRevision = when (arrival) {
                        WatchTrailArrival.KEPT -> true
                        WatchTrailArrival.ALREADY_HELD ->
                            next.trail(arrived.trail.hikeId)?.revision == arrived.trail.revision
                        else -> false
                    }
                    if (committed && keepsThisRevision && nearby) {
                        link.send(
                            message.sourceNodeId,
                            WatchLinkPaths.TRAIL_RECEIVED,
                            WatchLinkCodec.encodeTrailReceipt(WatchTrailReceipt.of(arrived.trail))
                        )
                    }
                }
            }
            WatchLinkPaths.TRAIL_GONE -> WatchLinkCodec.decodeTrailsGone(message.payload)?.let { gone ->
                mutex.withLock {
                    val now = clock.now().toEpochMilli()
                    val current = loadedLocked() ?: return@withLock
                    commitIfNeededLocked(current, gone.fold(current) { shelf, hikeId -> shelf.remove(hikeId, now) })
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
        commitIfNeededLocked(current, current.remove(hikeId, clock.now().toEpochMilli()))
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
            is WatchTrailRead.Loaded -> result.shelf.also { synchronized(followLock) { mutableShelf.value = it } }
            WatchTrailRead.Failed -> null
        }
    }

    /**
     * Writes [next] when it differs from [current] or the last write failed, and publishes it once
     * durable; `true` when the shelf on disk is [next]. Finishes even if the caller is cancelled.
     */
    private suspend fun commitIfNeededLocked(current: WatchTrailShelf, next: WatchTrailShelf): Boolean {
        if (next == current && !unsynced) {
            synchronized(followLock) { committing = null }
            return true
        }
        synchronized(followLock) { committing = next }
        return withContext(NonCancellable) {
            var written = false
            try {
                written = store.write(next)
            } finally {
                synchronized(followLock) {
                    if (written) mutableShelf.value = next
                    committing = null
                }
                unsynced = !written
            }
            written
        }
    }

    private suspend fun isNearby(nodeId: String): Boolean = nodeId in link.nearbyPeers(WatchLinkPaths.PHONE_CAPABILITY)
}
