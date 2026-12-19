package app.openhikes.wear.record

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

/**
 * Runs one attempt of the watch's background retry when WorkManager says it is due, with the app's
 * process started for it if need be ([WorkManagerWatchWalkRetryScheduler]), and tells WorkManager
 * whether another follows ([Result.retry], whose back-off spaces them) or the retry is over
 * ([Result.success]: delivered, nothing left to offer, no phone in reach, or the attempts spent).
 * Either way the walks the phone has not stored stay on the watch.
 *
 * WorkManager makes it with its default factory, by the class name that queued work stores, so it
 * reaches the app's graph through a Hilt entry point rather than a factory of its own, and its name
 * stays as it is (WorkManager's own R8 rules keep it, and its constructor, in the release build).
 */
class WatchWalkRetryWorker internal constructor(
    context: Context,
    params: WorkerParameters,
    private val retry: () -> WatchWalkRetryAttempt
) : CoroutineWorker(context, params) {
    constructor(context: Context, params: WorkerParameters) : this(
        context,
        params,
        { EntryPointAccessors.fromApplication(context, WatchWalkRetryEntryPoint::class.java).retryAttempt() }
    )

    override suspend fun doWork(): Result =
        if (retry().attempt(number = runAttemptCount + 1)) Result.retry() else Result.success()
}

/** How [WatchWalkRetryWorker] reaches the app's graph. */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface WatchWalkRetryEntryPoint {
    fun retryAttempt(): WatchWalkRetryAttempt
}
