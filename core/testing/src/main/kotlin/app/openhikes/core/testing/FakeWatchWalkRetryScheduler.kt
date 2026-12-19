package app.openhikes.core.testing

import app.openhikes.core.common.watch.WatchWalkRetryScheduler
import app.openhikes.core.model.WatchWalkBackgroundRetry

/**
 * [WatchWalkRetryScheduler] in memory, kept as WorkManager keeps the watch's unique work: arming
 * replaces the schedule, whose next attempt comes due [WatchWalkBackgroundRetry.delayBeforeMillis]
 * after the round that armed it or the attempt before, by [nowMillis] (a test's virtual time). A
 * test runs the due attempts itself ([runAttempt]). Like WorkManager, it outlives the processes a
 * test kills, and ignores the outcome of a run whose schedule was replaced or let go meanwhile.
 */
class FakeWatchWalkRetryScheduler(private val nowMillis: () -> Long = { 0L }) : WatchWalkRetryScheduler {
    /** Whether a retry is armed and has an attempt to come. */
    var isArmed: Boolean = false
        private set

    /** Attempts the armed (or last) schedule has run. */
    var attemptsRun: Int = 0
        private set

    /** Attempts run in all, whatever schedule they belonged to. */
    var totalAttempts: Int = 0
        private set

    /** Schedules armed afresh. */
    var timesArmed: Int = 0
        private set

    /** Calls to [disarm]. */
    var disarms: Int = 0
        private set

    private var dueAtMillis: Long = Long.MAX_VALUE
    private var schedule: Int = 0

    /** Whether the armed retry's next attempt is due. */
    val isDue: Boolean
        get() = synchronized(this) { isArmed && nowMillis() >= dueAtMillis }

    override fun arm() {
        synchronized(this) {
            isArmed = true
            attemptsRun = 0
            timesArmed += 1
            schedule += 1
            dueAtMillis = nowMillis() + WatchWalkBackgroundRetry.delayBeforeMillis(1)
        }
    }

    override fun disarm() {
        synchronized(this) {
            isArmed = false
            disarms += 1
            schedule += 1
        }
    }

    /** The schedule an attempt that begins now belongs to; pass it to [attempted]. */
    fun begin(): Int = synchronized(this) { schedule }

    /**
     * The attempt that began in schedule [began] ended: another comes due only when [triesAgain],
     * and only if that schedule is still the armed one.
     */
    fun attempted(began: Int, triesAgain: Boolean) {
        synchronized(this) {
            totalAttempts += 1
            if (began != schedule) return
            attemptsRun += 1
            isArmed = isArmed && triesAgain
            dueAtMillis = nowMillis() + WatchWalkBackgroundRetry.delayBeforeMillis(attemptsRun + 1)
        }
    }

    /** Runs one attempt, as WorkManager's worker would: [attempt] answers whether another follows. */
    suspend fun runAttempt(attempt: suspend () -> Boolean): Boolean {
        val began = begin()
        return attempt().also { attempted(began, it) }
    }
}
