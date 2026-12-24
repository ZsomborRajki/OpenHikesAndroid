package app.openhikes.core.data

import app.openhikes.core.model.OfflineCountryDownload
import app.openhikes.core.model.OfflineDownloadPhase
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * [DefaultOfflineCountryRepository]'s side of WorkManager: every submission and cancellation it
 * makes, and the recovered downloads whose request WorkManager could not confirm at launch.
 *
 * WorkManager applies unique-work operations in the order they are called, so [submitMutex]
 * orders them: a submission checks under it that its attempt is still the live download, and a
 * removal or retry issues its cancel under it too. A stale attempt's late request can never
 * replace a newer build's chain, and a cancel always lands after the request it cancels.
 * [submitMutex] is acquired inside the repository's [mutationMutex], never the other way round,
 * so a refused request is failed only after it is released.
 *
 * A lookup that fails is not an absence: the recovered download keeps the phase its network
 * implies, and is asked about again at the next start or catalog refresh until WorkManager
 * answers, or a worker runs for it and so proves the chain alive. A request WorkManager answers it
 * does not have was lost, not refused, so it is made again, and one it cannot take yet, on a phone
 * with no storage left, is made at the next of those moments.
 */
internal class OfflineCountryWorkSubmissions(
    private val scheduler: OfflineCountryDownloadScheduler,
    private val mutationMutex: Mutex,
    private val downloads: () -> Map<String, OfflineCountryDownload>,
    private val failConnectionLocked: suspend (countryId: String, attemptId: Long) -> Unit
) {
    private val submitMutex = Mutex()

    /** Recovered attempts by country with no confirmed request. Guarded by [mutationMutex]. */
    private val unconfirmedWork = mutableMapOf<String, Long>()

    /** Replaces the unconfirmed attempts with a launch's. Callers hold [mutationMutex]. */
    fun resetUnconfirmedLocked(unconfirmed: Map<String, Long> = emptyMap()) {
        unconfirmedWork.clear()
        unconfirmedWork.putAll(unconfirmed)
    }

    /** A worker running for [countryId] is its chain, alive. */
    suspend fun confirmRunning(countryId: String) {
        mutationMutex.withLock { unconfirmedWork.remove(countryId) }
    }

    /**
     * Asks WorkManager again about the unconfirmed attempts. Work still queued, blocked or running
     * is left alone, work confirmed over fails the attempt for the hiker to retry, and a request that
     * was lost is made again.
     */
    suspend fun confirmRecovered() {
        val unconfirmed = mutationMutex.withLock { unconfirmedWork.toMap() }
        for ((countryId, attemptId) in unconfirmed) {
            val workState = scheduler.lookupWorkState(countryId)
            if (workState == OfflineDownloadWorkState.UNKNOWN) continue
            withContext(NonCancellable) {
                val isClaimed = mutationMutex.withLock {
                    val isClaimed = unconfirmedWork.remove(countryId, attemptId)
                    if (isClaimed && workState.isOver && awaitsWork(countryId, attemptId)) {
                        failConnectionLocked(countryId, attemptId)
                    }
                    isClaimed
                }
                if (isClaimed && workState == OfflineDownloadWorkState.MISSING) enqueueLost(countryId, attemptId)
            }
        }
    }

    /** Makes [attemptId]'s lost request again, and keeps it unconfirmed if WorkManager refuses it. */
    private suspend fun enqueueLost(countryId: String, attemptId: Long) {
        val result = submitMutex.withLock {
            if (awaitsWork(countryId, attemptId)) scheduler.enqueue(countryId) else null
        }
        if (result == OfflineDownloadEnqueueResult.FAILED) {
            mutationMutex.withLock {
                if (awaitsWork(countryId, attemptId)) unconfirmedWork[countryId] = attemptId
            }
        }
    }

    /** Submits [attemptId]'s first request, failing the attempt if WorkManager refuses it. */
    suspend fun enqueue(countryId: String, attemptId: Long) {
        submit(countryId, attemptId) { scheduler.enqueue(countryId) }
    }

    /**
     * Submits [enqueue] for [attemptId] only while it is still the live download waiting for work,
     * failing the attempt if WorkManager refuses it. Returns `null` without submitting once stale.
     */
    suspend fun submit(
        countryId: String,
        attemptId: Long,
        enqueue: suspend () -> OfflineDownloadEnqueueResult
    ): OfflineDownloadEnqueueResult? = withContext(NonCancellable) {
        val result = submitMutex.withLock { if (awaitsWork(countryId, attemptId)) enqueue() else null }
        if (result == OfflineDownloadEnqueueResult.FAILED) {
            mutationMutex.withLock {
                withContext(NonCancellable) {
                    if (awaitsWork(countryId, attemptId)) failConnectionLocked(countryId, attemptId)
                }
            }
        }
        result
    }

    /** Cancels [countryId]'s unique work after any submission already under way. */
    suspend fun cancel(countryId: String) = submitMutex.withLock { scheduler.cancel(countryId) }

    private fun awaitsWork(countryId: String, attemptId: Long): Boolean {
        val download = downloads()[countryId] ?: return false
        return download.attemptId == attemptId &&
            !download.isStopped &&
            download.phase != OfflineDownloadPhase.CHECKING
    }
}
