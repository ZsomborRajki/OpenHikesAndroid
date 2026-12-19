package app.openhikes.core.common.watch

import app.openhikes.core.common.AppVersionCode
import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.model.WatchQueueHold
import app.openhikes.core.model.WatchWalkAnswer
import app.openhikes.core.model.WatchWalkBackgroundRetry
import app.openhikes.core.model.WatchWalkChunk
import app.openhikes.core.model.WatchWalkOffer
import app.openhikes.core.model.WatchWalkRejection
import app.openhikes.core.model.WatchWalkRetryPolicy
import app.openhikes.core.model.WatchWalkRetrySituation
import app.openhikes.core.model.WatchWalkTransfer
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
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
 * ## When a round runs
 *
 * A round of sending runs when something asks for one ([send]): the app on screen, a walk saved,
 * the phone coming back in reach, the phone asking ([WatchLinkPaths.WALK_REQUEST], which it does as
 * its app starts), and the hiker's Try again. One round runs at a time, and an ask during one runs
 * another after it. The app's process starting is not by itself an ask: the system also starts it
 * for the tile, for a push from the phone, and for the background retry, and none of those sends.
 *
 * A round that leaves a walk unsent (no phone in reach, no answer, or a phone that cannot store
 * now) tries again after [WatchWalkRetryPolicy]'s wait, for as long as the app's process lives. A
 * round that an ask started also arms the bounded retry that outlives the process
 * ([WatchWalkRetryScheduler], [WatchWalkBackgroundRetry]) just before it offers its first walk to a
 * phone in reach, and a round that ends with nothing left to offer lets it go. Its attempts run
 * through [retryInBackground]; neither they nor the process's own retries arm it again, so each ask
 * buys a bounded number of attempts, after which the walk waits for the next ask.
 *
 * A walk the phone rejects ([WatchWalkAnswer.Rejected]) is kept and shown, and the rejection is
 * remembered across restarts ([WatchWalkRejection]): those bytes are not sent again, whole, on every
 * start, until something changed. The phone asking for walks from another version of its app, the
 * watch's app updated, or the hiker's Try again lets it go; the hiker can discard the walk instead.
 *
 * Nothing goes that the watch's recorder may still replace ([WatchQueueHold]): no walk at all until
 * the recorder has read the journal the last process left, and never the walk it records or waits
 * on the hiker about. The recorder sets the [hold]; one that lets go of a walk a round had to leave
 * behind runs that round again.
 */
@Singleton
@Suppress("TooManyFunctions") // One entry per ask, answer, and hiker's action; the round's steps.
class WatchWalkSender @Inject constructor(
    private val link: WearableMessageLink,
    private val outbox: WatchWalkOutbox,
    private val retryScheduler: WatchWalkRetryScheduler,
    @AppVersionCode private val appVersion: Long,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    @ApplicationScope private val scope: CoroutineScope
) : WearableLinkReceiver {
    private val lock = Any()
    private val mutableWaiting = MutableStateFlow(WaitingWalks())
    private val latestAnswer = MutableStateFlow<WatchWalkAnswer?>(null)

    /** The rounds running, until the last of them has ended; under [lock]. */
    private var round: Job? = null
    private var roundAgain = false

    /** Something asked for a round since the last one began, so the next one arms the retry; under [lock]. */
    private var askedSinceRound = false
    private var retry: Job? = null
    private var failedRounds = 0

    /** What the recorder holds back; under [lock], so a round and a hold that lets go never miss each other. */
    private var currentHold: WatchQueueHold = WatchQueueHold.Everything

    /** The last round left a walk behind because the recorder held it; under [lock]. */
    private var heldBack = false

    /** Background attempts under way ([retryInBackground]); their own outcome ends the retry. Under [lock]. */
    private var backgroundAttempts = 0

    /** Rejections this run that could not be written down; under [lock]. */
    private val rejectedThisRun = mutableSetOf<String>()

    val waiting: StateFlow<WaitingWalks> = mutableWaiting.asStateFlow()

    /** Asks for a round of sending, or another after the one under way. */
    fun send() {
        startRound(asked = true)
    }

    /**
     * Which walks the recorder holds back from now on. One that lets go of a walk the last round had
     * to leave behind runs that round again: a phone that stayed in reach sends no change that would.
     */
    fun hold(next: WatchQueueHold) {
        val runAgain = synchronized(lock) {
            val previous = currentHold
            currentHold = next
            previous.releases(next) && heldBack
        }
        if (runAgain) send()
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

    /**
     * One attempt of the bounded background retry ([WatchWalkBackgroundRetry]), as the watch's
     * worker runs it, with the app's process perhaps started for it: what it found, and, when
     * nothing stood in the way, how its round ended. Each check is made now, not when the retry was
     * armed, and the cheap ones first: whether anything waits (the disk), whether a phone is in
     * reach (Play services' record, on the watch), and only then [isRecording], which may ask the
     * phone. A recording under way on either device sends nothing.
     */
    suspend fun retryInBackground(isRecording: suspend () -> Boolean): WatchWalkRetrySituation {
        synchronized(lock) { backgroundAttempts += 1 }
        return try {
            when {
                reload().none { offers(it.walkId) } -> WatchWalkRetrySituation.NOTHING_TO_OFFER
                link.nearbyPeers(WatchLinkPaths.PHONE_CAPABILITY).isEmpty() ->
                    WatchWalkRetrySituation.PHONE_OUT_OF_REACH
                isRecording() -> WatchWalkRetrySituation.RECORDING
                else -> {
                    // Joins a round under way, and runs another after it, rather than racing it.
                    startRound(asked = false).join()
                    if (reload().any { isOffered(it.walkId) }) {
                        WatchWalkRetrySituation.LEFT_UNSENT
                    } else {
                        WatchWalkRetrySituation.DELIVERED
                    }
                }
            }
        } finally {
            synchronized(lock) { backgroundAttempts -= 1 }
        }
    }

    /**
     * Runs a round, or another after the one under way, and answers the job that ends with the
     * last of them. [asked] when something asked for it, rather than a retry.
     */
    private fun startRound(asked: Boolean): Job = synchronized(lock) {
        if (asked) askedSinceRound = true
        val running = round
        if (running?.isActive == true) {
            roundAgain = true
            running
        } else {
            retry?.cancel()
            // Kept before it starts, so a round that ends at once never leaves a finished job behind.
            scope.launch(start = CoroutineStart.LAZY) { runRounds() }.also {
                round = it
                it.start()
            }
        }
    }

    private suspend fun runRounds() {
        var offered = false
        var ended = false
        try {
            while (!ended) {
                val asked = synchronized(lock) {
                    roundAgain = false
                    askedSinceRound.also { askedSinceRound = false }
                }
                val outcome = sendWaiting(asked)
                offered = offered || outcome.offered
                // Whether to run again, and what to leave behind, is settled under the lock that an
                // ask takes, so an ask either joins these rounds or starts the next.
                ended = synchronized(lock) {
                    if (outcome.allSent) failedRounds = 0 else failedRounds += 1
                    if (!roundAgain) {
                        round = null
                        scheduleOwnRetry()
                    }
                    !roundAgain
                }
                // A background attempt under way ends the retry by its own outcome.
                val everythingSent = offered && outcome.allSent
                if (ended && everythingSent && synchronized(lock) { backgroundAttempts == 0 }) {
                    retryScheduler.disarm()
                }
            }
        } finally {
            if (!ended) synchronized(lock) { round = null }
        }
    }

    /** After rounds that left a walk unsent, the process's own next try; under [lock]. */
    private fun scheduleOwnRetry() {
        if (failedRounds > 0 && mutableWaiting.value.waitingIds.any(::isOffered)) {
            val wait = WatchWalkRetryPolicy.delayMillis(failedRounds)
            retry = scope.launch {
                delay(wait)
                startRound(asked = false)
            }
        }
    }

    private class RoundOutcome(val offered: Boolean, val allSent: Boolean)

    /**
     * One round. [RoundOutcome.offered] when a walk was offered to a phone in reach, and
     * [RoundOutcome.allSent] when nothing is left that the phone has not stored or rejected.
     */
    private suspend fun sendWaiting(asked: Boolean): RoundOutcome {
        synchronized(lock) { heldBack = false }
        val pending = reload().filter { offers(it.walkId) }
        val phone = if (pending.isEmpty()) null else link.nearbyPeers(WatchLinkPaths.PHONE_CAPABILITY).firstOrNull()
        // No phone in reach arms nothing: its coming back is an ask of its own.
        if (phone == null) return RoundOutcome(offered = false, allSent = pending.isEmpty())
        // Before the first message, so a process that ends mid-send is retried as well.
        if (asked) retryScheduler.arm()
        // Oldest first. A walk the phone cannot take now ends the round; the next round tries again.
        // The hold is asked again before each walk, since the recorder may set it meanwhile.
        val delivered = pending.all { !offers(it.walkId) || deliver(phone, it.walkId) }
        return RoundOutcome(offered = true, allSent = delivered && reload().none { isOffered(it.walkId) })
    }

    /** Whether a round offers [walkId]: neither rejected this run nor held back by the recorder. */
    private fun isOffered(walkId: String): Boolean = synchronized(lock) {
        walkId !in mutableWaiting.value.rejectedIds && !currentHold.holds(walkId)
    }

    /**
     * [isOffered], for a round deciding: a walk the recorder holds is noted, so the hold that lets
     * it go runs the round again.
     */
    private fun offers(walkId: String): Boolean = synchronized(lock) {
        val held = currentHold.holds(walkId)
        if (held) heldBack = true
        walkId !in mutableWaiting.value.rejectedIds && !held
    }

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
