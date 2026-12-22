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
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.Duration
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first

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
 * active nor confirmed gone, and the caller asks again later.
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

    val isConfirmedGone: Boolean
        get() = this == FAILED || this == CANCELLED || this == MISSING
}

/**
 * Schedules, inspects, and cancels background offline country downloads.
 */
interface OfflineCountryDownloadScheduler {
    suspend fun enqueue(countryId: String): OfflineDownloadEnqueueResult

    /** Queues [countryId]'s next run behind the one under way, [delayMillis] after that one ends. */
    suspend fun enqueueContinuation(countryId: String, delayMillis: Long = 0L): OfflineDownloadEnqueueResult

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
        policy = ExistingWorkPolicy.REPLACE
    )

    override suspend fun enqueueContinuation(countryId: String, delayMillis: Long): OfflineDownloadEnqueueResult =
        enqueueUnique(
            countryId = countryId,
            policy = ExistingWorkPolicy.APPEND_OR_REPLACE,
            delayMillis = delayMillis
        )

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
        delayMillis: Long = 0L
    ): OfflineDownloadEnqueueResult = try {
        val request = buildWorkRequest(countryId, delayMillis)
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

        fun buildWorkRequest(countryId: String, delayMillis: Long = 0L): OneTimeWorkRequest {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.UNMETERED)
                .setRequiresBatteryNotLow(true)
                .build()
            return OneTimeWorkRequestBuilder<OfflineCountryDownloadWorker>()
                .setConstraints(constraints)
                .setInitialDelay(Duration.ofMillis(delayMillis))
                .setBackoffCriteria(BackoffPolicy.LINEAR, RETRY_BACKOFF)
                .setInputData(workDataOf(OfflineCountryDownloadWorker.KEY_COUNTRY_ID to countryId))
                .addTag(WORK_TAG)
                .addTag(uniqueWorkName(countryId))
                .build()
        }
    }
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
