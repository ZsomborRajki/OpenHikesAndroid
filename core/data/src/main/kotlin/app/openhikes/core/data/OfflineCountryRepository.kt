package app.openhikes.core.data

import app.openhikes.core.model.OfflineCountriesState
import app.openhikes.core.model.OfflineRemoval
import kotlinx.coroutines.flow.StateFlow

/**
 * Result returned to [OfflineCountryDownloadWorker] after executing a scheduled download.
 */
enum class OfflineDownloadExecutionResult {
    COMPLETED,
    CONTINUE_SLICE,
    FAILED,
    CANCELLED,

    /** The network policy holds the download back: WorkManager runs the same request again. */
    RETRY_LATER,

    /** A connection error that can pass: the next try is due after the step's `delayMillis`. */
    RETRY_CONNECTION
}

/**
 * Execution outcome paired with the download attempt identity that produced it, so a worker can
 * guard continuation enqueue results against cancellation, retry, or a newer build. A continuation
 * waits [delayMillis] before it runs; where it is the try planned for [tryAtEpochMillis], it says so
 * when it does (see [OfflineCountryRepository.runScheduledDownloadStep]).
 */
data class OfflineDownloadExecutionStep(
    val result: OfflineDownloadExecutionResult,
    val attemptId: Long? = null,
    val delayMillis: Long = 0L,
    val tryAtEpochMillis: Long? = null
)

/**
 * How a removal the hiker asked for ([OfflineCountryRepository.cancelDownload],
 * [OfflineCountryRepository.deleteCountry], [OfflineCountryRepository.trimCountry] or
 * [OfflineCountryRepository.retryRemoval]) ended.
 */
sealed interface OfflineRemovalOutcome {
    /** Done: the download is stopped, or the files are no longer the area's. */
    data object Removed : OfflineRemovalOutcome

    /** There was nothing left that it was asked to remove, so nothing was touched. */
    data object NothingToRemove : OfflineRemovalOutcome

    /**
     * The list on disk that says what the device holds could not be written, so nothing changed:
     * the download goes on, and the files stay, counted, opened and offered as before. Pass
     * [removal] to [OfflineCountryRepository.retryRemoval] to try again.
     */
    data class Failed(val removal: OfflineRemoval) : OfflineRemovalOutcome
}

/**
 * Main-safe repository owning the offline country catalog, WorkManager downloads, SHA-256
 * verification, atomic country index, and *Extra Detail* / *Elevation Data* offers.
 */
@Suppress("TooManyFunctions")
interface OfflineCountryRepository {
    val state: StateFlow<OfflineCountriesState>

    suspend fun start()

    /**
     * Ensures the local offline country index and installed PMTiles archives have been opened from
     * disk without triggering network activity. Safe to call concurrently with [start]. Where the
     * index or the pending list could not be read, it does not read them again: [start] and
     * [refreshCatalog] do.
     */
    suspend fun ensurePrepared() = Unit

    suspend fun refreshCatalog()

    /**
     * Starts downloading [countryId], or its update. Like every other change the hiker taps here, it is
     * carried out whatever becomes of the caller, whose scope may end with the screen the hiker leaves:
     * canceling the caller only ends its wait. Changes are carried out in the order of the calls.
     */
    suspend fun downloadCountry(countryId: String)

    /**
     * Starts [countryId]'s failed download again. The download shows
     * [app.openhikes.core.model.OfflineDownloadPhase.STARTING] at once, while the server's list is
     * read, and a second call meanwhile does nothing. A list that cannot be read fails it again,
     * unless Data Saver, Battery Saver or heat holds downloads back: then it goes by the list read last,
     * and waits or is refused as a first download is. Canceling the download, or deleting the country,
     * ends it.
     */
    suspend fun retryDownload(countryId: String)

    suspend fun repairCountry(countryId: String)

    /**
     * Stops [countryId]'s download and deletes what it brought so far, once the list of downloads
     * under way no longer names it. When that list cannot be written, nothing is stopped or
     * deleted, and the outcome says so.
     */
    suspend fun cancelDownload(countryId: String): OfflineRemovalOutcome

    /**
     * Deletes the downloaded area [countryId], after first canceling any download for it. Its files
     * are deleted only once the index no longer names them; when the index cannot be written, the
     * area stays as it was, and the outcome says so.
     */
    suspend fun deleteCountry(countryId: String): OfflineRemovalOutcome

    /**
     * Stores *Extra Detail* and, only once it is stored, makes the download sizes and the files of
     * the next download follow it. Returns `false`, changing nothing, when the setting could not be
     * stored. Waits for a running change to the downloads, and a download started meanwhile waits
     * for it, so no download is planned with a value that is about to change.
     */
    suspend fun setIncludesDetail(enabled: Boolean): Boolean

    /** Stores *Elevation Data* the way [setIncludesDetail] stores *Extra Detail*. */
    suspend fun setIncludesElevation(enabled: Boolean): Boolean

    /**
     * Starts downloading the optional files currently offered by [OfflineCountriesState.addition]
     * for an already-installed country.
     */
    suspend fun extendCountry(countryId: String)

    /**
     * Deletes the optional files currently offered by [OfflineCountriesState.removal] from an
     * already-installed country without deleting the country itself.
     */
    suspend fun trimCountry(countryId: String): OfflineRemovalOutcome

    /**
     * Tries a [OfflineRemovalOutcome.Failed] removal again, rechecked against what the device holds
     * now (see `OfflineCountriesState.retryOf`): it removes the same files or fewer, never a newer
     * build, a download started since, or extras the switches ask for again.
     */
    suspend fun retryRemoval(removal: OfflineRemoval): OfflineRemovalOutcome

    suspend fun runScheduledDownload(countryId: String): OfflineDownloadExecutionResult

    /**
     * Runs [countryId]'s download until its next stop. [waitedForTryAt] names the planned try whose
     * wait WorkManager has kept. Any other run, while a try is still to come, transfers nothing and
     * hands over to that try for what is left of its wait.
     */
    suspend fun runScheduledDownloadStep(
        countryId: String,
        waitedForTryAt: Long? = null
    ): OfflineDownloadExecutionStep = OfflineDownloadExecutionStep(
        result = runScheduledDownload(countryId),
        attemptId = state.value.downloads[countryId]?.attemptId
    )

    /**
     * Submits a worker's continuation (the next slice, or the next try) through [enqueue] only
     * while [attemptId] is still the live download, ordered against cancellation, retry and newer
     * builds. Returns `null` when the attempt is stale and nothing was submitted; a failed
     * submission leaves the download failed, with its partial files, for the hiker to retry.
     */
    suspend fun continueScheduledDownload(
        countryId: String,
        attemptId: Long?,
        enqueue: suspend () -> OfflineDownloadEnqueueResult
    ): OfflineDownloadEnqueueResult? = enqueue()
}
