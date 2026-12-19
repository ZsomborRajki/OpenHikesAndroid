package app.openhikes.core.common.watch

/**
 * Where the watch arms its bounded background retry of the walks the phone has not stored
 * ([app.openhikes.core.model.WatchWalkBackgroundRetry]): somewhere that outlives the app's process
 * and the watch restarting. WorkManager on the watch; a fake in tests, which never touch the real
 * one or the wall clock.
 */
interface WatchWalkRetryScheduler {
    /**
     * Arms the retry, unless it is armed already: one under way keeps its count of attempts, so
     * asks that come while it runs never stretch it. Called just before a round offers a walk.
     */
    fun arm()

    /** Lets the retry go: nothing is left on the watch that it would offer. */
    fun disarm()
}
