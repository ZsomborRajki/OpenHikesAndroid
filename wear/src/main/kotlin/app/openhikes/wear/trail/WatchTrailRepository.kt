package app.openhikes.wear.trail

import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.watch.WatchLinkCodec
import app.openhikes.core.common.watch.WatchLinkPaths
import app.openhikes.core.common.watch.WearableMessage
import app.openhikes.core.common.watch.WearableMessageLink
import app.openhikes.core.common.watch.isNearbyPhone
import app.openhikes.core.common.watch.sendToNearbyPeers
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
 *
 * The phone's own changes never reach a follow under way: a newer copy waits on the shelf for the next
 * one, and a trail whose hike was deleted there goes when its follow stops ([goneAfterFollow]).
 */
@Singleton
class WatchTrailRepository @Inject constructor(
    private val link: WearableMessageLink,
    private val store: WatchTrailStore,
    private val clock: OpenHikesClock,
    @ApplicationScope private val scope: CoroutineScope
) {
    private val mutex = Mutex()

    /** Guards [mutableShelf]'s publication, [committing], and [mutableFollowedTrail] together. */
    private val followLock = Any()
    private val mutableShelf = MutableStateFlow<WatchTrailShelf?>(null)

    /** The shelf being written, while a write is under way. */
    private var committing: WatchTrailShelf? = null

    /** A write failed since the shelf was last durable; read and written under [mutex]. */
    private var unsynced = false

    /** `null` until the file has been read. */
    val shelf: StateFlow<WatchTrailShelf?> = mutableShelf.asStateFlow()

    private val mutableFollowedTrail = MutableStateFlow<WatchTrail?>(null)

    /** The exact copy pinned at Start, even when the phone replaces it on the shelf. */
    val followedTrail: StateFlow<WatchTrail?> = mutableFollowedTrail.asStateFlow()

    /**
     * The followed trail, once the phone said its hike is gone; guarded by [followLock]. In memory only:
     * a process that ends takes the follow with it, and the next check has the trail removed.
     */
    private var goneAfterFollow: String? = null

    /** The trail being followed, which a full shelf never drops. */
    val followingHikeId: String? get() = followedTrail.value?.hikeId

    /** Read these together so a cleanup cannot pair an earlier shelf with a later Stop. */
    internal fun mapSources(): Pair<WatchTrailShelf?, WatchTrail?> = synchronized(followLock) {
        shelf.value to followedTrail.value
    }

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
            mutableFollowedTrail.value = trail
            trail
        }

    fun stopFollowing() {
        val gone = synchronized(followLock) {
            mutableFollowedTrail.value = null
            goneAfterFollow.also { goneAfterFollow = null }
        }
        if (gone != null) scope.launch { removeGone(listOf(gone)) }
    }

    fun receive(message: WearableMessage): Job = scope.launch {
        when (message.path) {
            WatchLinkPaths.TRAIL -> WatchLinkCodec.decodeTrail(message.payload)?.let { arrived ->
                // Allow removal during discovery. Check again after writing, under the mutex, so
                // neither a removed copy nor a phone that went away gets a receipt.
                val nearby = link.isNearbyPhone(message.sourceNodeId)
                mutex.withLock {
                    val current = loadedLocked() ?: return@withLock
                    val (next, arrival) = synchronized(followLock) {
                        current.accept(
                            trail = arrived.trail,
                            nowEpochMillis = clock.now().toEpochMilli(),
                            followingHikeId = followingHikeId,
                            isRefresh = arrived.isRefresh
                        ).also { (planned, arrival) ->
                            committing = planned
                            // The phone has the hike again.
                            if (arrival == WatchTrailArrival.KEPT && goneAfterFollow == arrived.trail.hikeId) {
                                goneAfterFollow = null
                            }
                        }
                    }
                    val committed = commitIfNeededLocked(current, next)
                    val keepsThisRevision = when (arrival) {
                        WatchTrailArrival.KEPT -> true
                        WatchTrailArrival.ALREADY_HELD ->
                            next.trail(arrived.trail.hikeId)?.revision == arrived.trail.revision
                        else -> false
                    }
                    if (committed && keepsThisRevision && nearby) {
                        acknowledge(message.sourceNodeId, arrived.trail)
                    }
                }
            }
            WatchLinkPaths.TRAIL_GONE -> WatchLinkCodec.decodeTrailsGone(message.payload)?.let { removeGone(it) }
        }
    }

    /** Removes the trails of hikes the phone no longer has; one being followed waits for the follow to stop. */
    private suspend fun removeGone(hikeIds: List<String>) = mutex.withLock {
        val now = clock.now().toEpochMilli()
        val current = loadedLocked() ?: return@withLock
        // Planned under the lock a follow starts under, so none can start on a trail this drops.
        val next = synchronized(followLock) {
            val followed = followingHikeId?.takeIf { it in hikeIds }
            if (followed != null) goneAfterFollow = followed
            (hikeIds - setOfNotNull(followed))
                .fold(current) { shelf, hikeId -> shelf.remove(hikeId, now) }
                .also { committing = it }
        }
        commitIfNeededLocked(current, next)
    }

    private suspend fun acknowledge(phone: String, trail: WatchTrail) {
        val payload = WatchLinkCodec.encodeTrailReceipt(WatchTrailReceipt.of(trail))
        if (link.isNearbyPhone(phone)) link.send(phone, WatchLinkPaths.TRAIL_RECEIVED, payload)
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
        link.sendToNearbyPeers(WatchLinkPaths.PHONE_CAPABILITY, WatchLinkPaths.TRAIL_CHECK, payload)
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
}
