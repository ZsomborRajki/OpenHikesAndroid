package app.openhikes.core.data

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.await
import androidx.work.workDataOf
import com.google.common.util.concurrent.ListenableFuture
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.Duration
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * Outcome of enqueuing unique WorkManager work for an offline country download.
 */
enum class OfflineDownloadEnqueueResult {
    ENQUEUED,
    FAILED
}

/**
 * Current state of a country's unique WorkManager download chain.
 *
 * [UNKNOWN] means the lookup itself failed: the chain may still be healthy, so it is neither
 * active nor over, and the caller asks again later.
 *
 * [MISSING] means WorkManager holds no request at all. A download still under way that has none lost
 * it: the process ended before it was queued, or WorkManager emptied its own database, which it does
 * when a phone with no storage left keeps it from opening it. So it is asked for again.
 */
enum class OfflineDownloadWorkState {
    RUNNING,
    ENQUEUED,
    BLOCKED,
    FAILED,
    CANCELLED,
    MISSING,
    UNKNOWN;

    val isActive: Boolean
        get() = this == RUNNING || this == ENQUEUED || this == BLOCKED

    /** The chain ended without the country, and only the hiker starts it again. */
    val isOver: Boolean
        get() = this == FAILED || this == CANCELLED

    /** No request is known to be waiting, and none is known to have ended. */
    val isUnconfirmed: Boolean
        get() = this == MISSING || this == UNKNOWN
}

/**
 * Schedules, inspects, and cancels background offline country downloads.
 */
interface OfflineCountryDownloadScheduler {
    suspend fun enqueue(countryId: String): OfflineDownloadEnqueueResult

    /**
     * Queues [countryId]'s next run behind the one under way, [delayMillis] after that one ends, for
     * the try planned at [tryAtEpochMillis] if it is one. A run already queued there becomes this
     * one, so a run started over after the process died never leaves two behind it.
     */
    suspend fun enqueueContinuation(
        countryId: String,
        delayMillis: Long = 0L,
        tryAtEpochMillis: Long? = null
    ): OfflineDownloadEnqueueResult

    suspend fun workState(countryId: String): OfflineDownloadWorkState

    suspend fun cancel(countryId: String)
}

/**
 * Production [OfflineCountryDownloadScheduler] backed by AndroidX [WorkManager] with
 * unmetered Wi-Fi and non-low-battery constraints.
 *
 * A download waiting for Wi-Fi, or paused by Battery Saver or heat, comes back to WorkManager as a
 * retry. Retries back off linearly: each wait grows by [RETRY_BACKOFF] instead of doubling, so a
 * pause lasting an evening is retried every 20 minutes or so rather than drifting toward
 * WorkManager's five-hour cap and resuming hours after the device stopped conserving.
 *
 * The next try after a connection error is a new request instead, with the wait as its initial
 * delay: a retry's backoff counts every run, the policy's own included, and cannot follow a server's
 * `Retry-After`. WorkManager keeps the request and what is left of its delay across process death, a
 * restart and an app update, and the unmetered constraint holds after the delay as before it.
 */
@Singleton
internal class WorkManagerOfflineCountryDownloadScheduler @Inject constructor(
    @ApplicationContext private val context: Context
) : OfflineCountryDownloadScheduler {
    override suspend fun enqueue(countryId: String): OfflineDownloadEnqueueResult = enqueueUnique(
        countryId = countryId,
        policy = ExistingWorkPolicy.REPLACE,
        request = buildWorkRequest(countryId)
    )

    override suspend fun enqueueContinuation(
        countryId: String,
        delayMillis: Long,
        tryAtEpochMillis: Long?
    ): OfflineDownloadEnqueueResult {
        val isUpdated = updateQueuedContinuation(countryId) { queuedId ->
            buildWorkRequest(countryId, delayMillis, tryAtEpochMillis, queuedId)
        }
        return if (isUpdated) {
            OfflineDownloadEnqueueResult.ENQUEUED
        } else {
            enqueueUnique(
                countryId = countryId,
                policy = ExistingWorkPolicy.APPEND_OR_REPLACE,
                request = buildWorkRequest(countryId, delayMillis, tryAtEpochMillis)
            )
        }
    }

    /**
     * Turns the run queued behind the one under way, if there is one, into what [requestFor] builds
     * for its id. Behind a running worker only a blocked request can be waiting. Returns `false` if
     * there was none.
     */
    private suspend fun updateQueuedContinuation(countryId: String, requestFor: (UUID) -> OneTimeWorkRequest): Boolean =
        try {
            val workManager = WorkManager.getInstance(context)
            val queued = workManager.getWorkInfosForUniqueWorkFlow(uniqueWorkName(countryId))
                .first()
                .firstOrNull { it.state == WorkInfo.State.BLOCKED }
            queued != null &&
                workManager.updateWork(requestFor(queued.id)).awaitResult() != WorkManager.UpdateResult.NOT_APPLIED
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (@Suppress("TooGenericExceptionCaught") _: Throwable) {
            false
        }

    override suspend fun workState(countryId: String): OfflineDownloadWorkState = try {
        WorkManager.getInstance(context)
            .getWorkInfosForUniqueWorkFlow(uniqueWorkName(countryId))
            .first()
            .toOfflineDownloadWorkState()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (@Suppress("TooGenericExceptionCaught") _: Throwable) {
        OfflineDownloadWorkState.UNKNOWN
    }

    override suspend fun cancel(countryId: String) {
        try {
            WorkManager.getInstance(context)
                .cancelUniqueWork(uniqueWorkName(countryId))
                .await()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (@Suppress("TooGenericExceptionCaught") _: Throwable) {
            // WorkManager unavailable (for example an uninitialized test process) or cancel failed.
        }
    }

    private suspend fun enqueueUnique(
        countryId: String,
        policy: ExistingWorkPolicy,
        request: OneTimeWorkRequest
    ): OfflineDownloadEnqueueResult = try {
        WorkManager.getInstance(context)
            .enqueueUniqueWork(uniqueWorkName(countryId), policy, request)
            .await()
        OfflineDownloadEnqueueResult.ENQUEUED
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (@Suppress("TooGenericExceptionCaught") _: Throwable) {
        OfflineDownloadEnqueueResult.FAILED
    }

    companion object {
        const val WORK_TAG = "offline-country-download"
        val RETRY_BACKOFF: Duration = Duration.ofSeconds(30)

        fun uniqueWorkName(countryId: String): String = "offline-country-$countryId"

        fun buildWorkRequest(
            countryId: String,
            delayMillis: Long = 0L,
            tryAtEpochMillis: Long? = null,
            id: UUID = UUID.randomUUID()
        ): OneTimeWorkRequest {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.UNMETERED)
                .setRequiresBatteryNotLow(true)
                .build()
            return OneTimeWorkRequestBuilder<OfflineCountryDownloadWorker>()
                .setConstraints(constraints)
                .setInitialDelay(Duration.ofMillis(delayMillis))
                .setBackoffCriteria(BackoffPolicy.LINEAR, RETRY_BACKOFF)
                .setInputData(
                    workDataOf(
                        OfflineCountryDownloadWorker.KEY_COUNTRY_ID to countryId,
                        OfflineCountryDownloadWorker.KEY_TRY_AT to tryAtEpochMillis
                    )
                )
                .setId(id)
                .addTag(WORK_TAG)
                .addTag(uniqueWorkName(countryId))
                .build()
        }
    }
}

private suspend fun <T> ListenableFuture<T>.awaitResult(): T = suspendCancellableCoroutine { continuation ->
    addListener({ continuation.resumeWith(runCatching { get() }) }, { it.run() })
}

internal fun List<WorkInfo>.toOfflineDownloadWorkState(): OfflineDownloadWorkState = when {
    any { it.state == WorkInfo.State.RUNNING } -> OfflineDownloadWorkState.RUNNING
    any { it.state == WorkInfo.State.ENQUEUED } -> OfflineDownloadWorkState.ENQUEUED
    any { it.state == WorkInfo.State.BLOCKED } -> OfflineDownloadWorkState.BLOCKED
    any { it.state == WorkInfo.State.FAILED } -> OfflineDownloadWorkState.FAILED
    any { it.state == WorkInfo.State.CANCELLED } -> OfflineDownloadWorkState.CANCELLED
    else -> OfflineDownloadWorkState.MISSING
}

/**
 * Asks [OfflineCountryDownloadScheduler.workState], reading a lookup that throws as
 * [OfflineDownloadWorkState.UNKNOWN] rather than as work that is gone.
 */
internal suspend fun OfflineCountryDownloadScheduler.lookupWorkState(countryId: String): OfflineDownloadWorkState =
    try {
        workState(countryId)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (@Suppress("TooGenericExceptionCaught") _: Throwable) {
        OfflineDownloadWorkState.UNKNOWN
    }
