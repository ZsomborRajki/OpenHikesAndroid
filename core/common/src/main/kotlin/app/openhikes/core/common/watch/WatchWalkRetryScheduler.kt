package app.openhikes.core.common.watch

/**
 * Where the watch arms its bounded background retry of the walks the phone has not stored
 * ([app.openhikes.core.model.WatchWalkBackgroundRetry]): somewhere that outlives the app's process
 * and the watch restarting. WorkManager on the watch; a fake in tests, which never touch the real
 * one or the wall clock.
 */
interface WatchWalkRetryScheduler {
    /**
     * Starts the retry's schedule over: its first attempt comes its first delay from now, whether or
     * not it was armed. Called just before a round offers a walk that has attempts left, never while
     * an attempt runs: a round that comes then leaves it to that attempt, which arms it only once
     * its outcome is settled. So a schedule replaced here has no attempt under way to lose. The bound is
     * not the schedule's: it is the walks' own count of attempts, which arming never resets.
     */
    fun arm()

    /** Lets the retry go: nothing is left on the watch with attempts left that it would offer. */
    fun disarm()
}
