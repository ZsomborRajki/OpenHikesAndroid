package app.openhikes.core.data

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject

/**
 * Background [CoroutineWorker] executing a queued offline country PMTiles download, SHA-256
 * verification, and atomic index installation via [OfflineCountryRepository].
 */
@HiltWorker
class OfflineCountryDownloadWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val offlineCountryRepository: OfflineCountryRepository,
    private val scheduler: OfflineCountryDownloadScheduler
) : CoroutineWorker(appContext, workerParams) {
    override suspend fun doWork(): Result {
        val countryId = inputData.getString(KEY_COUNTRY_ID)?.takeIf { it.isNotBlank() }
            ?: return Result.failure()
        val step = offlineCountryRepository.runScheduledDownloadStep(
            countryId = countryId,
            waitedForTryAt = inputData.keyValueMap[KEY_TRY_AT] as? Long
        )
        return when (step.result) {
            OfflineDownloadExecutionResult.RETRY_LATER -> Result.retry()
            OfflineDownloadExecutionResult.CONTINUE_SLICE,
            OfflineDownloadExecutionResult.RETRY_CONNECTION -> continueDownload(countryId, step)

            OfflineDownloadExecutionResult.COMPLETED,
            OfflineDownloadExecutionResult.FAILED,
            OfflineDownloadExecutionResult.CANCELLED -> Result.success()
        }
    }

    private suspend fun continueDownload(countryId: String, step: OfflineDownloadExecutionStep): Result = when (
        offlineCountryRepository.continueScheduledDownload(countryId, step.attemptId) {
            scheduler.enqueueContinuation(countryId, step.delayMillis, step.tryAtEpochMillis)
        }
    ) {
        OfflineDownloadEnqueueResult.FAILED -> Result.failure()
        OfflineDownloadEnqueueResult.ENQUEUED, null -> Result.success()
    }

    companion object {
        const val KEY_COUNTRY_ID = "country_id"

        /** The planned try this request waited for, absent on every other request. */
        const val KEY_TRY_AT = "try_at_epoch_millis"
    }
}
