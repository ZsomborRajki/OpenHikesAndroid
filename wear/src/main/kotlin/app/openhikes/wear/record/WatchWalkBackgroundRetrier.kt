package app.openhikes.wear.record

import app.openhikes.core.common.watch.WatchWalkSender
import app.openhikes.core.model.WatchWalkBackgroundRetry
import javax.inject.Inject

/** The watch's background retry, one attempt at a time. */
fun interface WatchWalkRetryAttempt {
    /** Runs one attempt: `true` when another should follow. */
    suspend fun attempt(): Boolean
}

/**
 * One attempt of the watch's background retry ([WatchWalkBackgroundRetry]), as
 * [WatchWalkRetryWorker] runs it, with the app's process perhaps started for it.
 *
 * It waits until the recorder has read its journal: until then the recorder holds every walk back,
 * since a journal left by a walk the process ended in may name one that must not go. Then it lets
 * [WatchWalkSender.retryInBackground] decide. The bound is the walks' own count of attempts, kept
 * beside them on the disk, not WorkManager's count of this work's runs, which starts over whenever
 * a round arms the retry again; and the attempt's round, nobody's ask, sends nothing while a
 * recording is under way on either device ([WatchAndPhoneRecordingCheck]).
 */
class WatchWalkBackgroundRetrier @Inject constructor(
    private val sender: WatchWalkSender,
    private val recorder: WatchRecorder
) : WatchWalkRetryAttempt {
    override suspend fun attempt(): Boolean {
        recorder.load().join()
        return sender.retryInBackground().triesAgain
    }
}
