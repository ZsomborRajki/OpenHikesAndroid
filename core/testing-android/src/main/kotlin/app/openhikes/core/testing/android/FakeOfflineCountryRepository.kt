package app.openhikes.core.testing.android

import app.openhikes.core.data.OfflineCountryRepository
import app.openhikes.core.data.OfflineDownloadExecutionResult
import app.openhikes.core.data.OfflineDownloadExecutionStep
import app.openhikes.core.data.OfflineRemovalOutcome
import app.openhikes.core.model.InstalledCountryRecord
import app.openhikes.core.model.OfflineCountriesState
import app.openhikes.core.model.OfflineCountry
import app.openhikes.core.model.OfflineCountryDownload
import app.openhikes.core.model.OfflineDownloadPhase
import app.openhikes.core.model.OfflineFileRole
import app.openhikes.core.model.OfflineHoldingsState
import app.openhikes.core.model.OfflineListPhase
import app.openhikes.core.model.OfflineRemoval
import app.openhikes.core.model.OfflineRemovalKind
import app.openhikes.core.model.removalOf
import app.openhikes.core.model.retryOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.yield

/**
 * Deterministic in-memory [OfflineCountryRepository] fake for ViewModel and Compose unit tests.
 */
@Suppress("TooManyFunctions")
class FakeOfflineCountryRepository(initialState: OfflineCountriesState = OfflineCountriesState(isPrepared = true)) :
    OfflineCountryRepository {
    private val stateFlow = MutableStateFlow(initialState)
    override val state: StateFlow<OfflineCountriesState> = stateFlow.asStateFlow()

    val downloadedIds = mutableListOf<String>()
    val retriedIds = mutableListOf<String>()
    val repairedIds = mutableListOf<String>()
    val cancelledIds = mutableListOf<String>()
    val deletedIds = mutableListOf<String>()
    val extendedIds = mutableListOf<String>()
    val trimmedIds = mutableListOf<String>()
    var refreshCount: Int = 0
        private set
    var startCount: Int = 0
        private set

    var nextCatalogRefreshOverride: List<OfflineCountry>? = null
    var failNextRefresh: Boolean = false
    var failHoldingsRead: Boolean = initialState.holdings == OfflineHoldingsState.UNREADABLE
    var recoveredHoldingsOverride: OfflineCountriesState? = null
    var startGate: CompletableDeferred<Unit>? = null

    /** While set, every cancel, delete and removal of extras fails and changes nothing. */
    var refuseRemovals: Boolean = false

    /** Each cancel, delete or removal of extras takes the first gate, if any, and waits for it. */
    val removalGates = ArrayDeque<CompletableDeferred<Unit>>()
    val retriedRemovals = mutableListOf<OfflineRemoval>()

    /** Values asked of `setIncludesDetail` / `setIncludesElevation`, in order. */
    val optionWrites = mutableListOf<Boolean>()
    var refuseOptionWrites: Boolean = false

    /** Each option write takes the first gate, if any, and waits for it before answering. */
    val optionWriteGates = ArrayDeque<CompletableDeferred<Unit>>()

    fun setState(newState: OfflineCountriesState) {
        failHoldingsRead = newState.holdings == OfflineHoldingsState.UNREADABLE
        stateFlow.value = newState
    }

    override suspend fun start() {
        startCount += 1
        ensurePrepared()
    }

    override suspend fun ensurePrepared() {
        startGate?.await()
        if (failHoldingsRead) {
            stateFlow.update {
                it.copy(
                    isAvailable = false,
                    isPrepared = false,
                    holdings = OfflineHoldingsState.UNREADABLE
                )
            }
            return
        }
        val recovery = recoveredHoldingsOverride
        if (recovery != null) {
            recoveredHoldingsOverride = null
            stateFlow.value = recovery.copy(
                isAvailable = true,
                isPrepared = true,
                holdings = OfflineHoldingsState.READY
            )
        } else {
            stateFlow.update {
                it.copy(
                    isAvailable = true,
                    isPrepared = true,
                    holdings = OfflineHoldingsState.READY
                )
            }
        }
    }

    override suspend fun refreshCatalog() {
        ensurePrepared()
        if (stateFlow.value.holdings == OfflineHoldingsState.UNREADABLE) return
        refreshCount += 1
        if (failNextRefresh) {
            stateFlow.update { it.copy(isPrepared = true, listPhase = OfflineListPhase.FAILED) }
            return
        }
        val offered = nextCatalogRefreshOverride ?: stateFlow.value.offered
        stateFlow.update { current ->
            current.copy(
                isPrepared = true,
                listPhase = OfflineListPhase.LOADED,
                catalogRevision = current.catalogRevision + 1L,
                offered = offered
            )
        }
    }

    override suspend fun downloadCountry(countryId: String) {
        downloadedIds.add(countryId)
        val current = stateFlow.value
        val country = current.offered.firstOrNull { it.id == countryId }
            ?: current.installed[countryId]?.country
            ?: return
        val files = current.filesToFetch(country)
        val download = OfflineCountryDownload(
            country = country,
            roles = files.map { it.role },
            phase = OfflineDownloadPhase.DOWNLOADING,
            writtenBytes = 0L,
            totalBytes = files.sumOf { it.byteCount }
        )
        stateFlow.update { it.copy(downloads = it.downloads + (countryId to download)) }
    }

    override suspend fun retryDownload(countryId: String) {
        retriedIds.add(countryId)
        stateFlow.update { current ->
            val existing = current.downloads[countryId] ?: return@update current
            current.copy(
                downloads = current.downloads + (
                    countryId to existing.copy(
                        phase = OfflineDownloadPhase.DOWNLOADING,
                        failure = null
                    )
                    )
            )
        }
    }

    override suspend fun repairCountry(countryId: String) {
        repairedIds.add(countryId)
        downloadCountry(countryId)
    }

    override suspend fun cancelDownload(countryId: String): OfflineRemovalOutcome {
        cancelledIds.add(countryId)
        return remove(stateFlow.value.removalOf(OfflineRemovalKind.CANCEL_DOWNLOAD, countryId))
    }

    override suspend fun deleteCountry(countryId: String): OfflineRemovalOutcome {
        deletedIds.add(countryId)
        return remove(stateFlow.value.removalOf(OfflineRemovalKind.DELETE_COUNTRY, countryId))
    }

    override suspend fun retryRemoval(removal: OfflineRemoval): OfflineRemovalOutcome {
        retriedRemovals.add(removal)
        return remove(stateFlow.value.retryOf(removal))
    }

    /**
     * Like the real repository, a removal changes nothing while [refuseRemovals] is set, as when the
     * list on disk cannot be written, and answers [OfflineRemovalOutcome.Failed]. Each removal first
     * waits for the first gate in [removalGates], if any; without one it still lets others run first,
     * as the write does.
     */
    private suspend fun remove(removal: OfflineRemoval?): OfflineRemovalOutcome {
        removalGates.removeFirstOrNull()?.await() ?: yield()
        // Checked again after the gate: what was asked may be gone by then.
        val live = removal?.let { stateFlow.value.retryOf(it) }
        return when {
            live == null -> OfflineRemovalOutcome.NothingToRemove
            refuseRemovals -> OfflineRemovalOutcome.Failed(live)
            else -> {
                apply(live)
                OfflineRemovalOutcome.Removed
            }
        }
    }

    private fun apply(live: OfflineRemoval) {
        val id = live.countryId
        when (live.kind) {
            OfflineRemovalKind.CANCEL_DOWNLOAD -> stateFlow.update { it.copy(downloads = it.downloads - id) }
            OfflineRemovalKind.DELETE_COUNTRY -> stateFlow.update {
                it.copy(
                    installed = it.installed - id,
                    downloads = it.downloads - id,
                    unopenable = it.unopenable - id
                )
            }
            OfflineRemovalKind.REMOVE_EXTRAS -> strip(id, live.installed?.roles.orEmpty())
        }
    }

    override suspend fun setIncludesDetail(enabled: Boolean): Boolean = saveOption(enabled) {
        it.copy(includesDetail = enabled)
    }

    override suspend fun setIncludesElevation(enabled: Boolean): Boolean = saveOption(enabled) {
        it.copy(includesElevation = enabled)
    }

    /**
     * Like the real repository, an *Extra Detail* or *Elevation Data* change shows only once it is
     * stored: each write first waits for its gate in [optionWriteGates], then refuses itself while
     * [refuseOptionWrites] is set, leaving the state as it was.
     */
    private suspend fun saveOption(enabled: Boolean, apply: (OfflineCountriesState) -> OfflineCountriesState): Boolean {
        optionWrites.add(enabled)
        optionWriteGates.removeFirstOrNull()?.await()
        if (refuseOptionWrites) return false
        stateFlow.update(apply)
        return true
    }

    override suspend fun extendCountry(countryId: String) {
        extendedIds.add(countryId)
        val current = stateFlow.value
        val listed = current.installed[countryId]?.let { current.offeredBuild(it) }
        val offer = if (listed != null) current.addition(countryId) else null
        if (listed != null && offer != null) {
            val download = OfflineCountryDownload(
                country = listed,
                roles = offer.files.map { it.role },
                phase = OfflineDownloadPhase.DOWNLOADING,
                writtenBytes = 0L,
                totalBytes = offer.byteCount
            )
            stateFlow.update { it.copy(downloads = it.downloads + (countryId to download)) }
        }
    }

    override suspend fun trimCountry(countryId: String): OfflineRemovalOutcome {
        trimmedIds.add(countryId)
        return remove(stateFlow.value.removalOf(OfflineRemovalKind.REMOVE_EXTRAS, countryId))
    }

    private fun strip(countryId: String, removedRoles: Set<OfflineFileRole>) {
        val record = stateFlow.value.installed[countryId] ?: return
        val stripped = record.copy(
            hasDetail = if (removedRoles.any { it.isDetail }) false else record.hasDetail,
            hasElevation = if (removedRoles.any { it.isElevation }) false else record.hasElevation
        )
        val nextUnopenable = stateFlow.value.unopenable[countryId]?.minus(removedRoles)?.takeIf { it.isNotEmpty() }
        stateFlow.update {
            it.copy(
                installed = it.installed + (countryId to stripped),
                unopenable = if (nextUnopenable != null) {
                    it.unopenable + (countryId to nextUnopenable)
                } else {
                    it.unopenable - countryId
                }
            )
        }
    }

    override suspend fun runScheduledDownloadStep(
        countryId: String,
        waitedForTryAt: Long?
    ): OfflineDownloadExecutionStep {
        val current = stateFlow.value
        val download = current.downloads[countryId]
            ?: return OfflineDownloadExecutionStep(OfflineDownloadExecutionResult.CANCELLED)
        val previous = current.installed[countryId]
        val sameBuild = previous != null && previous.country.build == download.country.build
        val record = InstalledCountryRecord(
            country = download.country,
            installedAtEpochMillis = 1_000L,
            hasDetail = download.hasDetail || (sameBuild && previous.hasDetail),
            hasElevation = download.hasElevation || (sameBuild && previous.hasElevation)
        )
        stateFlow.update {
            it.copy(
                installed = it.installed + (countryId to record),
                downloads = it.downloads - countryId
            )
        }
        return OfflineDownloadExecutionStep(OfflineDownloadExecutionResult.COMPLETED, download.attemptId)
    }
}
