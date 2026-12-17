package app.openhikes.core.data

import app.openhikes.core.model.OfflineCountriesState
import kotlinx.coroutines.flow.StateFlow

/**
 * Result returned to [OfflineCountryDownloadWorker] after executing a scheduled download.
 */
enum class OfflineDownloadExecutionResult {
    COMPLETED,
    CONTINUE_SLICE,
    FAILED,
    CANCELLED,
    RETRY_LATER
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

    suspend fun downloadCountry(countryId: String)

    suspend fun retryDownload(countryId: String)

    suspend fun repairCountry(countryId: String)

    suspend fun cancelDownload(countryId: String)

    suspend fun deleteCountry(countryId: String)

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
    suspend fun trimCountry(countryId: String)

    suspend fun runScheduledDownload(countryId: String): OfflineDownloadExecutionResult
}
