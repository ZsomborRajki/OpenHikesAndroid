package app.openhikes.core.data

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** Arranges for the share sheet's expired copies to be swept, whether or not the app still runs. */
fun interface ShareCacheSweepScheduler {
    /** Called after each share: sweeps once the copy just written has expired. */
    fun scheduleSweep()
}

/**
 * [ShareCacheSweepScheduler] backed by WorkManager, which keeps the sweep across process death and
 * reboots. Each share replaces the pending sweep with one due when its own copy expires, by when
 * every earlier copy has expired too, so one sweep is ever pending however often the hiker shares.
 *
 * Nothing about the sweep is urgent (the next share and the next app start sweep too), so it
 * waits for the phone to be idle and its battery not low: it runs in a window the system already
 * keeps for maintenance and never wakes the phone for itself.
 */
@Singleton
internal class WorkManagerShareCacheSweepScheduler @Inject constructor(
    @ApplicationContext private val context: Context
) : ShareCacheSweepScheduler {
    override fun scheduleSweep() {
        WorkManager.getInstance(context)
            .enqueueUniqueWork(UNIQUE_WORK_NAME, ExistingWorkPolicy.REPLACE, buildWorkRequest())
    }

    internal companion object {
        const val UNIQUE_WORK_NAME = "share-cache-sweep"

        /** A minute past the copy's retention, so the sweep never runs a moment too early for it. */
        val SWEEP_DELAY_MILLIS = ShareFileStore.RETENTION_MILLIS + TimeUnit.MINUTES.toMillis(1)

        fun buildWorkRequest(): OneTimeWorkRequest = OneTimeWorkRequestBuilder<ShareCacheSweepWorker>()
            .setInitialDelay(SWEEP_DELAY_MILLIS, TimeUnit.MILLISECONDS)
            .setConstraints(
                Constraints.Builder()
                    .setRequiresDeviceIdle(true)
                    .setRequiresBatteryNotLow(true)
                    .build()
            )
            .build()
    }
}

/** Sweeps the share sheet's expired copies ([ShareCache.sweepExpired]). */
@HiltWorker
internal class ShareCacheSweepWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val shareCache: ShareCache
) : CoroutineWorker(appContext, workerParams) {
    override suspend fun doWork(): Result {
        shareCache.sweepExpired()
        return Result.success()
    }
}
