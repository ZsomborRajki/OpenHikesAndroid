package app.openhikes.core.model

/** What one attempt of [WatchWalkBackgroundRetry] found when it ran. */
enum class WatchWalkRetrySituation {
    /**
     * No walk waits that a round would offer: each crossed, was discarded, was rejected by the
     * phone, or is held by the watch's recorder ([WatchQueueHold]), whose letting go starts a round.
     */
    NOTHING_TO_OFFER,

    /** No phone is in reach. Its coming back wakes the watch's app and starts a round by itself. */
    PHONE_OUT_OF_REACH,

    /** A recording is under way on the watch or the phone, so nothing was sent. */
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
 * The watch's bounded retry of the walks its phone has not stored, which outlives the watch app's
 * process.
 *
 * ## The gap it closes
 *
 * A walk crosses in a round of sending, and a round runs when something asks for one: the watch's
 * app on screen, a Stop, the phone coming back in reach, the phone's app starting, or the hiker's
 * Try again (the phone's two wake the watch's app through its manifest). Within one process a round
 * that left a walk unsent runs again after [WatchWalkRetryPolicy]'s wait, but a watch freezes or
 * ends an app's process soon after it leaves the screen. A phone that stayed in reach and could not
 * take the walk then (an answer lost, a message the link refused, a library it could not open, a
 * save that failed, or the watch's own process ended mid-send) sends nothing afterwards that would
 * wake the watch, so the walk waited for the hiker to open the app.
 *
 * ## The retry
 *
 * A round that an ask started arms the retry just before it offers its first walk to a phone in
 * reach, so a process that ends mid-send is covered as well as one that saw the send fail; a round
 * that ends with nothing left to offer lets it go. Armed while it is armed already, it carries on
 * where it is: its attempts count from the first ask that armed it. Each attempt runs with the
 * app's process started for it if need be, reads what waits from the disk then and there (the
 * retry carries no walk, no id, and no bytes, so a walk deleted, rejected, or delivered meanwhile is
 * simply not there, and the version sent is the one on disk), and goes through the same round, hold,
 * and answers as every other send, so the phone's key on the walk's id and digest keeps a retry
 * that races a send of the same walk from making two hikes.
 *
 * ## The numbers, and the battery
 *
 * A watch is the most battery-constrained device OpenHikes runs on, and a radio woken for a phone
 * that is not there is pure cost.
 * - **No phone in reach ends the retry** ([WatchWalkRetrySituation.PHONE_OUT_OF_REACH]) without a
 *   message: whether a phone is in reach is Play services' own record of the nodes connected now,
 *   read on the watch, and the phone's return wakes the watch and starts a round anyway.
 * - **[MAX_ATTEMPTS] attempts:** the first [FIRST_DELAY_MILLIS] after the round that armed the
 *   retry, then [BACKOFF_MILLIS] after it, doubling: about 5, 15, 35, and 75 minutes in. The first
 *   comes after the process's own retries at one and three minutes, so a process still running
 *   delivers first and lets the retry go before it ever runs. The early attempts cover what passes
 *   in minutes (an answer lost, a phone app slow to wake or ended mid-save, a watch process frozen
 *   mid-send); the later ones a phone that could not store for a while. What lasts longer than
 *   that (a phone library that cannot be opened until its app starts again, a phone out of
 *   storage) is left to the asks that come anyway, the phone's app asking for walks as it starts
 *   with a library it can store in among them, rather than paid for in radio time every hour.
 * - **Nothing is dropped:** after the last attempt the walk stays on the watch, shown as waiting,
 *   for the next ask, as it did before this retry.
 *
 * ## Never while a recording is under way
 *
 * Each attempt checks when it runs, not when it was armed: a recording on the watch (or a Start
 * there still waiting to hear from the phone), or one on the phone, as the watch's mirror of it
 * holds or the phone answers when asked. While one is under way the attempt sends nothing and the
 * retry tries again later, counting the attempt ([WatchWalkRetrySituation.RECORDING]), so a hike
 * that outlasts the attempts leaves the walk for the next ask; the watch's own Stop is one.
 */
object WatchWalkBackgroundRetry {
    /** Attempts after the ask that armed the retry, after which the walk waits for the next ask. */
    const val MAX_ATTEMPTS = 4

    /** From the round that armed the retry to its first attempt. */
    const val FIRST_DELAY_MILLIS = 5 * 60_000L

    /** From the first attempt to the second, doubling after each. */
    const val BACKOFF_MILLIS = 10 * 60_000L

    /**
     * How long attempt [attempt] (counted from 1) waits: from the round that armed the retry for the
     * first, from the attempt before it for each later one.
     */
    fun delayBeforeMillis(attempt: Int): Long = if (attempt <= 1) {
        FIRST_DELAY_MILLIS
    } else {
        BACKOFF_MILLIS shl (attempt - 2).coerceAtMost(MAX_ATTEMPTS)
    }

    /** Whether attempt [attempt] (counted from 1) may run at all: past the last, the retry is spent. */
    fun mayAttempt(attempt: Int): Boolean = attempt in 1..MAX_ATTEMPTS

    /** Whether another attempt follows attempt [attempt] (counted from 1), which found [situation]. */
    fun triesAgain(attempt: Int, situation: WatchWalkRetrySituation): Boolean = attempt < MAX_ATTEMPTS &&
        (situation == WatchWalkRetrySituation.RECORDING || situation == WatchWalkRetrySituation.LEFT_UNSENT)
}
