package app.openhikes.core.data

import kotlinx.coroutines.CompletableDeferred

/** Records what it is asked to do and answers [workState] from it, without WorkManager. */
internal class RecordingDownloadScheduler : OfflineCountryDownloadScheduler {
    val enqueuedIds = mutableListOf<String>()
    val continuedIds = mutableListOf<String>()
    val cancelledIds = mutableListOf<String>()
    val workStates = mutableMapOf<String, OfflineDownloadWorkState>()
    var nextEnqueueResult: OfflineDownloadEnqueueResult = OfflineDownloadEnqueueResult.ENQUEUED
    var enqueueGate: CompletableDeferred<Unit>? = null

    override suspend fun enqueue(countryId: String): OfflineDownloadEnqueueResult {
        enqueuedIds.add(countryId)
        enqueueGate?.await()
        val result = nextEnqueueResult
        if (result == OfflineDownloadEnqueueResult.ENQUEUED) {
            workStates[countryId] = OfflineDownloadWorkState.ENQUEUED
        }
        return result
    }

    override suspend fun enqueueContinuation(
        countryId: String,
        delayMillis: Long,
        tryAtEpochMillis: Long?
    ): OfflineDownloadEnqueueResult {
        continuedIds.add(countryId)
        workStates[countryId] = OfflineDownloadWorkState.ENQUEUED
        return OfflineDownloadEnqueueResult.ENQUEUED
    }

    override suspend fun workState(countryId: String): OfflineDownloadWorkState =
        workStates[countryId] ?: OfflineDownloadWorkState.MISSING

    override suspend fun cancel(countryId: String) {
        cancelledIds.add(countryId)
        workStates[countryId] = OfflineDownloadWorkState.CANCELLED
    }
}
