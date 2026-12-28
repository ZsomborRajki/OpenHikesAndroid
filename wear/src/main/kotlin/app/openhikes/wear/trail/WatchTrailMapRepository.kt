package app.openhikes.wear.trail

import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.watch.WatchLinkPaths
import app.openhikes.core.common.watch.WatchMapPicture
import app.openhikes.core.common.watch.WatchMapRequest
import app.openhikes.core.common.watch.WatchTrailMapCodec
import app.openhikes.core.common.watch.WatchWalkRecordingCheck
import app.openhikes.core.common.watch.WearableMessage
import app.openhikes.core.common.watch.WearableMessageLink
import app.openhikes.core.common.watch.isNearbyPhone
import app.openhikes.core.model.TileAddress
import app.openhikes.core.model.WatchMapBlock
import app.openhikes.core.model.WatchTrail
import app.openhikes.core.model.WatchTrailMap
import app.openhikes.core.model.WatchTrailShelf
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.consumeEach
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The map behind the trails kept on the watch: asks the phone for the pictures a trail still lacks
 * ([WatchTrailMap]), keeps them, and lets go of those no kept trail needs.
 *
 * ## The watch asks
 *
 * What is missing follows from the kept trails and the files on disk, so nothing has to be
 * remembered between tries: a round names one block of squares after another to the nearby phone and
 * waits for a picture of each. A phone out of reach, or one that answers nothing in
 * [ANSWER_TIMEOUT_MILLIS], ends the round, and so does a watch with no room for a picture.
 * [MAX_BLOCKS_REFUSED] blocks in a row that the phone could draw nothing of, as with no connection,
 * end only that trail's turn: the ground of the next one may be downloaded. The next round starts with
 * whatever is still missing. A trail is followed the same with none of its pictures: its line is drawn
 * on plain ground.
 *
 * A round runs when a trail arrives and when the app is opened, which the hiker did. One started
 * because the phone came back in reach, or because a picture arrived that no round waits for (Android
 * closed the app in the middle of one, or it gave up too soon), is nobody's ask, so it sends nothing
 * while a hike is being recorded on either device ([WatchWalkRecordingCheck]), as with the walks kept
 * for the phone: like those, it waits before each block while the watch is asking the phone.
 */
@Singleton
class WatchTrailMapRepository @Inject constructor(
    private val link: WearableMessageLink,
    private val store: WatchMapPictureStore,
    private val trails: WatchTrailRepository,
    private val recording: WatchWalkRecordingCheck,
    @ApplicationScope private val scope: CoroutineScope
) {
    private val started = AtomicBoolean(false)
    private val asks = Channel<Unit>(Channel.CONFLATED)
    private val hikerAsked = AtomicBoolean(false)

    /** Guards the files, and [mutableHeld] with them. */
    private val mutex = Mutex()
    private val mutableHeld = MutableStateFlow<Set<TileAddress>?>(null)

    /** What the shelf and any older copy still being followed need; read and written under [mutex]. */
    private var needed: Set<TileAddress> = emptySet()
    private var neededBy: WatchTrailShelf? = null
    private var neededByFollow: WatchTrail? = null

    /** The squares asked for and not yet answered. */
    private val awaited = MutableStateFlow<Set<TileAddress>>(emptySet())

    /** Whether the phone drew any square of the block under way. */
    private val drewAny = AtomicBoolean(false)

    /** Whether a picture of the block under way could not be written. */
    private val isFull = AtomicBoolean(false)

    /** The squares there are pictures of; `null` until the files have been listed. */
    val held: StateFlow<Set<TileAddress>?> = mutableHeld.asStateFlow()

    /** Looks for missing pictures; [asked] when the hiker did something that calls for them. */
    fun fetch(asked: Boolean) {
        followShelf()
        if (asked) hikerAsked.set(true)
        asks.trySend(Unit)
    }

    fun receive(message: WearableMessage): Job = scope.launch {
        val picture = WatchTrailMapCodec.decodePicture(message.payload) ?: return@launch
        if (!link.isNearbyPhone(message.sourceNodeId)) return@launch
        // The picture may be what started this process: which squares are needed is still on disk.
        trails.load().join()
        val isKept = picture.image != null && keep(picture)
        if (isKept) drewAny.set(true)
        val isLate = picture.square !in awaited.value
        awaited.update { it - picture.square }
        if (isKept && isLate) fetch(asked = false)
    }

    /** The encoded picture of [square], or `null` when there is none. */
    suspend fun read(square: TileAddress): ByteArray? = store.read(square)

    /** The picture of [square] does not decode: it is let go, and asked for in the next round. */
    suspend fun discard(square: TileAddress) = mutex.withLock {
        store.delete(listOf(square))
        mutableHeld.update { it?.minus(square) }
    }

    /**
     * From the first call on, lets go of the pictures no kept or followed trail needs, and runs the rounds
     * one at a time. Asks the phone for nothing by itself: a removal, too, may be what started this
     * process.
     */
    fun followShelf() {
        if (!started.compareAndSet(false, true)) return
        scope.launch {
            combine(trails.shelf.filterNotNull(), trails.followedTrail) { _, _ -> }.collect { letGoOfUnneeded() }
        }
        scope.launch { asks.consumeEach { round(asked = hikerAsked.getAndSet(false)) } }
    }

    private suspend fun round(asked: Boolean) {
        trails.load().join()
        val phone = link.nearbyPeers(WatchLinkPaths.PHONE_CAPABILITY).firstOrNull() ?: return
        trails.shelf.value?.trails.orEmpty().all { trail -> fetchMap(phone, trail, asked) }
    }

    /** Asks for what [trail] lacks. `false` when the round is over, for the trails after it too. */
    private suspend fun fetchMap(phone: String, trail: WatchTrail, asked: Boolean): Boolean {
        val blocks = WatchMapBlock.of(missing(trail)).iterator()
        var refused = 0
        var goesOn = true
        while (goesOn && refused < MAX_BLOCKS_REFUSED && blocks.hasNext()) {
            if (!asked) recording.refreshIfUnknown()
            goesOn = (asked || !recording.mayBeRecording()) && request(phone, trail, blocks.next()) && !isFull.get()
            refused = if (drewAny.get()) 0 else refused + 1
        }
        return goesOn
    }

    /** `false` when the phone could not be asked, or stopped answering. */
    private suspend fun request(phone: String, trail: WatchTrail, block: WatchMapBlock): Boolean {
        // Removed since the round began: nothing of it is asked for any more.
        if (trails.shelf.value?.trail(trail.hikeId) == null) return true
        drewAny.set(false)
        isFull.set(false)
        awaited.value = block.squares.toSet()
        val payload = WatchTrailMapCodec.encodeRequest(WatchMapRequest(trail.hikeId, block))
        // Looked up again for each block: a phone that went out of reach since the last may still be
        // connected through Google's servers, and nothing of a hike goes that way.
        val isAsked = link.isNearbyPhone(phone) && link.send(phone, WatchLinkPaths.TRAIL_MAP_REQUEST, payload)
        // Counted from what each wait saw, never read a second time: an answer may come in between.
        var left: Int? = if (isAsked) block.squares.size else null
        while (left != null && left > 0) {
            val before: Int = left
            left = withTimeoutOrNull(ANSWER_TIMEOUT_MILLIS) { awaited.first { it.size < before } }?.size
        }
        awaited.value = emptySet()
        return left != null
    }

    private suspend fun missing(trail: WatchTrail): List<TileAddress> {
        val have = mutex.withLock { heldLocked() }
        return WatchTrailMap(trail).squares.filter { it !in have }
    }

    /** Keeps [picture] when a kept trail needs it; one that comes after its trail was removed is dropped. */
    private suspend fun keep(picture: WatchMapPicture): Boolean = mutex.withLock {
        val image = picture.image
        if (image == null || picture.square !in neededLocked()) return@withLock false
        val isWritten = store.write(picture.square, image)
        if (isWritten) mutableHeld.value = heldLocked() + picture.square else isFull.set(true)
        isWritten
    }

    private suspend fun letGoOfUnneeded() = mutex.withLock {
        val unneeded = heldLocked() - neededLocked()
        if (unneeded.isNotEmpty()) {
            store.delete(unneeded)
            mutableHeld.update { it?.minus(unneeded) }
        }
    }

    /**
     * A refresh can move the whole line. Keep the old ground until Stop, even though only the new
     * line is asked for. Read both values here so a queued cleanup always uses the latest pin.
     */
    private fun neededLocked(): Set<TileAddress> {
        val (shelf, followed) = trails.mapSources()
        val pinned = followed?.takeUnless { shelf?.trail(it.hikeId) === it }
        if (shelf !== neededBy || pinned !== neededByFollow) {
            val squares = shelf?.trails.orEmpty().flatMapTo(HashSet()) { WatchTrailMap(it).squares }
            if (pinned != null) squares.addAll(WatchTrailMap(pinned).squares)
            needed = squares
            neededBy = shelf
            neededByFollow = pinned
        }
        return needed
    }

    private suspend fun heldLocked(): Set<TileAddress> =
        mutableHeld.value ?: store.held().also { mutableHeld.value = it }

    companion object {
        /**
         * How long the next picture may take: the phone gives one drawing up to 30 seconds, and may
         * have to start first.
         */
        const val ANSWER_TIMEOUT_MILLIS = 45_000L

        /** Of one trail, in a row. */
        const val MAX_BLOCKS_REFUSED = 2
    }
}
