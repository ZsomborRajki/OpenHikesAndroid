package app.openhikes.core.model

/** What one attempt of [WatchWalkBackgroundRetry] found when it ran. */
enum class WatchWalkRetrySituation {
    /**
     * No walk waits that a round would offer and that has attempts left: each crossed, was
     * discarded, was rejected by the phone, has had its [WatchWalkBackgroundRetry.MAX_ATTEMPTS],
     * or is held by the watch's recorder ([WatchQueueHold]), whose letting go starts a round.
     */
    NOTHING_TO_OFFER,

    /** The attempt could not be written down, so it sent nothing: the bound lives on the disk. */
    UNCOUNTED,

    /** No phone is in reach. Its coming back wakes the watch's app and starts a round by itself. */
    PHONE_OUT_OF_REACH,

    /** A recording is under way on the watch or the phone, so nothing (or nothing more) was sent. */
    RECORDING,

    /** A round ran, and nothing it could offer is left on the watch. */
    DELIVERED,

    /**
     * A round ran and left a walk unsent: the phone did not answer, the link refused a message, or
     * the phone could not store the walk now ([WatchWalkAnswer.Unavailable]).
     */
    LEFT_UNSENT
}

/**
 * The background attempts spent on one version of a walk waiting on the watch: the walk's
 * [digest] (the phone keys a walk on its id and digest), and the [attempts] that found that version
 * waiting. Kept beside the walk, so it outlives the app's process, the watch restarting, and the
 * retry being armed again, and gone with the walk once the phone stored it or it was deleted.
 */
data class WatchWalkRetryCount(val digest: String, val attempts: Int) {
    /** The attempts spent on the version whose digest is [digest]: none on any other. */
    fun spentOn(digest: String): Int = if (digest == this.digest) attempts.coerceAtLeast(0) else 0
}

/** How one attempt of [WatchWalkBackgroundRetry] ended, and whether a walk it left has attempts left. */
data class WatchWalkRetryOutcome(val situation: WatchWalkRetrySituation, val attemptsLeft: Boolean = false) {
    /** Whether another attempt follows ([WatchWalkBackgroundRetry.triesAgain]). */
    val triesAgain: Boolean
        get() = WatchWalkBackgroundRetry.triesAgain(situation, attemptsLeft)
}

/**
 * The watch's bounded retry of the walks its phone has not stored, which outlives the watch app's
 * process.
 *
 * ## The gap it closes
 *
 * A walk crosses in a round of sending. A round runs when the hiker or the phone asks for one (the
 * watch's app on screen, a Stop, the phone's app starting, or the hiker's Try again), when the
 * phone comes back in reach, and, within one process, again after [WatchWalkRetryPolicy]'s wait
 * when a round left a walk unsent. A watch freezes or ends an app's process soon after it leaves
 * the screen, though. A phone that stayed in reach and could not take the walk then (an answer
 * lost, a message the link refused, a library it could not open, a save that failed, or the
 * watch's own process ended mid-send) sends nothing afterwards that would wake the watch, so the
 * walk waited for the hiker to open the app.
 *
 * ## The bound: four attempts for each version of a walk
 *
 * Each attempt that finds a walk waiting that a round would offer, with attempts left, counts one
 * against every such walk, by its id and the digest of its bytes ([WatchWalkRetryCount]), before
 * it looks any further: whatever it then finds (no phone, a recording, a failed send, or a process
 * ended mid-attempt) the attempt is spent. A version of a walk gets at most [MAX_ATTEMPTS], however
 * often the retry is armed again and whoever arms it, so a phone whose app keeps dying and asking
 * for walks never buys the watch more wake-ups. A walk past its bound is never the reason for an
 * attempt, but nothing is dropped: it stays on the watch, shown as waiting, and still goes in any
 * round that runs, for the next ask.
 *
 * ## The schedule
 *
 * A round about to offer a walk to a phone in reach, while a walk it offers has attempts left,
 * starts the schedule over just before its first message, so a process that ends mid-send is
 * covered as well as one that saw the send fail. The attempts then come [FIRST_DELAY_MILLIS] after
 * that round and [BACKOFF_MILLIS] after the first, doubling: about 5, 15, 35, and 75 minutes in.
 * These are minimums: WorkManager counts each wait from the end of the run before, and Doze and
 * the app's standby bucket stretch them. While an attempt runs, a round started meanwhile (an ask
 * among them) leaves the schedule to it: the attempt reads the waiting walks again once its round
 * is over, and goes on while any has attempts left, at the schedule's next, longer, wait; one that
 * settled its outcome before reading them (no phone, nothing due, its count not written) arms the
 * schedule as it ends instead. A round
 * that leaves no walk with attempts left lets the schedule go. The first attempt comes after the
 * process's own retries at one and three minutes, each of which starts the schedule over, so a
 * process still running delivers first.
 *
 * Each attempt runs with the app's process started for it if need be, reads what waits from the
 * disk then and there (the retry carries no walk, no id, and no bytes, so a walk deleted, rejected,
 * or delivered meanwhile is simply not there), and goes through the same round, hold, and answers
 * as every other send, so the phone's key on the walk's id and digest keeps a retry that races a
 * send of the same walk from making two hikes.
 *
 * ## Never while a recording is under way
 *
 * A round nobody asked for (an attempt, the process's own retry, the phone coming back in reach)
 * checks before each of its messages whether a recording is under way on the watch or the phone,
 * and sends nothing more once one is: the round ends as one that left the walk unsent. An attempt
 * that found one ([WatchWalkRetrySituation.RECORDING]) is spent, and the retry tries again while
 * the walk has attempts left, so the walk goes after the recording ends if an attempt (or the
 * process's own retry) remains, and otherwise at the next ask; the watch's own Stop is one.
 *
 * ## The battery
 *
 * A watch is the most battery-constrained device OpenHikes runs on, and a radio woken for a phone
 * that is not there is pure cost. No phone in reach ends the retry
 * ([WatchWalkRetrySituation.PHONE_OUT_OF_REACH]) without a message: whether a phone is in reach is
 * Play services' own record of the nodes connected now, read on the watch, and the phone's return
 * wakes the watch and starts a round anyway. What lasts longer than an hour and a quarter (a phone
 * library that cannot be opened until its app starts again, a phone out of storage) is left to the
 * asks that come anyway, rather than paid for in radio time every hour.
 */
object WatchWalkBackgroundRetry {
    /** Background attempts for one version of a walk, after which it waits for the next ask. */
    const val MAX_ATTEMPTS = 4

    /** From the round that armed the retry to its first attempt. */
    const val FIRST_DELAY_MILLIS = 5 * 60_000L

    /** From the first attempt to the second, doubling after each. */
    const val BACKOFF_MILLIS = 10 * 60_000L

    /** The longest wait between attempts: WorkManager's own ceiling on back-off. */
    const val MAX_BACKOFF_MILLIS = 5 * 60 * 60_000L

    /**
     * The least time before attempt [attempt] of one schedule (counted from 1): from the round
     * that armed the retry for the first, from the attempt before it for each later one.
     */
    fun delayBeforeMillis(attempt: Int): Long = if (attempt <= 1) {
        FIRST_DELAY_MILLIS
    } else {
        val doublings = (attempt - 2).coerceAtMost(MAX_BACKOFF_DOUBLINGS)
        (BACKOFF_MILLIS shl doublings).coerceAtMost(MAX_BACKOFF_MILLIS)
    }

    /** Whether the version of a walk whose digest is [digest] has attempts left, by its [count]. */
    fun hasAttemptsLeft(count: WatchWalkRetryCount?, digest: String): Boolean =
        (count?.spentOn(digest) ?: 0) < MAX_ATTEMPTS

    /** [count] with one more attempt spent on the version whose digest is [digest]. */
    fun counted(count: WatchWalkRetryCount?, digest: String): WatchWalkRetryCount =
        WatchWalkRetryCount(digest, ((count?.spentOn(digest) ?: 0) + 1).coerceAtMost(MAX_ATTEMPTS))

    /**
     * Whether another attempt follows one that found [situation], when a walk it left waiting
     * still has attempts left ([attemptsLeft]).
     */
    fun triesAgain(situation: WatchWalkRetrySituation, attemptsLeft: Boolean): Boolean = attemptsLeft &&
        (situation == WatchWalkRetrySituation.RECORDING || situation == WatchWalkRetrySituation.LEFT_UNSENT)

    /** Enough doublings of [BACKOFF_MILLIS] to pass [MAX_BACKOFF_MILLIS]. */
    private const val MAX_BACKOFF_DOUBLINGS = 5
}
