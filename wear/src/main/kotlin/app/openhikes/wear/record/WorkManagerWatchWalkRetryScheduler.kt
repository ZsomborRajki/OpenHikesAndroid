package app.openhikes.wear.record

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import app.openhikes.core.common.watch.WatchWalkRetryScheduler
import app.openhikes.core.model.WatchWalkBackgroundRetry
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [WatchWalkRetryScheduler] on WorkManager, which keeps the retry through the app's process
 * ending, the watch restarting, and the app being updated: one unique work whose attempts are
 * [WatchWalkRetryWorker]'s runs.
 *
 * - **Armed afresh:** [ExistingWorkPolicy.REPLACE], so each round that arms it starts the schedule
 *   over from its first delay. The sender never arms it while an attempt runs, so what is replaced
 *   is a wait, or a run that has not begun its attempt yet or has already settled its outcome.
 *   Starting over gives no walk more attempts: each walk's count is its own, beside it on the disk
 *   ([WatchWalkBackgroundRetry]).
 * - **Spaced as [WatchWalkBackgroundRetry] says:** its first delay as the work's initial delay, the
 *   rest as exponential back-off from [WatchWalkBackgroundRetry.BACKOFF_MILLIS], which WorkManager
 *   doubles after each run that asks for another, up to its ceiling of five hours. Each wait is a
 *   minimum, counted from the end of the run before: Doze and the app's standby bucket stretch it.
 * - **A battery that is not low:** nothing about a walk that waits safely on the watch is worth
 *   draining one. A low battery holds the attempt back without spending it.
 * - **No network constraint:** the link to the phone is Play services' Bluetooth or Wi-Fi
 *   connection to it, which a network constraint does not describe: it would hold an attempt back
 *   with the phone right there but offering no internet, and let it run on Wi-Fi with the phone at
 *   home. The attempt checks for the phone itself, without the radio.
 *
 * The request carries no data: an attempt reads what waits from the disk when it runs.
 */
@Singleton
class WorkManagerWatchWalkRetryScheduler @Inject constructor(@ApplicationContext private val context: Context) :
    WatchWalkRetryScheduler {
    override fun arm() {
        workManager()?.enqueueUniqueWork(UNIQUE_WORK_NAME, ExistingWorkPolicy.REPLACE, buildWorkRequest())
    }

    override fun disarm() {
        workManager()?.cancelUniqueWork(UNIQUE_WORK_NAME)
    }

    /** WorkManager, set up on demand by the app; without it the walk waits for the next ask. */
    private fun workManager(): WorkManager? = try {
        WorkManager.getInstance(context)
    } catch (_: IllegalStateException) {
        null
    }

    companion object {
        /** Stored with the queued work, like [WatchWalkRetryWorker]'s class name: keep both as they are. */
        const val UNIQUE_WORK_NAME = "watch-walk-retry"

        fun buildWorkRequest(): OneTimeWorkRequest = OneTimeWorkRequestBuilder<WatchWalkRetryWorker>()
            .setInitialDelay(WatchWalkBackgroundRetry.FIRST_DELAY_MILLIS, TimeUnit.MILLISECONDS)
            .setBackoffCriteria(
                BackoffPolicy.EXPONENTIAL,
                WatchWalkBackgroundRetry.BACKOFF_MILLIS,
                TimeUnit.MILLISECONDS
            )
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
            .build()
    }
}
