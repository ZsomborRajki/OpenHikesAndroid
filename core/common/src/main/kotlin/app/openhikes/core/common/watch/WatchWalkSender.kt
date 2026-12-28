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
import app.openhikes.core.model.WatchWalkRetryOutcome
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
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The walks this watch keeps for its phone, as its screens show them: [waitingIds] are on the
 * watch still, oldest first, [rejectedIds] those the phone refused or the watch could not offer
 * ([unsendableIds]), [startedAtById] when each waiting walk began, [discardFailedWalkId] the
 * rejected walk whose last discard failed, kept so the
 * next Discard offers that walk again, and [discardFailed] whether that failure is still to be told.
 *
 * [storedIds] are the walks the phone answered that it stored, since the app's process started. Only
 * they may be called sent. A walk missing from [waitingIds] is not: the list may have been read
 * before the walk was kept, or could not be read since. A stored version leaves [waitingIds]
 * immediately even if the watch must try deleting it again.
 *
 * Both answers of the phone are about one version of a walk: neither is told of another that the
 * recorder kept in its place ([WatchWalkSender.kept]).
 */
data class WaitingWalks(
    val isLoaded: Boolean = false,
    val waitingIds: List<String> = emptyList(),
    val storedIds: Set<String> = emptySet(),
    val rejectedVersions: Map<String, WatchWalkVersion> = emptyMap(),
    val unsendableIds: Set<String> = emptySet(),
    val startedAtById: Map<String, Long> = emptyMap(),
    val discardFailedWalkId: String? = null,
    val discardFailed: Boolean = false
) {
    val rejectedIds: Set<String>
        get() = rejectedVersions.keys

    /** Show the reason for the same hike that Discard will ask about. */
    val discardTarget: String?
        get() = discardFailedWalkId?.takeIf { it in waitingIds && it in rejectedIds }
            ?: waitingIds.firstOrNull { it in rejectedIds }
}

/**
 * Hands the stopped walks in [WatchWalkOutbox] to the phone, oldest first, in chunks over the
 * nearby link ([WatchWalkTransfer]), and deletes each only once the phone answers that it stored
 * it ([WatchWalkAnswer.Stored]).
 *
 * ## When a round runs
 *
 * A round of sending runs when the hiker or the phone asks for one ([send]): the app on screen, a
 * walk saved, the phone asking ([WatchLinkPaths.WALK_REQUEST], which it does as its app starts), and
 * the hiker's Try again. It also runs when nobody asked: when the phone comes back in reach
 * ([peerReachabilityChanged]), when either recording ends ([recordingEnded], [phoneRecordingEnded]),
 * as the process's own retry, and as an attempt of the background retry ([retryInBackground]).
 * One round runs at a time, and an ask during one runs another after it. The app's process starting
 * is not by itself a reason for a round: the system also starts it for the tile, for a push from
 * the phone, and for the background retry.
 *
 * ## Never in the middle of a recording, unless asked
 *
 * A round nobody asked for asks [WatchWalkRecordingCheck] before each of its messages, the first
 * among them, whether a recording is under way on the watch or the phone, and sends nothing more
 * once one is: it ends as a round that left its walks unsent, so the process's retry and the
 * background retry try again later. A round the hiker or the phone asked for does not ask: storing
 * a walk changes no recording on the phone, and the hiker who opens the app, stops a walk, or taps
 * Try again during a recording gets the send asked for, as before.
 *
 * ## Trying again
 *
 * A round that leaves a walk unsent (no phone in reach, no answer, a phone that cannot store now,
 * or a recording under way) tries again after [WatchWalkRetryPolicy]'s wait, for as long as the
 * app's process lives. The bounded retry that outlives the process ([WatchWalkRetryScheduler],
 * [WatchWalkBackgroundRetry]) is armed afresh by any round about to offer a walk with attempts left
 * to a phone in reach, just before its first message, except while an attempt runs, whose own
 * outcome carries the schedule on (or which arms it as it ends, when that outcome was settled
 * before the round's walks were read); a round that leaves no walk with attempts left lets it go. The
 * bound is the walks' own: each attempt counts against the versions it finds waiting, on the disk
 * beside them, and no ask, re-arming, or restart gives a version more.
 *
 * A walk the phone rejects ([WatchWalkAnswer.Rejected]) is kept and shown, and the rejection is
 * remembered across restarts ([WatchWalkRejection]): those bytes are not sent again, whole, on every
 * start, until something changed. The phone asking for walks from another version of its app, the
 * watch's app updated, or the hiker's Try again lets it go; the hiker can discard the walk instead.
 * Empty and oversized walks cannot even be offered. The watch marks them locally, keeps them for
 * the same confirmed discard or retry, and goes on to later walks. A phone update leaves these
 * marks alone. A repaired file with different bytes is eligible again immediately.
 *
 * Nothing goes that the watch's recorder may still replace ([WatchQueueHold]): no walk at all until
 * the recorder has read the journal the last process left, and never the walk it records or waits
 * on the hiker about. The recorder sets the [hold]; one that lets go of a walk a round had to leave
 * behind runs that round again, asked for if that round was.
 */
@Singleton
@Suppress("TooManyFunctions") // One entry per ask, answer, and hiker's action; the round's steps.
class WatchWalkSender @Inject constructor(
    private val link: WearableMessageLink,
    private val outbox: WatchWalkOutbox,
    private val retryScheduler: WatchWalkRetryScheduler,
    private val recordingCheck: WatchWalkRecordingCheck,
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

    /** Something asked for a round since the last one began, so the next one is asked for; under [lock]. */
    private var askedSinceRound = false
    private var retry: Job? = null
    private var failedRounds = 0

    /** What the recorder holds back; under [lock], so a round and a hold that lets go never miss each other. */
    private var currentHold: WatchQueueHold = WatchQueueHold.Everything

    /** The last round left a walk behind because the recorder held it; under [lock]. */
    private var heldBack = false

    /** That round was asked for, so the round the hold's letting go runs is too; under [lock]. */
    private var heldBackAsked = false

    /** The last round ended because a recording was under way; under [lock]. */
    private var lastRoundHeldForRecording = false

    /** The digest of each waiting walk read so far: a walk's bytes never change while it waits; under [lock]. */
    private val versions = mutableMapOf<String, WatchWalkVersion>()

    /** Background attempts under way ([retryInBackground]); their own outcome ends the retry. Under [lock]. */
    private var backgroundAttempts = 0

    /** A round left the arming to an attempt under way, which arms once it ends without going on. Under [lock]. */
    private var armLeftToAttempt = false

    /** Rejections this run that could not be written down; under [lock]. */
    private val rejectedThisRun = mutableMapOf<String, WatchWalkRejection>()

    private val refusals = WatchWalkRefusals { version, marker ->
        val fallback = synchronized(lock) { rejectedThisRun[version.entryKey] }
        matchingRejection(version.digest, marker, fallback) != null
    }

    /** Versions the phone stored this run, even if their files are still here. Under [readMutex]. */
    private val storedVersions = mutableMapOf<String, WatchWalkVersion>()

    /** Rejected versions last published to the watch UI; under [lock]. */
    private var rejections = emptyMap<String, WatchWalkRejection>()

    /** The walks the outbox last listed; under [lock]. */
    private var lastRead: List<WaitingWalk> = emptyList()

    /** The outbox could not be listed when last read, so walks may wait that nobody sees; under [lock]. */
    private var outboxUnread = false

    /** The rejected walk whose last discard failed, until it is gone, no longer rejected, or retried; under [lock]. */
    private var discardFailedWalkId: String? = null

    /** The hiker has not yet dismissed the note that [discardFailedWalkId] could not be discarded; under [lock]. */
    private var discardFailedNoted = false

    /**
     * Held while a discard checks and removes a rejected walk, and while rejections are forgotten,
     * so no rejection is let go between a discard's check and its removal.
     */
    private val rejectionMutex = Mutex()

    /**
     * Held from the start of a read of the outbox until what it found is published, and by [kept]:
     * a read begun before a change never publishes over one begun after it, whose round would then
     * leave a walk behind for a refusal that is gone. The innermost of the locks that suspend:
     * nothing that holds it takes [rejectionMutex] or calls the recorder, whose own may be held
     * around it.
     */
    private val readMutex = Mutex()

    val waiting: StateFlow<WaitingWalks> = mutableWaiting.asStateFlow()

    /**
     * The hiker or the phone asks for a round of sending, or another after the one under way: it
     * sends during a recording too.
     */
    fun send() {
        startRound(asked = true)
    }

    /** A recording ended on the watch. The phone must also be idle before anything goes. */
    fun recordingEnded() {
        startRound(asked = false)
    }

    /**
     * An idle push showed the end of a recording on the phone that sent it. A reading that expired
     * and a phone out of reach show none.
     */
    fun phoneRecordingEnded(phone: String) {
        scope.launch {
            if (link.isNearbyPhone(phone)) recordingEnded()
        }
    }

    /**
     * Which walks the recorder holds back from now on. One that lets go of a walk the last round had
     * to leave behind runs that round again: a phone that stayed in reach sends no change that would.
     */
    fun hold(next: WatchQueueHold) {
        val (runAgain, asked) = synchronized(lock) {
            val previous = currentHold
            currentHold = next
            (previous.releases(next) && heldBack) to heldBackAsked
        }
        if (runAgain) startRound(asked)
    }

    /**
     * The recorder kept a walk under [walkId], perhaps in place of a version the phone has already
     * answered about. That answer is no longer told, of this walk or of another that the same Save
     * put right ([WatchWalkOutbox.put]). The recorder says so before it shows the kept walk, and it is
     * settled from the walks themselves, because the list may not be readable now.
     *
     * A refusal of the very version still here stands. One of [walkId] that cannot be checked now is
     * told again once the list is read, if it stands.
     */
    suspend fun kept(walkId: String) {
        readMutex.withLock {
            val stored = storedVersions[walkId]
            if (stored != null) {
                val here = withContext(ioDispatcher) { readOrNull(walkId)?.version }
                if (here != stored) storedVersions.remove(walkId)
            }
            val refused = synchronized(lock) { rejections }
            val standing = withContext(ioDispatcher) {
                standingRejections(walkId, refused)
            }
            if (stored != null || standing.size < refused.size) synchronized(lock) { publish(lastRead, standing) }
        }
    }

    /**
     * A put can move a misfiled walk home, replacing another damaged walk. Only skip the
     * bytes when a fresh listing still shows the same invalid size. Under [readMutex].
     */
    private fun standingRejections(
        walkId: String,
        refused: Map<String, WatchWalkRejection>
    ): Map<String, WatchWalkRejection> {
        val listed = if (refused.any { (id, marker) -> id != walkId && marker.phoneVersion == null }) {
            runCatching { outbox.waiting(refusals).associateBy { it.walkId } }.getOrNull()
        } else {
            null
        }
        return refused.filter { (id, rejection) ->
            val walk = listed?.get(id)
            if (id != walkId && walk != null && verifiedDamage(walk, rejection)) return@filter true
            val here = readOrNull(id)?.version
            if (here == null) id != walkId else here == waiting.value.rejectedVersions[id]
        }
    }

    override fun receive(message: WearableMessage) {
        when (message.path) {
            WatchLinkPaths.WALK_ANSWER ->
                WatchWalkTransferCodec.decodeAnswer(message.payload)?.let { latestAnswer.value = it }
            WatchLinkPaths.WALK_REQUEST -> WatchWalkTransferCodec.decodeWalkRequest(
                message.payload
            )?.let { phoneVersion ->
                scope.launch {
                    forgetRejections { it.phoneVersion != null && it.phoneVersion != phoneVersion }
                    reload()
                    send()
                }
            }
        }
    }

    /** The hiker's Try again: recheck local damage and offer phone refusals again. */
    fun retryRejected(): Job = scope.launch {
        synchronized(lock) {
            discardFailedWalkId = null
            discardFailedNoted = false
        }
        forgetRejections { it.phoneVersion != null }
        readWaiting { true }
        send()
    }

    /** Clears the note that a rejected walk could not be discarded. */
    fun acknowledgeDiscardFailed() {
        synchronized(lock) {
            discardFailedNoted = false
            mutableWaiting.update { it.copy(discardFailed = false) }
        }
    }

    /**
     * The hiker's Discard, confirmed: deletes only [version], captured when the question about
     * [walkId] opened, after checking that its rejection still stands for that version. A failed
     * removal leaves the walk and its rejection intact so it stays visibly retryable and never
     * returns to automatic sending.
     */
    fun discardRejected(walkId: String, version: WatchWalkVersion): Job = scope.launch {
        if (waiting.value.rejectedVersions[walkId] == version) {
            synchronized(lock) {
                if (discardFailedWalkId == walkId) discardFailedNoted = false
            }
            rejectionMutex.withLock {
                val removed = withContext(ioDispatcher) {
                    runCatching {
                        if (refusals.holds(version, outbox.rejection(walkId, version.entryKey))) {
                            outbox.removeIfUnchanged(walkId, version, refusals).takeIf { it }
                        } else {
                            null
                        }
                    }.getOrElse { false }
                }
                synchronized(lock) {
                    when (removed) {
                        true -> {
                            versions.remove(walkId)
                            rejectedThisRun.remove(version.entryKey)
                            if (discardFailedWalkId == walkId) discardFailedWalkId = null
                        }
                        false -> {
                            discardFailedWalkId = walkId
                            discardFailedNoted = true
                        }
                        null -> Unit
                    }
                }
            }
        }
        readWaiting { it == walkId }
    }

    private suspend fun forgetRejections(which: (WatchWalkRejection) -> Boolean) {
        rejectionMutex.withLock {
            withContext(ioDispatcher) {
                runCatching { outbox.clearRejections(which) }
            }
            synchronized(lock) { rejectedThisRun.values.removeAll(which) }
        }
    }

    /** The phone came back in reach: a round nobody asked for, so none during a recording. */
    override fun peerReachabilityChanged(capability: String, isNearbyReachable: Boolean) {
        if (capability == WatchLinkPaths.PHONE_CAPABILITY && isNearbyReachable) startRound(asked = false)
    }

    /**
     * One attempt of the bounded background retry ([WatchWalkBackgroundRetry]), as the watch's
     * worker runs it, with the app's process perhaps started for it: what it found, and whether a
     * walk it left has attempts left. Each check is made now, not when the retry was armed, and
     * the cheap ones first: whether anything waits that has attempts left (the disk), then, with
     * the attempt written down against each such walk, whether a phone is in reach (Play services'
     * record, on the watch). Its round is one nobody asked for, so a recording under way on either
     * device sends nothing ([WatchWalkRecordingCheck]).
     */
    suspend fun retryInBackground(): WatchWalkRetryOutcome {
        synchronized(lock) { backgroundAttempts += 1 }
        val outcome = try {
            attemptOnce()
        } finally {
            synchronized(lock) { backgroundAttempts -= 1 }
        }
        // A round that began while this attempt ran left the schedule to it. Should the attempt
        // have settled its outcome before reading that round's walks (no phone, nothing due, or its
        // count not written), it arms the schedule that round would have, rather than end the retry
        // with that round's walk left unsent.
        val armLeft = synchronized(lock) {
            (armLeftToAttempt && backgroundAttempts == 0).also { if (it) armLeftToAttempt = false }
        }
        if (armLeft && !outcome.triesAgain && anyOfferedWithAttemptsLeft()) retryScheduler.arm()
        return outcome
    }

    /** [retryInBackground]'s attempt itself, counted among those under way. */
    private suspend fun attemptOnce(): WatchWalkRetryOutcome {
        // An outbox that cannot be listed sends nothing and counts nothing: the bound lives on the disk.
        val waiting = readWaiting() ?: return WatchWalkRetryOutcome(WatchWalkRetrySituation.UNCOUNTED)
        val due = waiting.filter { offers(it.walkId, asked = false) && hasAttemptsLeft(it.walkId) }
        return when {
            due.isEmpty() -> WatchWalkRetryOutcome(WatchWalkRetrySituation.NOTHING_TO_OFFER)
            !countAttempt(due) -> WatchWalkRetryOutcome(WatchWalkRetrySituation.UNCOUNTED)
            link.nearbyPeers(WatchLinkPaths.PHONE_CAPABILITY).isEmpty() ->
                WatchWalkRetryOutcome(WatchWalkRetrySituation.PHONE_OUT_OF_REACH)
            else -> {
                // Joins a round under way, and runs another after it, rather than racing it.
                startRound(asked = false).join()
                outcomeAfterRound(due)
            }
        }
    }

    /** What [attemptOnce] settled, read from the walks left after its round over [due]. */
    private suspend fun outcomeAfterRound(due: List<WaitingWalk>): WatchWalkRetryOutcome {
        // An outbox that cannot be listed now is not taken for a delivered one.
        val left = readWaiting()?.filter { isOffered(it.walkId) }
            ?: return WatchWalkRetryOutcome(
                WatchWalkRetrySituation.LEFT_UNSENT,
                attemptsLeft = due.any { hasAttemptsLeft(it.walkId) }
            )
        val situation = when {
            left.isEmpty() -> WatchWalkRetrySituation.DELIVERED
            synchronized(lock) { lastRoundHeldForRecording } -> WatchWalkRetrySituation.RECORDING
            else -> WatchWalkRetrySituation.LEFT_UNSENT
        }
        return WatchWalkRetryOutcome(situation, attemptsLeft = left.any { hasAttemptsLeft(it.walkId) })
    }

    /** Whether the version of [walkId] on the watch has background attempts left. */
    private suspend fun hasAttemptsLeft(walkId: String): Boolean = withContext(ioDispatcher) {
        val version = versionOf(walkId) ?: return@withContext false
        val count = runCatching { outbox.retryCount(walkId, version.entryKey) }.getOrNull()
        WatchWalkBackgroundRetry.hasAttemptsLeft(count, version.digest)
    }

    /** Writes one attempt down against each of [walks]: `false` when one could not be. */
    private suspend fun countAttempt(walks: List<WaitingWalk>): Boolean = withContext(ioDispatcher) {
        walks.all { walk ->
            val version = versionOf(walk.walkId) ?: return@all true
            runCatching {
                val count = outbox.retryCount(walk.walkId, version.entryKey)
                outbox.markRetryCount(
                    walk.walkId,
                    WatchWalkBackgroundRetry.counted(count, version.digest),
                    version.entryKey
                )
            }.isSuccess
        }
    }

    /** The digest of [walkId]'s bytes, as the phone keys it; `null` when it is not here. Blocking. */
    private fun versionOf(walkId: String): WatchWalkVersion? = synchronized(lock) { versions[walkId] }
        ?: readOrNull(walkId)?.version?.also { synchronized(lock) { versions[walkId] = it } }

    /**
     * Runs a round, or another after the one under way, and answers the job that ends with the
     * last of them. [asked] when the hiker or the phone asked for it: the next round is asked for
     * if any ask came since the last one began.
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
        var ended = false
        try {
            while (!ended) {
                val asked = synchronized(lock) {
                    roundAgain = false
                    askedSinceRound.also { askedSinceRound = false }
                }
                val outcome = sendWaiting(asked)
                // Whether to run again, and what to leave behind, is settled under the lock that an
                // ask takes, so an ask either joins these rounds or starts the next.
                ended = synchronized(lock) {
                    lastRoundHeldForRecording = outcome.heldForRecording
                    if (outcome.allSent) failedRounds = 0 else failedRounds += 1
                    if (!roundAgain) {
                        round = null
                        scheduleOwnRetry()
                    }
                    !roundAgain
                }
                if (ended && outcome.offered) letRetryGoIfSpent()
            }
        } finally {
            if (!ended) synchronized(lock) { round = null }
        }
    }

    /**
     * After rounds that reached the phone: one that left nothing with attempts left lets the retry
     * go, unless an attempt runs, whose own outcome ends it.
     */
    private suspend fun letRetryGoIfSpent() {
        if (synchronized(lock) { backgroundAttempts > 0 }) return
        if (!anyOfferedWithAttemptsLeft()) retryScheduler.disarm()
    }

    /** Whether a walk waits that a round offers and that has background attempts left; one may, unread. */
    private suspend fun anyOfferedWithAttemptsLeft(): Boolean =
        readWaiting()?.any { isOffered(it.walkId) && hasAttemptsLeft(it.walkId) } ?: true

    /** After rounds that left a walk unsent, the process's own next try; under [lock]. */
    private fun scheduleOwnRetry() {
        if (failedRounds > 0 && (outboxUnread || lastRead.any { isOffered(it.walkId) })) {
            val wait = WatchWalkRetryPolicy.delayMillis(failedRounds)
            retry = scope.launch {
                delay(wait)
                startRound(asked = false)
            }
        }
    }

    /**
     * What one round did. [offered] when it reached a phone in reach with a walk to offer,
     * [allSent] when nothing is left that the phone has not stored or rejected, and
     * [heldForRecording] when it stopped because a recording was under way.
     */
    private class RoundOutcome(val offered: Boolean, val allSent: Boolean, val heldForRecording: Boolean = false)

    /** One round's messages: one nobody [asked] for asks before each whether a recording is under way. */
    private inner class Messages(val asked: Boolean) {
        var heldForRecording = false
            private set

        /** Checks both recorders after the last suspension before sending. */
        suspend fun maySendTo(phone: String): Boolean {
            if (!asked) recordingCheck.refreshIfUnknown()
            if (!link.isNearbyPhone(phone)) return false
            heldForRecording = !asked && recordingCheck.mayBeRecording()
            return !heldForRecording
        }
    }

    /** One round, asked for by the hiker or the phone when [asked]. */
    private suspend fun sendWaiting(asked: Boolean): RoundOutcome {
        synchronized(lock) {
            heldBack = currentHold == WatchQueueHold.Everything
            heldBackAsked = heldBack && asked
        }
        val waiting = readWaiting() ?: return RoundOutcome(offered = false, allSent = false)
        return offerWaiting(waiting, asked)
    }

    /** [sendWaiting]'s round over the [waiting] walks it read. */
    private suspend fun offerWaiting(waiting: List<WaitingWalk>, asked: Boolean): RoundOutcome {
        val pending = waiting.filter { offers(it.walkId, asked) }
        val phone = if (pending.isEmpty()) null else link.nearbyPeers(WatchLinkPaths.PHONE_CAPABILITY).firstOrNull()
        // No phone in reach arms nothing: its coming back starts a round of its own.
        if (phone == null) return RoundOutcome(offered = false, allSent = pending.isEmpty())
        // Before the first message, so a process that ends mid-send is retried as well. An attempt
        // under way carries the schedule on by its own outcome, which reads the walks again, or
        // arms it as it ends when it settled that outcome without them.
        if (pending.any { hasAttemptsLeft(it.walkId) }) {
            val armNow = synchronized(lock) {
                (backgroundAttempts == 0).also { armLeftToAttempt = !it }
            }
            if (armNow) retryScheduler.arm()
        }
        // Oldest first. A walk the phone cannot take now ends the round; the next round tries again.
        // The hold is asked again before each walk, since the recorder may set it meanwhile.
        val messages = Messages(asked)
        val delivered = pending.all { !offers(it.walkId, asked) || deliver(phone, it.walkId, messages) }
        return RoundOutcome(
            offered = true,
            allSent = delivered && readWaiting()?.none { isOffered(it.walkId) } == true,
            heldForRecording = messages.heldForRecording
        )
    }

    /** Whether a round offers [walkId]: neither rejected this run nor held back by the recorder. */
    private fun isOffered(walkId: String): Boolean = synchronized(lock) {
        walkId !in mutableWaiting.value.rejectedIds && !currentHold.holds(walkId)
    }

    /**
     * [isOffered], for a round deciding: a walk the recorder holds is noted, so the hold that lets
     * it go runs the round again, asked for if this one was.
     */
    private fun offers(walkId: String, asked: Boolean): Boolean = synchronized(lock) {
        val held = currentHold.holds(walkId)
        if (held) {
            heldBack = true
            heldBackAsked = heldBackAsked || asked
        }
        walkId !in mutableWaiting.value.rejectedIds && !held
    }

    /**
     * Try again clears phone refusals. Give a newly exposed sibling its turn now, before another
     * tap can promote the refused file again. Automatic rounds count it on their next attempt.
     */
    private suspend fun deliver(phone: String, walkId: String, messages: Messages): Boolean {
        val attempted = mutableSetOf<String>()
        var result: Delivery
        do {
            val payload = withContext(ioDispatcher) { readOrNull(walkId) }
            if (payload == null || !attempted.add(payload.version.entryKey)) return true
            result = deliverVersion(phone, walkId, payload, messages)
        } while (result == Delivery.REJECTED && messages.asked && offers(walkId, asked = true))
        return result != Delivery.RETRY
    }

    private enum class Delivery { STORED, REJECTED, RETRY }

    private suspend fun deliverVersion(
        phone: String,
        walkId: String,
        payload: WatchWalkPayload,
        messages: Messages
    ): Delivery {
        val bytes = payload.bytes
        val size = bytes?.size ?: 0
        val offer = WatchWalkOffer(walkId, payload.digest, size, WatchWalkTransfer.chunkCount(size))
        // These bytes can never reach the phone. Keep them for a confirmed discard, and move on.
        return if (bytes == null || !offer.isConsistent) {
            reject(walkId, payload.version, phoneVersion = null)
        } else {
            handleAnswer(transfer(phone, offer, bytes, messages), payload.version)
        }
    }

    /** Only a definitive answer allows the round to move on. */
    private suspend fun handleAnswer(answer: WatchWalkAnswer?, version: WatchWalkVersion): Delivery = when (answer) {
        is WatchWalkAnswer.Stored -> {
            // Only the version the phone stored: a Save may have put another in its place meanwhile,
            // which waits to go next. One that cannot be deleted now is offered again, and the phone
            // already has it.
            stored(answer.walkId, version)
            readWaiting()
            Delivery.STORED
        }
        is WatchWalkAnswer.Rejected -> reject(answer.walkId, version, answer.phoneVersion)
        else -> Delivery.RETRY
    }

    private suspend fun reject(walkId: String, version: WatchWalkVersion, phoneVersion: Long?): Delivery {
        val rejection = WatchWalkRejection(version.digest, phoneVersion, appVersion)
        withContext(ioDispatcher) { rememberRejection(walkId, version.entryKey, rejection) }
        readWaiting()
        return Delivery.REJECTED
    }

    private fun rememberRejection(walkId: String, entryKey: String, rejection: WatchWalkRejection) {
        val written = runCatching { outbox.markRejected(walkId, rejection, entryKey) }.isSuccess
        if (!written) synchronized(lock) { rejectedThisRun[entryKey] = rejection }
    }

    /** Publish the receipt even when deletion or the next listing fails, never for a replacement. */
    private suspend fun stored(walkId: String, version: WatchWalkVersion) = readMutex.withLock {
        val replaced = withContext(ioDispatcher) {
            runCatching { outbox.removeIfUnchanged(walkId, version, refusals) }.getOrNull() == false
        }
        if (replaced) storedVersions.remove(walkId) else storedVersions[walkId] = version
        synchronized(lock) {
            versions.remove(walkId)
            publish(lastRead, rejections)
        }
    }

    /**
     * Offers one walk and sends the chunks the phone asks for until it says it stored or rejected
     * the walk; `null` or [WatchWalkAnswer.Unavailable] when the round should stop and try later.
     */
    private suspend fun transfer(
        phone: String,
        offer: WatchWalkOffer,
        bytes: ByteArray,
        messages: Messages
    ): WatchWalkAnswer? {
        var answer = ask(phone, offer, WatchLinkPaths.WALK_OFFER, WatchWalkTransferCodec.encodeOffer(offer), messages)
        // Every chunk, and as many again for chunks lost or repeated on the way: a phone that keeps
        // asking past that is not getting anywhere this round.
        var budget = offer.chunkCount * 2 + 2
        while (answer is WatchWalkAnswer.Next && budget > 0 && answer.index < offer.chunkCount) {
            budget -= 1
            val start = answer.index * WatchWalkTransfer.CHUNK_BYTES
            val chunk = WatchWalkChunk(
                walkId = offer.walkId,
                digest = offer.digest,
                byteCount = bytes.size,
                index = answer.index,
                bytes = bytes.copyOfRange(start, start + WatchWalkTransfer.chunkSize(bytes.size, answer.index))
            )
            answer = ask(phone, offer, WatchLinkPaths.WALK_CHUNK, WatchWalkTransferCodec.encodeChunk(chunk), messages)
        }
        return answer
    }

    /**
     * Sends one message to [phone], if it is still nearby and the round [messages] may go on, and
     * waits for the phone's answer.
     */
    private suspend fun ask(
        phone: String,
        offer: WatchWalkOffer,
        path: String,
        payload: ByteArray,
        messages: Messages
    ): WatchWalkAnswer? {
        if (!messages.maySendTo(phone)) return null
        latestAnswer.value = null
        return if (link.send(phone, path, payload)) {
            withTimeoutOrNull(ANSWER_TIMEOUT_MILLIS) {
                latestAnswer.filterNotNull().first { it.walkId == offer.walkId && it.digest == offer.digest }
            }
        } else {
            null
        }
    }

    /**
     * Reads the outbox again and publishes what waits, and which of it the phone rejected. An
     * outbox that cannot be listed now publishes nothing and answers what was last read: it is not
     * taken for an empty one.
     */
    suspend fun reload(): List<WaitingWalk> = readWaiting() ?: synchronized(lock) { lastRead }

    /** [reload], or `null` when the outbox could not be listed; a round that gets it ends unsent. */
    private suspend fun readWaiting(recheckDamage: (String) -> Boolean = { false }): List<WaitingWalk>? =
        readMutex.withLock { readAndPublish(recheckDamage) }

    /** [readWaiting]'s read itself; under [readMutex]. */
    private suspend fun readAndPublish(recheckDamage: (String) -> Boolean): List<WaitingWalk>? {
        val fallbackRejections = synchronized(lock) { rejectedThisRun.toMap() }
        val read = withContext(ioDispatcher) {
            try {
                val walks = outbox.waiting(refusals)
                for (walk in walks) {
                    val stored = storedVersions[walk.walkId] ?: continue
                    if (stored.entryKey != walk.entryKey || readOrNull(walk.walkId)?.version != stored) {
                        storedVersions.remove(walk.walkId)
                    }
                }
                val rejected = walks.mapNotNull { walk ->
                    val id = walk.walkId
                    rejectionFor(walk, fallbackRejections[walk.entryKey], recheckDamage(id))?.let { id to it }
                }.toMap()
                walks to rejected
            } catch (_: IOException) {
                null
            }
        }
        if (read == null) {
            synchronized(lock) { outboxUnread = true }
            return null
        }
        val (walks, rejected) = read
        // Published under [lock], so it never overwrites the hiker's dismissal of the failure note.
        synchronized(lock) {
            outboxUnread = false
            lastRead = walks
            versions.clear()
            publish(walks, rejected)
        }
        return walks
    }

    /**
     * Under [readMutex], reuse only local damage verified in this process for this listing.
     * A repair fits the transfer limit. Even a same-size change is checked on Try again and
     * confirmed discard, which always compares the actual bytes before deleting anything.
     */
    private fun verifiedDamage(walk: WaitingWalk, marker: WatchWalkRejection): Boolean =
        walk.invalidSize && marker.phoneVersion == null && marker == rejections[walk.walkId] && walk in lastRead

    /** A failed write can leave a marker for older bytes or a previous watch app on disk. */
    private fun matchingRejection(
        digest: String,
        marker: WatchWalkRejection?,
        fallback: WatchWalkRejection?
    ): WatchWalkRejection? = marker?.takeIf { it.holds(digest, appVersion) }
        ?: fallback?.takeIf { it.holds(digest, appVersion) }

    /** Check damage before looking for a phone, so an offline watch still shows the warning. */
    private fun rejectionFor(
        walk: WaitingWalk,
        fallback: WatchWalkRejection?,
        recheckDamage: Boolean
    ): WatchWalkRejection? {
        val id = walk.walkId
        val marker = outbox.rejection(id, walk.entryKey)
        val cached = rejections[id]?.let { matchingRejection(it.digest, marker, fallback) }
        return when {
            !recheckDamage && cached != null && verifiedDamage(walk, cached) -> cached
            !walk.invalidSize && marker == null && fallback == null -> null
            else -> readRejection(walk, marker, fallback)
        }
    }

    private fun readRejection(
        walk: WaitingWalk,
        marker: WatchWalkRejection?,
        fallback: WatchWalkRejection?
    ): WatchWalkRejection? {
        val id = walk.walkId
        val payload = readOrNull(id)?.takeIf { it.version.entryKey == walk.entryKey } ?: return null
        val matching = matchingRejection(payload.digest, marker, fallback)
        return when {
            !walk.invalidSize -> matching
            payload.bytes != null && payload.bytes.isNotEmpty() -> null
            else -> {
                val local = WatchWalkRejection(payload.digest, phoneVersion = null, watchVersion = appVersion)
                if (matching != local) rememberRejection(id, walk.entryKey, local)
                local
            }
        }
    }

    /** Shows [walks] as waiting, those in [rejected] as refused in the version named; under [readMutex] and [lock]. */
    private fun publish(walks: List<WaitingWalk>, rejected: Map<String, WatchWalkRejection>) {
        rejections = rejected
        if (discardFailedWalkId != null && discardFailedWalkId !in rejected) {
            discardFailedWalkId = null
            discardFailedNoted = false
        }
        mutableWaiting.value = WaitingWalks(
            isLoaded = true,
            waitingIds = walks.map { it.walkId }.filterNot(storedVersions::containsKey),
            storedIds = storedVersions.keys.toSet(),
            rejectedVersions = walks.mapNotNull { walk ->
                rejected[walk.walkId]?.let { walk.walkId to WatchWalkVersion(walk.entryKey, it.digest) }
            }.toMap(),
            unsendableIds = rejected.filterValues { it.phoneVersion == null }.keys,
            startedAtById = walks.associate { it.walkId to it.startedAtEpochMillis },
            discardFailedWalkId = discardFailedWalkId,
            discardFailed = discardFailedNoted && discardFailedWalkId != null
        )
    }

    private fun readOrNull(walkId: String): WatchWalkPayload? = try {
        outbox.readForTransfer(walkId, refusals)
    } catch (_: IOException) {
        null
    }

    private companion object {
        /** How long a message waits for the phone's answer: its app may have to be woken first. */
        const val ANSWER_TIMEOUT_MILLIS = 20_000L
    }
}
