package app.openhikes.core.testing

import app.openhikes.core.common.watch.WatchWalkRetryScheduler
import app.openhikes.core.model.WatchWalkBackgroundRetry

/**
 * [WatchWalkRetryScheduler] in memory, kept as WorkManager keeps the watch's unique work: arming
 * while armed changes nothing, so the retry under way keeps its count, and each attempt comes due
 * [WatchWalkBackgroundRetry.delayBeforeMillis] after the ask that armed it or the attempt before,
 * by [nowMillis] (a test's virtual time). A test runs the due attempts itself and says how each
 * ended ([attempted]). Like WorkManager, it outlives the processes a test kills.
 */
class FakeWatchWalkRetryScheduler(private val nowMillis: () -> Long = { 0L }) : WatchWalkRetryScheduler {
    /** Whether a retry is armed and has an attempt to come. */
    var isArmed: Boolean = false
        private set

    /** Attempts the armed (or last) retry has run. */
    var attemptsRun: Int = 0
        private set

    /** Retries armed afresh: each is one ask's bounded attempts. */
    var timesArmed: Int = 0
        private set

    /** Calls to [disarm]. */
    var disarms: Int = 0
        private set

    private var dueAtMillis: Long = Long.MAX_VALUE

    /** Whether the armed retry's next attempt is due. */
    val isDue: Boolean
        get() = synchronized(this) { isArmed && nowMillis() >= dueAtMillis }

    override fun arm() {
        synchronized(this) {
            if (isArmed) return
            isArmed = true
            attemptsRun = 0
            timesArmed += 1
            dueAtMillis = nowMillis() + WatchWalkBackgroundRetry.delayBeforeMillis(1)
        }
    }

    override fun disarm() {
        synchronized(this) {
            isArmed = false
            disarms += 1
        }
    }

    /** The armed retry ran an attempt: another comes due only when [triesAgain]. */
    fun attempted(triesAgain: Boolean) {
        synchronized(this) {
            attemptsRun += 1
            isArmed = isArmed && triesAgain
            dueAtMillis = nowMillis() + WatchWalkBackgroundRetry.delayBeforeMillis(attemptsRun + 1)
        }
    }
}
