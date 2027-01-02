package app.openhikes.core.data

import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.offline.OfflineCountryStore
import app.openhikes.core.model.OfflineConnectionRetry
import app.openhikes.core.model.OfflineCountriesState
import app.openhikes.core.model.OfflineCountry
import app.openhikes.core.model.OfflineCountryDownload
import app.openhikes.core.model.OfflineCountryFile
import app.openhikes.core.model.OfflineDownloadFailure
import app.openhikes.core.model.OfflineDownloadPhase
import app.openhikes.core.model.OfflineFileRole
import app.openhikes.core.model.OfflineHoldingsState
import app.openhikes.core.model.OfflineRemoval
import app.openhikes.core.model.OfflineRemovalKind
import app.openhikes.core.model.TileNetworkDecision
import app.openhikes.core.model.TileNetworkDenialReason
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.model.UserSettings
import app.openhikes.core.model.removalOf
import app.openhikes.core.model.retryOf
import app.openhikes.core.network.OfflineCountryServer
import app.openhikes.core.network.TileNetworkPolicy
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Production [OfflineCountryRepository] coordinating `countries/manifest.json` catalog refreshes,
 * WorkManager-scheduled PMTiles downloads, SHA-256 verification, atomic `index.json` persistence,
 * and *Extra Detail* / *Elevation Data* per-country offers.
 */
@Singleton
@Suppress("TooManyFunctions", "LongParameterList")
internal class DefaultOfflineCountryRepository @Inject constructor(
    store: OfflineCountryStore,
    private val server: OfflineCountryServer,
    private val scheduler: OfflineCountryDownloadScheduler,
    private val tileNetworkPolicy: TileNetworkPolicy,
    private val userSettingsRepository: UserSettingsRepository,
    private val executor: OfflineCountryDownloadExecutor,
    private val reconciler: OfflineCountryReconciler,
    @ApplicationScope applicationScope: CoroutineScope,
    @IoDispatcher ioDispatcher: CoroutineDispatcher
) : OfflineCountryRepository {
    private val prepareMutex = Mutex()
    private val mutationMutex = Mutex()
    private val stateFlow = MutableStateFlow(OfflineCountriesState())
    private val taps = OfflineCountryTaps(applicationScope)
    private val list = OfflineCountryListReader(server, store, stateFlow, taps, ioDispatcher)
    private val pendingRecovery = mutableMapOf<String, OfflineCountryDownload>()
    private val unpersistedDownloadIds = mutableSetOf<String>()

    // After a refused retry, another area's write can drop the old selection from pending.json.
    // Remember it for cleanup only, never for reuse. After a restart the staging sweep handles it.
    private val stagingBeforeRetry = mutableMapOf<String, List<OfflineCountryFile>>()
    private val work = OfflineCountryWorkSubmissions(
        scheduler = scheduler,
        mutationMutex = mutationMutex,
        downloads = { stateFlow.value.downloads },
        failConnectionLocked = { countryId, attemptId ->
            failAttemptLocked(countryId, attemptId, OfflineDownloadFailure.CONNECTION, null, null)
        }
    )
    private var hadUnreadableHoldings: Boolean = false
    private var recoveredFromUnreadable: Boolean = false

    override val state: StateFlow<OfflineCountriesState> = stateFlow.asStateFlow()

    private val executorCallbacks: OfflineCountryDownloadExecutor.Callbacks = RepositoryExecutorCallbacks(
        stateFlow = stateFlow,
        mutationMutex = mutationMutex,
        reconciler = reconciler,
        unpersistedDownloadIds = unpersistedDownloadIds,
        updateDownloadForAttempt = ::updateDownloadForAttempt,
        failAttemptLocked = ::failAttemptLocked,
        finishAttempt = ::finishAttempt,
        bringGainedFiles = ::bringGainedFiles
    )
    private val idleDownloads = OfflineCountryIdleDownloads(stateFlow, tileNetworkPolicy)

    init {
        applicationScope.launch { idleDownloads.watch { executor.pauseWithoutRun(it, executorCallbacks) } }
    }

    private fun updateDownloadForAttempt(
        countryId: String,
        attemptId: Long,
        transform: (OfflineCountryDownload) -> OfflineCountryDownload
    ): Boolean = stateFlow.updateAttempt(countryId, attemptId, transform)

    /**
     * Marks [attemptId] failed, writing the failure to `pending.json` before showing it so a
     * relaunch, or WorkManager re-running the request after the process was reclaimed, keeps it
     * failed with its partial files instead of transferring again. Callers hold [mutationMutex].
     */
    private suspend fun failAttemptLocked(
        countryId: String,
        attemptId: Long,
        failure: OfflineDownloadFailure,
        writtenBytes: Long?,
        stagedRoles: Set<OfflineFileRole>?
    ): Boolean {
        val current = stateFlow.value
        val existing = current.downloads[countryId]
        if (existing == null || existing.attemptId != attemptId) return false
        val failed = existing.withPhaseSnapshot(OfflineDownloadPhase.FAILED, failure, writtenBytes, stagedRoles)
        persistLocked(current.downloads + (countryId to failed), countryId)
        return updateDownloadForAttempt(countryId, attemptId) { live ->
            live.withPhaseSnapshot(OfflineDownloadPhase.FAILED, failure, writtenBytes, stagedRoles)
        }
    }

    /** Writes [downloads] to `pending.json`, [countryId]'s among them also if it was in memory only. */
    private suspend fun persistLocked(downloads: Map<String, OfflineCountryDownload>, countryId: String): Boolean {
        val isPersisted = reconciler.persistPending(downloads.persistedEntries(unpersistedDownloadIds, countryId))
        if (isPersisted) unpersistedDownloadIds.remove(countryId)
        return isPersisted
    }

    override suspend fun start() = taps.carryOut {
        prepare(rereadUnreadable = true)
        if (stateFlow.value.holdings != OfflineHoldingsState.READY) return@carryOut
        work.confirmRecovered()
        finishPendingReadyDownloads()
        bringGainedFiles()
    }

    /** Carried out whatever becomes of the caller: nobody else would finish a row that shows it is checked. */
    private suspend fun finishPendingReadyDownloads() = taps.carryOut {
        val readyIds = prepareMutex.withLock {
            recoveredFromUnreadable = false
            pendingRecovery.keys.toList()
        }
        for (readyId in readyIds) finishRecovered(readyId)
    }

    /**
     * Hands a worker's [download], all staged now, to [finishRecovered], the one place that checks a
     * staged attempt. A worker that is stopped then leaves a check that ends without it.
     */
    private suspend fun finishAttempt(
        countryId: String,
        download: OfflineCountryDownload
    ): OfflineDownloadExecutionResult = taps.carryOut {
        prepareMutex.withLock {
            if (stateFlow.markFinishing(countryId, download)) pendingRecovery[countryId] = download
        }
        finishRecovered(countryId).result
    }

    /**
     * Startup, the worker that staged an attempt and one that runs for it later can all arrive here.
     * Only the first takes it.
     */
    private suspend fun finishRecovered(countryId: String): OfflineDownloadExecutionStep = taps.carryOut {
        val download = prepareMutex.withLock { pendingRecovery.remove(countryId) }
        val current = stateFlow.value
        if (download == null ||
            countryId !in current.recovering ||
            current.downloads[countryId]?.attemptId != download.attemptId
        ) {
            return@carryOut OfflineDownloadExecutionStep(OfflineDownloadExecutionResult.CANCELLED)
        }
        try {
            val result = executor.verifyAndInstall(countryId, download, executorCallbacks)
            OfflineDownloadExecutionStep(result, download.attemptId)
        } finally {
            stateFlow.endFinishing(countryId, download)
        }
    }

    override suspend fun refreshCatalog() {
        if (readCatalog()) bringGainedFiles()
    }

    /** Reads the server's list of countries. Returns whether it could be read. */
    private suspend fun readCatalog(): Boolean {
        prepare(rereadUnreadable = true)
        if (stateFlow.value.holdings == OfflineHoldingsState.UNREADABLE) return false
        val shouldFinishPending = prepareMutex.withLock {
            val recovered = recoveredFromUnreadable
            recoveredFromUnreadable = false
            recovered
        }
        if (shouldFinishPending) {
            finishPendingReadyDownloads()
        }
        work.confirmRecovered()
        return list.read()
    }

    override suspend fun downloadCountry(countryId: String) {
        val tap = taps.next()
        startAndEnqueue {
            val current = stateFlow.value
            val ready = current.isAvailable && current.holdings == OfflineHoldingsState.READY
            val country = if (ready && current.isSettled(countryId)) {
                current.offered.firstOrNull { it.id == countryId } ?: current.installed[countryId]?.country
            } else {
                null
            }
            val files = country?.let { current.filesToFetch(it) }.orEmpty()
            if (country != null && files.isNotEmpty()) {
                startDownloadLocked(tap, country = country, roles = files.map { it.role })
            } else {
                null
            }
        }
    }

    /**
     * The row shows the retry before the list is read, so a second tap, from either screen, finds
     * nothing to try again. However the retry ends, it is not left showing one that is over.
     */
    override suspend fun retryDownload(countryId: String) {
        val tap = taps.next()
        taps.carryOut {
            ensurePrepared()
            if (stateFlow.markStarting(countryId, tap)) {
                try {
                    val isListRead = readCatalogFor(countryId, tap)
                    if (isListRead) bringGainedFiles()
                    startAndEnqueue {
                        stateFlow.value.downloads[countryId]
                            ?.takeIf { it.attemptId == tap }
                            ?.let { retryLocked(it, isListRead) }
                    }
                } finally {
                    updateDownloadForAttempt(countryId, tap) { live ->
                        val isOver = live.phase == OfflineDownloadPhase.STARTING
                        if (isOver) live.copy(phase = OfflineDownloadPhase.FAILED) else live
                    }
                }
            }
        }
    }

    /** Reads the list for [tap]'s download, and gives it up once that is canceled, so no other waits for it. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun readCatalogFor(countryId: String, tap: Long): Boolean = stateFlow
        .map { it.downloads[countryId]?.attemptId == tap }
        .distinctUntilChanged()
        .mapLatest { isWanted -> isWanted && readCatalog() }
        .first()

    override suspend fun repairCountry(countryId: String) {
        val tap = taps.next()
        startAndEnqueue {
            val current = stateFlow.value
            val ready = current.isAvailable &&
                current.holdings == OfflineHoldingsState.READY &&
                current.isSettled(countryId)
            val record = if (ready) current.installed[countryId] else null
            val targetCountry = record?.let { current.offeredBuild(it) ?: it.country }
            val files = targetCountry?.let { current.filesToFetch(it) }.orEmpty()
            if (targetCountry != null && files.isNotEmpty()) {
                startDownloadLocked(tap, country = targetCountry, roles = files.map { it.role })
            } else {
                null
            }
        }
    }

    override suspend fun cancelDownload(countryId: String): OfflineRemovalOutcome =
        remove(taps.nextStop(countryId)) { current ->
            // Even with no download in view, a list on disk may still name one, and canceling clears it.
            current.removalOf(OfflineRemovalKind.CANCEL_DOWNLOAD, countryId)
                ?: OfflineRemoval(OfflineRemovalKind.CANCEL_DOWNLOAD, countryId)
        }

    override suspend fun deleteCountry(countryId: String): OfflineRemovalOutcome =
        remove(taps.nextStop(countryId)) { current ->
            current.removalOf(OfflineRemovalKind.DELETE_COUNTRY, countryId)
        }

    override suspend fun trimCountry(countryId: String): OfflineRemovalOutcome = remove(taps.next()) { current ->
        current.removalOf(OfflineRemovalKind.REMOVE_EXTRAS, countryId)
    }

    override suspend fun retryRemoval(removal: OfflineRemoval): OfflineRemovalOutcome {
        val isStop = removal.kind != OfflineRemovalKind.REMOVE_EXTRAS
        val tap = if (isStop) taps.nextStop(removal.countryId) else taps.next()
        return remove(tap) { current -> current.retryOf(removal) }
    }

    /**
     * Runs the removal [pick] finds in the state, under [mutationMutex], so it is decided and done
     * against one state: a download landing or a switch changing meanwhile waits for it. A Try Again
     * tapped after [tap] is left to go on.
     *
     * Each removal changes one list on disk first, the index or the list of downloads under way,
     * and only then deletes files. That write is the whole decision: refused (a full disk, or a list
     * that cannot be read), nothing changes and the outcome is [OfflineRemovalOutcome.Failed].
     * Once it is written, files are deleted, and the archives they back were closed just before
     * (see [OfflineCountryReconciler]). A file left behind then (the process ending, say) is named
     * by no list, and the next start's sweep deletes it.
     */
    private suspend fun remove(tap: Long, pick: (OfflineCountriesState) -> OfflineRemoval?): OfflineRemovalOutcome =
        taps.carryOut {
            ensurePrepared()
            mutationMutex.withLock {
                withContext(NonCancellable) {
                    val current = stateFlow.value
                    val removal = if (current.holdings == OfflineHoldingsState.READY) pick(current) else null
                    val isRetried = removal != null && current.isRetriedAfter(tap, removal.countryId)
                    val left = when (removal?.kind) {
                        null -> return@withContext OfflineRemovalOutcome.NothingToRemove

                        OfflineRemovalKind.CANCEL_DOWNLOAD ->
                            removal.takeUnless { isRetried || cancelDownloadLocked(removal.countryId) }

                        OfflineRemovalKind.DELETE_COUNTRY -> {
                            // A later retry of an addition or repair still needs this build, even on disk
                            // while it reads the list. Only a different build can stand on its own.
                            if (isRetried && removal.download?.build == removal.installed?.build) {
                                return@withContext OfflineRemovalOutcome.NothingToRemove
                            }
                            deleteCountryLocked(removal, stopsDownload = !isRetried)
                        }

                        OfflineRemovalKind.REMOVE_EXTRAS -> removal.takeUnless { trimCountryLocked(removal) }
                    }
                    if (left == null) OfflineRemovalOutcome.Removed else OfflineRemovalOutcome.Failed(left)
                }
            }
        }

    /**
     * Stops any download for the area first: landing later, it would put back an area with no files.
     * Returns what is left to do, or `null` once the area is deleted. When the download was stopped
     * but the index was refused, only the area is left: a Try Again must not stop a download the
     * hiker starts again after that.
     */
    private suspend fun deleteCountryLocked(removal: OfflineRemoval, stopsDownload: Boolean): OfflineRemoval? {
        val countryId = removal.countryId
        val existing = stateFlow.value.installed[countryId]
        return when {
            existing == null -> null

            stopsDownload && !cancelDownloadLocked(countryId) -> removal

            else -> {
                val outcome = reconciler.deleteInstalledCountry(
                    countryId = countryId,
                    currentInstalled = stateFlow.value.installed,
                    removedFiles = existing.files
                )
                outcome?.let { (installed, unopenable) ->
                    stateFlow.update { latest -> latest.copy(installed = installed, unopenable = unopenable) }
                }
                if (outcome == null) removal.copy(download = null) else null
            }
        }
    }

    private suspend fun trimCountryLocked(removal: OfflineRemoval): Boolean {
        val current = stateFlow.value
        val record = current.installed[removal.countryId]
        val roles = removal.installed?.roles.orEmpty()
        val removedFiles = record?.files.orEmpty().filter { it.role in roles }
        if (record == null || removedFiles.isEmpty()) return true
        val stripped = record.copy(
            hasDetail = if (removedFiles.any { it.role.isDetail }) false else record.hasDetail,
            hasElevation = if (removedFiles.any { it.role.isElevation }) false else record.hasElevation
        )
        val outcome = reconciler.trimInstalledCountry(
            countryId = removal.countryId,
            strippedRecord = stripped,
            currentInstalled = current.installed,
            removedFiles = removedFiles
        )
        outcome?.let { (installed, unopenable) ->
            stateFlow.update { latest -> latest.copy(installed = installed, unopenable = unopenable) }
        }
        return outcome != null
    }

    override suspend fun setIncludesDetail(enabled: Boolean): Boolean = saveDownloadOption(
        enabled = enabled,
        current = { it.includesDetail },
        write = userSettingsRepository::setOfflineCountriesExtraDetail,
        apply = { state, value -> state.copy(includesDetail = value) }
    )

    override suspend fun setIncludesElevation(enabled: Boolean): Boolean = saveDownloadOption(
        enabled = enabled,
        current = { it.includesElevation },
        write = userSettingsRepository::setOfflineCountriesElevationData,
        apply = { state, value -> state.copy(includesElevation = value) }
    )

    /**
     * The switch, the sizes shown and the next download all read one value from [state], and it
     * changes only once the settings store has it: a refused write leaves all three on the last
     * saved choice. Holding [mutationMutex] keeps a download or repair from being planned while the
     * write is under way, and keeps two quick writes from landing in [state] out of order.
     */
    private suspend fun saveDownloadOption(
        enabled: Boolean,
        current: (OfflineCountriesState) -> Boolean,
        write: suspend (Boolean) -> Unit,
        apply: (OfflineCountriesState, Boolean) -> OfflineCountriesState
    ): Boolean {
        ensurePrepared()
        return mutationMutex.withLock {
            withContext(NonCancellable) {
                if (current(stateFlow.value) == enabled) return@withContext true
                val stored = try {
                    write(enabled)
                    true
                } catch (_: IOException) {
                    false
                }
                if (stored) {
                    stateFlow.update { apply(it, enabled) }
                }
                stored
            }
        }
    }

    override suspend fun extendCountry(countryId: String) {
        val tap = taps.next()
        startAndEnqueue {
            val current = stateFlow.value
            val ready = current.isAvailable && current.holdings == OfflineHoldingsState.READY
            val record = if (ready) current.installed[countryId] else null
            val listed = record?.let { current.offeredBuild(it) }
            val offer = if (listed != null) current.addition(countryId) else null
            if (listed != null && offer != null) {
                startDownloadLocked(tap, country = listed, roles = offer.files.map { it.role })
            } else {
                null
            }
        }
    }

    override suspend fun runScheduledDownloadStep(
        countryId: String,
        waitedForTryAt: Long?
    ): OfflineDownloadExecutionStep {
        prepare(rereadUnreadable = true)
        if (stateFlow.value.holdings != OfflineHoldingsState.READY) {
            return OfflineDownloadExecutionStep(OfflineDownloadExecutionResult.RETRY_LATER, attemptId = null)
        }
        // A worker running for the country is its WorkManager chain, alive.
        work.confirmRunning(countryId)
        return if (countryId in stateFlow.value.recovering) {
            finishRecovered(countryId)
        } else {
            idleDownloads.whileRunning(countryId) {
                executor.executeStep(countryId, executorCallbacks, waitedForTryAt)
            }
        }
    }

    override suspend fun continueScheduledDownload(
        countryId: String,
        attemptId: Long?,
        enqueue: suspend () -> OfflineDownloadEnqueueResult
    ): OfflineDownloadEnqueueResult? = attemptId?.let { work.submit(countryId, it, enqueue) }

    override suspend fun ensurePrepared() = prepare(rereadUnreadable = false)

    /**
     * Reads both lists from disk once they have been read. Where either could not be read, only
     * [start], [refreshCatalog] and a scheduled download read them again: the map's square sources
     * call [ensurePrepared] on every lookup, and a failed read repeated there would put disk I/O
     * and the prepare lock on every elevation, place and routing request until the hiker taps
     * Try Again.
     */
    private suspend fun prepare(rereadUnreadable: Boolean) {
        if (stateFlow.value.hasReadHoldings(rereadUnreadable)) return
        prepareMutex.withLock {
            if (stateFlow.value.hasReadHoldings(rereadUnreadable)) return
            val settings = runCatching { userSettingsRepository.userSettings.first() }.getOrDefault(UserSettings())
            val snapshot = reconciler.loadInitialSnapshot(server, scheduler, tileNetworkPolicy)
            mutationMutex.withLock {
                unpersistedDownloadIds.clear()
                work.resetUnconfirmedLocked()
                if (snapshot.holdings == OfflineHoldingsState.UNREADABLE) {
                    stateFlow.update { current ->
                        current.copy(
                            isAvailable = false,
                            isPrepared = false,
                            holdings = OfflineHoldingsState.UNREADABLE,
                            includesDetail = settings.offlineCountriesExtraDetail,
                            includesElevation = settings.offlineCountriesElevationData
                        )
                    }
                    pendingRecovery.clear()
                    hadUnreadableHoldings = true
                    recoveredFromUnreadable = false
                } else {
                    val recoveredWithIds = snapshot.recoveredDownloads.mapValues { (_, download) ->
                        download.copy(attemptId = taps.next())
                    }
                    work.resetUnconfirmedLocked(
                        snapshot.unconfirmedWorkIds.mapNotNull { countryId ->
                            recoveredWithIds[countryId]?.let { countryId to it.attemptId }
                        }.toMap()
                    )
                    stateFlow.update { current ->
                        current.copy(
                            isAvailable = true,
                            isPrepared = true,
                            holdings = OfflineHoldingsState.READY,
                            offered = if (current.offered.isEmpty()) snapshot.cachedOffered else current.offered,
                            installed = snapshot.installed,
                            downloads = recoveredWithIds,
                            recovering = snapshot.readyToFinishIds.toSet(),
                            unopenable = snapshot.unopenable,
                            includesDetail = settings.offlineCountriesExtraDetail,
                            includesElevation = settings.offlineCountriesElevationData
                        )
                    }
                    snapshot.readyToFinishIds.associateWithTo(pendingRecovery, recoveredWithIds::getValue)
                    if (hadUnreadableHoldings) {
                        recoveredFromUnreadable = true
                        hadUnreadableHoldings = false
                    }
                }
            }
        }
    }

    /**
     * Starts what the list newly names of the areas at rest. Each is looked at again in its turn: it may
     * have been deleted meanwhile, or a download of it canceled.
     */
    private suspend fun bringGainedFiles() {
        for ((candidate, _) in reconciler.findGainedMandatoryDownloads(stateFlow.value)) {
            startAndEnqueue {
                reconciler.findGainedMandatoryDownloads(stateFlow.value)
                    .firstOrNull { (listed, _) -> listed.id == candidate.id }
                    ?.takeUnless { taps.isStoppedAfter(list.askedAt, candidate.id) }
                    ?.let { (listed, gained) ->
                        startDownloadLocked(taps.next(), listed, gained.map { it.role }, isAsked = false)
                    }
            }
        }
    }

    /**
     * Starts [failed] again by the server's list. Unread ([isListRead] is `false`), it cannot say whether
     * the server still has that build, so the download fails again, except where the device saves data or
     * power: the row then says so, as it does for a first download.
     */
    private suspend fun retryLocked(failed: OfflineCountryDownload, isListRead: Boolean): OfflineCountryDownload? {
        val current = stateFlow.value
        val countryId = failed.country.id
        val latestOffered = current.offered.firstOrNull { it.id == countryId }
        return when {
            !isListRead && !tileNetworkPolicy.decide(TileNetworkPurpose.SPECULATIVE).isSavingDataOrPower() -> {
                failAttemptLocked(countryId, failed.attemptId, OfflineDownloadFailure.CONNECTION, null, null)
                null
            }

            latestOffered != null && latestOffered.build > failed.country.build ->
                retryAgainstNewerBuildLocked(current, countryId, failed, latestOffered)

            else -> {
                val listed = latestOffered?.takeIf { it.build == failed.country.build } ?: failed.country
                retrySameBuildLocked(current, failed, listed)
            }
        }
    }

    private suspend fun retryAgainstNewerBuildLocked(
        current: OfflineCountriesState,
        countryId: String,
        failed: OfflineCountryDownload,
        latestOffered: OfflineCountry
    ): OfflineCountryDownload? {
        val wasSameInstalledBuild = current.installed[countryId]?.country?.build == failed.country.build
        if (!cancelDownloadLocked(countryId) || wasSameInstalledBuild) return null
        val freshFiles = stateFlow.value.filesToFetch(latestOffered)
        return if (freshFiles.isNotEmpty()) {
            startDownloadLocked(failed.attemptId, latestOffered, freshFiles.map { it.role }) ?: run {
                // Refused, it takes the place of the failure just removed from disk, so a restart still shows one.
                persistLocked(stateFlow.value.downloads, countryId)
                null
            }
        } else {
            null
        }
    }

    private suspend fun retrySameBuildLocked(
        current: OfflineCountriesState,
        failed: OfflineCountryDownload,
        listed: OfflineCountry
    ): OfflineCountryDownload? {
        val countryId = listed.id
        val retryFiles = current.filesToRetry(failed.copy(country = current.withHeldFiles(listed)))
        if (retryFiles.isEmpty()) {
            cancelDownloadLocked(countryId)
            return null
        }
        val persistedFiles = reconciler.pendingFilesFor(countryId)
        val previousFiles = (persistedFiles + failed.files).distinctBy { it.fileName }
        val retryNames = retryFiles.map { it.fileName }.toSet()
        val staging = (previousFiles + stagingBeforeRetry[countryId].orEmpty()).distinctBy { it.fileName }
        val droppedFiles = staging.filterNot { it.fileName in retryNames }
        // A sibling can persist a refused retry's smaller selection while the dropped bytes remain.
        // The catalog alone cannot tell us which version was staged for a newly selected file.
        val (reusable, incompatible) = retryFiles.partition { file -> previousFiles.any { it.sameArchiveAs(file) } }
        if (droppedFiles.isNotEmpty() || incompatible.isNotEmpty()) work.cancel(countryId)
        // The staging paths are shared across same-day rebuilds. Clear incompatible bytes before
        // pending.json can name the new digest, even if the process dies between those operations.
        val started = if (incompatible.isNotEmpty() && !reconciler.deleteStagedFiles(incompatible)) {
            failAttemptLocked(countryId, failed.attemptId, OfflineDownloadFailure.SPACE, null, null)
            null
        } else {
            startDownloadLocked(
                attemptId = failed.attemptId,
                country = listed,
                roles = retryFiles.map { it.role },
                existingStaged = failed.stagedRoles.intersect(reusable.map { it.role }.toSet()),
                existingWrittenBytes = reconciler.measureStagedBytes(reusable)
            )
        }
        if (started != null) {
            stagingBeforeRetry.remove(countryId)
            if (droppedFiles.isNotEmpty()) reconciler.deleteStagedFiles(droppedFiles)
        } else if (droppedFiles.isNotEmpty() && countryId !in unpersistedDownloadIds) {
            stagingBeforeRetry[countryId] = staging
        }
        return started
    }

    /**
     * Starts a download that carries the number of the tap that asked for it, [attemptId]. A refusal is
     * shown as its failure, except where the hiker did not ask for it ([isAsked]): the area still works,
     * so its row goes on saying that it is down, and the next read of the list tries again.
     */
    private suspend fun startDownloadLocked(
        attemptId: Long,
        country: OfflineCountry,
        roles: List<OfflineFileRole>,
        existingStaged: Set<OfflineFileRole> = emptySet(),
        existingWrittenBytes: Long = 0L,
        isAsked: Boolean = true
    ): OfflineCountryDownload? {
        val baseDownload = stateFlow.value.newDownload(country, roles, attemptId, existingStaged, existingWrittenBytes)
        val wasPersisted = country.id in stateFlow.value.downloads && country.id !in unpersistedDownloadIds
        val decision = tileNetworkPolicy.decide(TileNetworkPurpose.SPECULATIVE)
        val preflightFailure = checkPreflightFailure(country.id, baseDownload, decision)
        if (preflightFailure != null) {
            if (isAsked) showRefusalLocked(baseDownload, preflightFailure, wasPersisted)
            return null
        }
        val initialPhase = if (decision is TileNetworkDecision.Allowed) {
            OfflineDownloadPhase.DOWNLOADING
        } else {
            OfflineDownloadPhase.WAITING_FOR_WIFI
        }
        val nextDownload = baseDownload.copy(phase = initialPhase, failure = null)
        return if (persistLocked(stateFlow.value.downloads + (country.id to nextDownload), country.id)) {
            stateFlow.update { current ->
                current.copy(downloads = current.downloads + (country.id to nextDownload))
            }
            nextDownload
        } else {
            if (isAsked) showRefusalLocked(baseDownload, OfflineDownloadFailure.SPACE, wasPersisted)
            null
        }
    }

    private fun showRefusalLocked(
        refused: OfflineCountryDownload,
        failure: OfflineDownloadFailure,
        wasPersisted: Boolean
    ) {
        if (!wasPersisted) unpersistedDownloadIds.add(refused.country.id)
        stateFlow.recordFailure(refused.country.id, refused, failure)
    }

    private suspend fun startAndEnqueue(start: suspend () -> OfflineCountryDownload?) = taps.carryOut {
        ensurePrepared()
        val started = mutationMutex.withLock { withContext(NonCancellable) { start() } }
        if (started != null) work.enqueue(started.country.id, started.attemptId)
    }

    private suspend fun checkPreflightFailure(
        countryId: String,
        baseDownload: OfflineCountryDownload,
        decision: TileNetworkDecision
    ): OfflineDownloadFailure? {
        if (decision is TileNetworkDecision.Denied && isConservingReason(decision.reason)) {
            return OfflineDownloadFailure.CONSERVING
        }
        val owedElsewhere = stateFlow.value.downloads
            .filterKeys { it != countryId }
            .values
            .sumOf { it.owedBytes }
        val hasRoom = reconciler.hasRoomToStart(baseDownload.remainingBytes + owedElsewhere)
        return if (hasRoom) null else OfflineDownloadFailure.SPACE
    }

    private suspend fun cancelDownloadLocked(countryId: String): Boolean {
        val existing = stateFlow.value.downloads[countryId]
        val persistedFiles = reconciler.pendingFilesFor(countryId)
        val wasRecovering = countryId in stateFlow.value.recovering
        val needsWrite = persistedFiles.isNotEmpty() ||
            wasRecovering ||
            (existing != null && countryId !in unpersistedDownloadIds)
        if (needsWrite) {
            val remaining = (stateFlow.value.downloads - countryId).persistedEntries(unpersistedDownloadIds)
            if (!reconciler.persistPending(remaining)) return false
        }
        unpersistedDownloadIds.remove(countryId)
        // A continuation waiting behind cancel can run as soon as the submission
        // lock is released. Retire this attempt first so it cannot enqueue again.
        stateFlow.update { current ->
            current.copy(downloads = current.downloads - countryId, recovering = current.recovering - countryId)
        }
        if (needsWrite) {
            work.cancel(countryId)
            val staging = stagingBeforeRetry.remove(countryId).orEmpty()
            val files = (existing?.files.orEmpty() + persistedFiles + staging).distinctBy { it.fileName }
            if (files.isNotEmpty()) reconciler.deleteStagedFiles(files)
        }
        return true
    }
}

/** The failed download of [countryId] that Try Again may start again, if there is one. */
private fun OfflineCountriesState.retryable(countryId: String): OfflineCountryDownload? = downloads[countryId]?.takeIf {
    isAvailable &&
        holdings == OfflineHoldingsState.READY &&
        countryId !in recovering &&
        it.phase == OfflineDownloadPhase.FAILED
}

/**
 * Shows [countryId]'s failed download as starting again for [tap]. Returns `false` when there is none
 * to start: of two taps at once, only one gets it.
 */
private fun MutableStateFlow<OfflineCountriesState>.markStarting(countryId: String, tap: Long): Boolean {
    val before = getAndUpdate { current ->
        val starting = current.retryable(countryId)?.copy(phase = OfflineDownloadPhase.STARTING, attemptId = tap)
        if (starting == null) current else current.copy(downloads = current.downloads + (countryId to starting))
    }
    return before.retryable(countryId) != null
}

/**
 * Marks [download] as being finished from its staged files. Returns `false` where it is no longer the
 * live one of [countryId], or is being finished already.
 */
private fun MutableStateFlow<OfflineCountriesState>.markFinishing(
    countryId: String,
    download: OfflineCountryDownload
): Boolean {
    fun OfflineCountriesState.canFinish() =
        countryId !in recovering && downloads[countryId]?.attemptId == download.attemptId

    return getAndUpdate { if (it.canFinish()) it.copy(recovering = it.recovering + countryId) else it }.canFinish()
}

/** Changes [countryId]'s download only while [attemptId] is its live attempt, and says whether it was. */
private fun MutableStateFlow<OfflineCountriesState>.updateAttempt(
    countryId: String,
    attemptId: Long,
    transform: (OfflineCountryDownload) -> OfflineCountryDownload
): Boolean {
    var matched = false
    update { current ->
        val existing = current.downloads[countryId]
        if (existing == null || existing.attemptId != attemptId) {
            matched = false
            current
        } else {
            matched = true
            current.copy(downloads = current.downloads + (countryId to transform(existing)))
        }
    }
    return matched
}

/** Undoes [markFinishing], unless another attempt took [download]'s place meanwhile. */
private fun MutableStateFlow<OfflineCountriesState>.endFinishing(countryId: String, download: OfflineCountryDownload) =
    update {
        val isLive = it.downloads[countryId]?.attemptId == download.attemptId
        if (isLive) it.copy(recovering = it.recovering - countryId) else it
    }

private fun MutableStateFlow<OfflineCountriesState>.recordFailure(
    countryId: String,
    baseDownload: OfflineCountryDownload,
    failure: OfflineDownloadFailure
) {
    update { current ->
        current.copy(
            downloads = current.downloads + (
                countryId to baseDownload.copy(
                    phase = OfflineDownloadPhase.FAILED,
                    failure = failure
                )
                )
        )
    }
}

/** A try planned earlier stays planned in every phase but the one in which it begins. */
private fun OfflineCountryDownload.withPhaseSnapshot(
    phase: OfflineDownloadPhase,
    failure: OfflineDownloadFailure?,
    writtenBytes: Long?,
    stagedRoles: Set<OfflineFileRole>?,
    connectionRetry: OfflineConnectionRetry? = null
): OfflineCountryDownload = copy(
    phase = phase,
    failure = failure,
    writtenBytes = writtenBytes ?: this.writtenBytes,
    stagedRoles = stagedRoles ?: this.stagedRoles,
    inFlightRoles = emptySet(),
    connectionRetry = connectionRetry
        ?: if (phase == OfflineDownloadPhase.DOWNLOADING) this.connectionRetry?.begun() else this.connectionRetry
)

private fun OfflineCountriesState.hasReadHoldings(rereadUnreadable: Boolean): Boolean = when (holdings) {
    OfflineHoldingsState.READY -> isPrepared
    OfflineHoldingsState.UNREADABLE -> !rereadUnreadable
}

private fun isConservingReason(reason: TileNetworkDenialReason): Boolean =
    reason == TileNetworkDenialReason.LOW_POWER_MODE || reason == TileNetworkDenialReason.THERMAL

private fun TileNetworkDecision.isSavingDataOrPower(): Boolean = this is TileNetworkDecision.Denied &&
    (reason == TileNetworkDenialReason.LOW_DATA_MODE || isConservingReason(reason))

private fun Map<String, OfflineCountryDownload>.persistedEntries(
    unpersistedIds: Set<String>,
    includingCountryId: String? = null
): Collection<OfflineCountryDownload> = filterKeys { it == includingCountryId || it !in unpersistedIds }.values

private class RepositoryExecutorCallbacks(
    private val stateFlow: MutableStateFlow<OfflineCountriesState>,
    private val mutationMutex: Mutex,
    private val reconciler: OfflineCountryReconciler,
    private val unpersistedDownloadIds: MutableSet<String>,
    private val updateDownloadForAttempt: (
        String,
        Long,
        (OfflineCountryDownload) -> OfflineCountryDownload
    ) -> Boolean,
    private val failAttemptLocked: suspend (
        String,
        Long,
        OfflineDownloadFailure,
        Long?,
        Set<OfflineFileRole>?
    ) -> Boolean,
    private val finishAttempt: suspend (String, OfflineCountryDownload) -> OfflineDownloadExecutionResult,
    private val bringGainedFiles: suspend () -> Unit
) : OfflineCountryDownloadExecutor.Callbacks {
    override fun currentDownload(countryId: String): OfflineCountryDownload? = stateFlow.value.downloads[countryId]

    override fun updateDownload(
        countryId: String,
        attemptId: Long,
        transform: (OfflineCountryDownload) -> OfflineCountryDownload
    ) {
        updateDownloadForAttempt(countryId, attemptId, transform)
    }

    override suspend fun failDownload(
        countryId: String,
        attemptId: Long,
        failure: OfflineDownloadFailure,
        writtenBytes: Long?,
        stagedRoles: Set<OfflineFileRole>?
    ): Boolean = mutationMutex.withLock {
        withContext(NonCancellable) {
            failAttemptLocked(countryId, attemptId, failure, writtenBytes, stagedRoles)
        }
    }

    override suspend fun commitPendingPhase(
        countryId: String,
        attemptId: Long,
        targetPhase: OfflineDownloadPhase,
        writtenBytes: Long?,
        stagedRoles: Set<OfflineFileRole>?,
        connectionRetry: OfflineConnectionRetry?
    ): OfflineCountryDownloadExecutor.PendingTransitionResult = mutationMutex.withLock {
        withContext(NonCancellable) {
            val current = stateFlow.value
            val existing = current.downloads[countryId]
            if (existing == null || existing.attemptId != attemptId) {
                return@withContext OfflineCountryDownloadExecutor.PendingTransitionResult.Cancelled
            }
            val nextDownload = existing
                .withPhaseSnapshot(targetPhase, failure = null, writtenBytes, stagedRoles, connectionRetry)
            if (existing.toPending() != nextDownload.toPending()) {
                val pending = (current.downloads + (countryId to nextDownload))
                    .persistedEntries(unpersistedDownloadIds, countryId)
                if (!reconciler.persistPending(pending)) {
                    updateDownloadForAttempt(countryId, attemptId) { live ->
                        live.withPhaseSnapshot(
                            phase = OfflineDownloadPhase.FAILED,
                            failure = OfflineDownloadFailure.SPACE,
                            writtenBytes = writtenBytes,
                            stagedRoles = stagedRoles
                        )
                    }
                    return@withContext OfflineCountryDownloadExecutor.PendingTransitionResult.FailedPersistence
                }
                unpersistedDownloadIds.remove(countryId)
            }
            var committed = nextDownload
            updateDownloadForAttempt(countryId, attemptId) { live ->
                live.withPhaseSnapshot(targetPhase, failure = null, writtenBytes, stagedRoles, connectionRetry)
                    .also { committed = it }
            }
            OfflineCountryDownloadExecutor.PendingTransitionResult.Committed(committed)
        }
    }

    override suspend fun finishStaged(
        countryId: String,
        download: OfflineCountryDownload
    ): OfflineDownloadExecutionResult = finishAttempt(countryId, download)

    override suspend fun failVerification(
        countryId: String,
        download: OfflineCountryDownload,
        rejectedFiles: List<OfflineCountryFile>,
        failure: OfflineDownloadFailure
    ): OfflineDownloadExecutionResult = mutationMutex.withLock {
        withContext(NonCancellable) {
            if (!isCurrentAttempt(countryId, download)) {
                OfflineDownloadExecutionResult.CANCELLED
            } else {
                rejectFilesLocked(countryId, download, rejectedFiles, failure)
            }
        }
    }

    private suspend fun rejectFilesLocked(
        countryId: String,
        download: OfflineCountryDownload,
        rejectedFiles: List<OfflineCountryFile>,
        failure: OfflineDownloadFailure
    ): OfflineDownloadExecutionResult {
        reconciler.deleteStagedFiles(rejectedFiles)
        val existing = stateFlow.value.downloads.getValue(countryId)
        val remainingStaged = existing.stagedRoles - rejectedFiles.map { it.role }.toSet()
        val remainingWritten = existing.files.filter { it.role in remainingStaged }.sumOf { it.byteCount }
        failAttemptLocked(countryId, download.attemptId, failure, remainingWritten, remainingStaged)
        return OfflineDownloadExecutionResult.FAILED
    }

    override suspend fun installAndCommit(
        countryId: String,
        download: OfflineCountryDownload,
        files: List<OfflineCountryFile>,
        installedAtEpochMillis: Long
    ): OfflineDownloadExecutionResult {
        val result = mutationMutex.withLock {
            withContext(NonCancellable) {
                if (!isCurrentAttempt(countryId, download)) {
                    OfflineDownloadExecutionResult.CANCELLED
                } else {
                    commitVerifiedCountryLocked(countryId, download, files, installedAtEpochMillis)
                }
            }
        }
        if (result == OfflineDownloadExecutionResult.COMPLETED) {
            bringGainedFiles()
        }
        return result
    }

    private fun isCurrentAttempt(countryId: String, download: OfflineCountryDownload): Boolean {
        val liveDownload = stateFlow.value.downloads[countryId]
        return liveDownload != null &&
            liveDownload.attemptId == download.attemptId &&
            liveDownload.country.build == download.country.build &&
            liveDownload.roles == download.roles
    }

    private suspend fun commitVerifiedCountryLocked(
        countryId: String,
        download: OfflineCountryDownload,
        files: List<OfflineCountryFile>,
        installedAtEpochMillis: Long
    ): OfflineDownloadExecutionResult {
        val outcome = reconciler.installVerifiedCountry(
            countryId = countryId,
            download = download,
            files = files,
            currentInstalled = stateFlow.value.installed,
            installedAtEpochMillis = installedAtEpochMillis
        )
        return when (outcome) {
            is OfflineCountryReconciler.InstallOutcome.Unopenable ->
                rejectFilesLocked(countryId, download, outcome.files, OfflineDownloadFailure.DAMAGED)

            OfflineCountryReconciler.InstallOutcome.FailedSpace -> {
                failAttemptLocked(countryId, download.attemptId, OfflineDownloadFailure.SPACE, null, null)
                OfflineDownloadExecutionResult.FAILED
            }

            is OfflineCountryReconciler.InstallOutcome.Installed -> {
                unpersistedDownloadIds.remove(countryId)
                stateFlow.update { current ->
                    current.copy(
                        installed = outcome.nextInstalled,
                        downloads = current.downloads - countryId,
                        recovering = current.recovering - countryId,
                        unopenable = outcome.unopenable
                    )
                }
                reconciler.persistPending(stateFlow.value.downloads.persistedEntries(unpersistedDownloadIds))
                OfflineDownloadExecutionResult.COMPLETED
            }
        }
    }
}

private fun OfflineCountryFile.sameArchiveAs(other: OfflineCountryFile): Boolean =
    role == other.role && fileName == other.fileName && byteCount == other.byteCount && sha256 == other.sha256

/** A repair may name a held file missing from this build's catalog. Prefer fresh metadata where listed. */
private fun OfflineCountriesState.withHeldFiles(listed: OfflineCountry): OfflineCountry {
    val held = installed[listed.id]?.takeIf { it.country.build == listed.build } ?: return listed
    return listed.copy(files = (listed.files + held.files).distinctBy { it.role })
}

private fun OfflineCountriesState.newDownload(
    listed: OfflineCountry,
    roles: List<OfflineFileRole>,
    attemptId: Long,
    existingStaged: Set<OfflineFileRole>,
    existingWrittenBytes: Long
): OfflineCountryDownload {
    val country = withHeldFiles(listed)
    val totalBytes = country.files.filter { it.role in roles }.sumOf { it.byteCount }
    return OfflineCountryDownload(
        country = country,
        roles = roles,
        phase = OfflineDownloadPhase.WAITING_FOR_WIFI,
        writtenBytes = existingWrittenBytes.coerceAtMost(totalBytes),
        totalBytes = totalBytes,
        stagedRoles = existingStaged,
        attemptId = attemptId
    )
}
