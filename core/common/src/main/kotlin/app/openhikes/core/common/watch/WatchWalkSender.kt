package app.openhikes.core.common.watch

import app.openhikes.core.common.AppVersionCode
import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.model.WatchQueueHold
import app.openhikes.core.model.WatchWalkAnswer
import app.openhikes.core.model.WatchWalkChunk
import app.openhikes.core.model.WatchWalkOffer
import app.openhikes.core.model.WatchWalkRejection
import app.openhikes.core.model.WatchWalkRetryPolicy
import app.openhikes.core.model.WatchWalkTransfer
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The walks this watch keeps for its phone, as its screens show them: [waitingIds] are on the
 * watch still, oldest first, and [rejectedIds] those of them the phone would not store, which wait
 * for something to change, or for the hiker to try again or discard them.
 */
data class WaitingWalks(
    val isLoaded: Boolean = false,
    val waitingIds: List<String> = emptyList(),
    val rejectedIds: Set<String> = emptySet()
)

/**
 * Hands the stopped walks in [WatchWalkOutbox] to the phone, oldest first, in chunks over the
 * nearby link ([WatchWalkTransfer]), and deletes each only once the phone answers that it stored
 * it ([WatchWalkAnswer.Stored]).
 *
 * A round of sending starts when the app starts, when a walk is saved, when the phone comes back
 * in reach, and when the phone asks ([WatchLinkPaths.WALK_REQUEST], which it does as its app
 * starts); one round runs at a time, and an ask during one runs another after it. A round that
 * leaves a walk unsent (no phone in reach, no answer, or a phone that cannot store now) tries again
 * after [WatchWalkRetryPolicy]'s wait, for as long as the app's process lives; after that, the next
 * start, reach, or ask does.
 *
 * A walk the phone rejects ([WatchWalkAnswer.Rejected]) is kept and shown, and the rejection is
 * remembered across restarts ([WatchWalkRejection]): those bytes are not sent again, whole, on every
 * start, until something changed. The phone asking for walks from another version of its app, the
 * watch's app updated, or the hiker's Try again lets it go; the hiker can discard the walk instead.
 *
 * Nothing goes that the watch's recorder may still replace ([WatchQueueHold]): no walk at all until
 * the recorder has read the journal the last process left, and never the walk it records or waits
 * on the hiker about. The recorder sets the [hold]; one that lets a walk go starts a round.
 */
@Singleton
class WatchWalkSender @Inject constructor(
    private val link: WearableMessageLink,
    private val outbox: WatchWalkOutbox,
    @AppVersionCode private val appVersion: Long,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    @ApplicationScope private val scope: CoroutineScope
) : WearableLinkReceiver {
    private val lock = Any()
    private val mutableWaiting = MutableStateFlow(WaitingWalks())
    private val latestAnswer = MutableStateFlow<WatchWalkAnswer?>(null)
    private var round: Job? = null
    private var roundAgain = false
    private var retry: Job? = null
    private var failedRounds = 0
    private val currentHold = MutableStateFlow<WatchQueueHold>(WatchQueueHold.Everything)

    /** Rejections this run that could not be written down; under [lock]. */
    private val rejectedThisRun = mutableSetOf<String>()

    val waiting: StateFlow<WaitingWalks> = mutableWaiting.asStateFlow()

    /** Starts a round of sending, or another after the one under way. */
    fun send() {
        synchronized(lock) {
            if (round?.isActive == true) {
                roundAgain = true
                return
            }
            retry?.cancel()
            round = scope.launch { runRounds() }
        }
    }

    /** Which walks the recorder holds back from now on; a hold that lets one go starts a round. */
    fun hold(next: WatchQueueHold) {
        val previous = currentHold.getAndUpdate { next }
        if (previous.releases(next)) send()
    }

    override fun receive(message: WearableMessage) {
        when (message.path) {
            WatchLinkPaths.WALK_ANSWER ->
                WatchWalkTransferCodec.decodeAnswer(message.payload)?.let { latestAnswer.value = it }
            WatchLinkPaths.WALK_REQUEST -> WatchWalkTransferCodec.decodeWalkRequest(
                message.payload
            )?.let { phoneVersion ->
                scope.launch {
                    forgetRejections { it.phoneVersion != phoneVersion }
                    send()
                }
            }
        }
    }

    /** The hiker's Try again: every rejected walk is offered again. */
    fun retryRejected(): Job = scope.launch {
        forgetRejections { true }
        send()
    }

    /** The hiker's Discard, confirmed: deletes the walk the phone rejected, [walkId], from the watch. */
    fun discardRejected(walkId: String): Job = scope.launch {
        if (walkId !in mutableWaiting.value.rejectedIds) return@launch
        withContext(ioDispatcher) { runCatching { outbox.remove(walkId) } }
        reload()
    }

    private suspend fun forgetRejections(which: (WatchWalkRejection) -> Boolean) {
        withContext(ioDispatcher) {
            outbox.waiting().forEach { walk ->
                val rejection = runCatching { outbox.rejection(walk.walkId) }.getOrNull()
                if (rejection != null && which(rejection)) runCatching { outbox.clearRejection(walk.walkId) }
            }
        }
        synchronized(lock) { rejectedThisRun.clear() }
        reload()
    }

    override fun peerReachabilityChanged(capability: String, isNearbyReachable: Boolean) {
        if (capability == WatchLinkPaths.PHONE_CAPABILITY && isNearbyReachable) send()
    }

    private suspend fun runRounds() {
        do {
            synchronized(lock) { roundAgain = false }
            val allSent = sendWaiting()
            val again = synchronized(lock) {
                if (allSent) failedRounds = 0 else failedRounds += 1
                roundAgain
            }
        } while (again)
        synchronized(lock) {
            if (failedRounds > 0 && mutableWaiting.value.waitingIds.any(::isOffered)) {
                val wait = WatchWalkRetryPolicy.delayMillis(failedRounds)
                retry = scope.launch {
                    delay(wait)
                    send()
                }
            }
        }
    }

    /** One round: `true` when nothing is left that the phone has not stored or rejected. */
    private suspend fun sendWaiting(): Boolean {
        val pending = reload().filter { isOffered(it.walkId) }
        if (pending.isEmpty()) return true
        val phone = link.nearbyPeers(WatchLinkPaths.PHONE_CAPABILITY).firstOrNull()
        // Oldest first. A walk the phone cannot take now ends the round; the next round tries again.
        // The hold is asked again before each walk, since the recorder may set it meanwhile.
        val delivered = phone != null && pending.all { !isOffered(it.walkId) || deliver(phone, it.walkId) }
        return delivered && reload().none { isOffered(it.walkId) }
    }

    /** Whether a round offers [walkId]: neither rejected this run nor held back by the recorder. */
    private fun isOffered(walkId: String): Boolean =
        walkId !in mutableWaiting.value.rejectedIds && !currentHold.value.holds(walkId)

    /** Sends one walk: `false` when the round should stop and try later. */
    private suspend fun deliver(phone: String, walkId: String): Boolean {
        val bytes = withContext(ioDispatcher) { outbox.readOrNull(walkId) } ?: return true
        return when (val answer = transfer(phone, walkId, bytes)) {
            is WatchWalkAnswer.Stored -> {
                withContext(ioDispatcher) { outbox.remove(walkId) }
                reload()
                true
            }
            is WatchWalkAnswer.Rejected -> {
                val rejection = WatchWalkRejection(WatchWalkCodec.digest(bytes), answer.phoneVersion, appVersion)
                val written = withContext(ioDispatcher) {
                    runCatching { outbox.markRejected(walkId, rejection) }.isSuccess
                }
                if (!written) synchronized(lock) { rejectedThisRun += walkId }
                reload()
                true
            }
            else -> false
        }
    }

    /**
     * Offers one walk and sends the chunks the phone asks for until it says it stored or rejected
     * the walk; `null` or [WatchWalkAnswer.Unavailable] when the round should stop and try later.
     */
    private suspend fun transfer(phone: String, walkId: String, bytes: ByteArray): WatchWalkAnswer? {
        val digest = WatchWalkCodec.digest(bytes)
        val offer = WatchWalkOffer(walkId, digest, bytes.size, WatchWalkTransfer.chunkCount(bytes.size))
        if (!offer.isConsistent) return null
        var answer = ask(phone, offer, WatchLinkPaths.WALK_OFFER, WatchWalkTransferCodec.encodeOffer(offer))
        // Every chunk, and as many again for chunks lost or repeated on the way: a phone that keeps
        // asking past that is not getting anywhere this round.
        var budget = offer.chunkCount * 2 + 2
        while (answer is WatchWalkAnswer.Next && budget > 0 && answer.index < offer.chunkCount) {
            budget -= 1
            val start = answer.index * WatchWalkTransfer.CHUNK_BYTES
            val chunk = WatchWalkChunk(
                walkId = walkId,
                digest = digest,
                byteCount = bytes.size,
                index = answer.index,
                bytes = bytes.copyOfRange(start, start + WatchWalkTransfer.chunkSize(bytes.size, answer.index))
            )
            answer = ask(phone, offer, WatchLinkPaths.WALK_CHUNK, WatchWalkTransferCodec.encodeChunk(chunk))
        }
        return answer
    }

    /** Sends one message to [phone], if it is still nearby, and waits for the phone's answer. */
    private suspend fun ask(phone: String, offer: WatchWalkOffer, path: String, payload: ByteArray): WatchWalkAnswer? {
        latestAnswer.value = null
        val sent = phone in link.nearbyPeers(WatchLinkPaths.PHONE_CAPABILITY) && link.send(phone, path, payload)
        return if (sent) {
            withTimeoutOrNull(ANSWER_TIMEOUT_MILLIS) {
                latestAnswer.filterNotNull().first { it.walkId == offer.walkId && it.digest == offer.digest }
            }
        } else {
            null
        }
    }

    /** Reads the outbox again and publishes what waits, and which of it the phone rejected. */
    suspend fun reload(): List<WaitingWalk> {
        val (walks, rejected) = withContext(ioDispatcher) {
            val walks = outbox.waiting()
            walks to walks.map { it.walkId }.filter { outbox.rejectionStands(it, appVersion) }.toSet()
        }
        val ids = walks.map { it.walkId }
        val thisRun = synchronized(lock) { rejectedThisRun.toSet() }
        mutableWaiting.value = WaitingWalks(
            isLoaded = true,
            waitingIds = ids,
            rejectedIds = (rejected + thisRun) intersect ids.toSet()
        )
        return walks
    }

    private companion object {
        /** How long a message waits for the phone's answer: its app may have to be woken first. */
        const val ANSWER_TIMEOUT_MILLIS = 20_000L
    }
}

private fun WatchWalkOutbox.readOrNull(walkId: String): ByteArray? = try {
    read(walkId)
} catch (_: IOException) {
    null
}

/**
 * Whether the phone's rejection of [walkId] still stands: for these very bytes, and from the watch
 * app at [appVersion]. One that no longer does is forgotten, and the walk offered again.
 */
private fun WatchWalkOutbox.rejectionStands(walkId: String, appVersion: Long): Boolean {
    val rejection = runCatching { rejection(walkId) }.getOrNull()
    val bytes = rejection?.let { readOrNull(walkId) }
    val stands = rejection != null && bytes != null && rejection.holds(WatchWalkCodec.digest(bytes), appVersion)
    if (rejection != null && !stands) runCatching { clearRejection(walkId) }
    return stands
}
