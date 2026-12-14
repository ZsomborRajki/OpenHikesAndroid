package app.openhikes.core.data

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.Duration
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Schedules and cancels background offline country downloads.
 */
interface OfflineCountryDownloadScheduler {
    fun enqueue(countryId: String)

    fun enqueueContinuation(countryId: String)

    fun cancel(countryId: String)
}

/**
 * Production [OfflineCountryDownloadScheduler] backed by AndroidX [WorkManager] with
 * unmetered Wi-Fi and non-low-battery constraints.
 *
 * A download waiting for Wi-Fi, or paused by Battery Saver or heat, comes back to WorkManager as a
 * retry. Retries back off linearly: each wait grows by [RETRY_BACKOFF] instead of doubling, so a
 * pause lasting an evening is retried every 20 minutes or so rather than drifting toward
 * WorkManager's five-hour cap and resuming hours after the device stopped conserving.
 */
@Singleton
internal class WorkManagerOfflineCountryDownloadScheduler @Inject constructor(
    @ApplicationContext private val context: Context
) : OfflineCountryDownloadScheduler {
    override fun enqueue(countryId: String) {
        val request = buildWorkRequest(countryId)
        WorkManager.getInstance(context).enqueueUniqueWork(
            uniqueWorkName(countryId),
            ExistingWorkPolicy.REPLACE,
            request
        )
    }

    override fun enqueueContinuation(countryId: String) {
        val request = buildWorkRequest(countryId)
        WorkManager.getInstance(context).enqueueUniqueWork(
            uniqueWorkName(countryId),
            ExistingWorkPolicy.APPEND_OR_REPLACE,
            request
        )
    }

    override fun cancel(countryId: String) {
        WorkManager.getInstance(context).cancelUniqueWork(uniqueWorkName(countryId))
    }

    companion object {
        const val WORK_TAG = "offline-country-download"
        val RETRY_BACKOFF: Duration = Duration.ofSeconds(30)

        fun uniqueWorkName(countryId: String): String = "offline-country-$countryId"

        fun buildWorkRequest(countryId: String): OneTimeWorkRequest {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.UNMETERED)
                .setRequiresBatteryNotLow(true)
                .build()
            return OneTimeWorkRequestBuilder<OfflineCountryDownloadWorker>()
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.LINEAR, RETRY_BACKOFF)
                .setInputData(workDataOf(OfflineCountryDownloadWorker.KEY_COUNTRY_ID to countryId))
                .addTag(WORK_TAG)
                .addTag(uniqueWorkName(countryId))
                .build()
        }
    }
}
