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
        val step = offlineCountryRepository.runScheduledDownloadStep(countryId)
        return when (step.result) {
            OfflineDownloadExecutionResult.RETRY_LATER -> Result.retry()
            OfflineDownloadExecutionResult.CONTINUE_SLICE -> continueSlice(countryId, step.attemptId)
            OfflineDownloadExecutionResult.COMPLETED,
            OfflineDownloadExecutionResult.FAILED,
            OfflineDownloadExecutionResult.CANCELLED -> Result.success()
        }
    }

    private suspend fun continueSlice(countryId: String, attemptId: Long?): Result {
        val live = offlineCountryRepository.state.value.downloads[countryId]
        if (attemptId != null && (live == null || live.attemptId != attemptId)) {
            return Result.success()
        }
        val enqueueResult = scheduler.enqueueContinuation(countryId)
        offlineCountryRepository.finishContinuationEnqueue(countryId, attemptId, enqueueResult)
        return when (enqueueResult) {
            OfflineDownloadEnqueueResult.ENQUEUED -> Result.success()
            OfflineDownloadEnqueueResult.FAILED -> Result.failure()
        }
    }

    companion object {
        const val KEY_COUNTRY_ID = "country_id"
    }
}
