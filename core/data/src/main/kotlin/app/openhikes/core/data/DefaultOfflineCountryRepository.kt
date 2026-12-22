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
import app.openhikes.core.model.OfflineListPhase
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
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.getAndUpdate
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
    private val store: OfflineCountryStore,
    private val server: OfflineCountryServer,
    private val scheduler: OfflineCountryDownloadScheduler,
    private val tileNetworkPolicy: TileNetworkPolicy,
    private val userSettingsRepository: UserSettingsRepository,
    private val executor: OfflineCountryDownloadExecutor,
    private val reconciler: OfflineCountryReconciler,
    @ApplicationScope private val applicationScope: CoroutineScope,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) : OfflineCountryRepository {
    private val prepareMutex = Mutex()
    private val mutationMutex = Mutex()
    private val refreshMutex = Mutex()
    private val catalogRevisionCounter = AtomicLong(0L)
    private val attemptIdCounter = AtomicLong(0L)
    private val stateFlow = MutableStateFlow(OfflineCountriesState())
    private var pendingReadyToFinishIds: List<String> = emptyList()
    private val unpersistedDownloadIds = mutableSetOf<String>()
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
        bringGainedFiles = ::bringGainedFiles
    )

    private fun updateDownloadForAttempt(
        countryId: String,
        attemptId: Long,
        transform: (OfflineCountryDownload) -> OfflineCountryDownload
    ): Boolean {
        var matched = false
        stateFlow.update { current ->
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
        if (countryId !in unpersistedDownloadIds) {
            val failed = existing.withPhaseSnapshot(OfflineDownloadPhase.FAILED, failure, writtenBytes, stagedRoles)
            reconciler.persistPending(persistedDownloads(current.downloads + (countryId to failed)))
        }
        return updateDownloadForAttempt(countryId, attemptId) { live ->
            live.withPhaseSnapshot(OfflineDownloadPhase.FAILED, failure, writtenBytes, stagedRoles)
        }
    }

    private fun persistedDownloads(
        downloads: Map<String, OfflineCountryDownload>,
        includingCountryId: String? = null
    ): Collection<OfflineCountryDownload> = downloads.persistedEntries(unpersistedDownloadIds, includingCountryId)

    override suspend fun start() {
        prepare(rereadUnreadable = true)
        if (stateFlow.value.holdings != OfflineHoldingsState.READY) return
        work.confirmRecovered()
        finishPendingReadyDownloads()
        bringGainedFiles()
    }

    private suspend fun finishPendingReadyDownloads() {
        val readyIds = prepareMutex.withLock {
            recoveredFromUnreadable = false
            val ids = pendingReadyToFinishIds
            pendingReadyToFinishIds = emptyList()
            ids
        }
        for (readyId in readyIds) {
            val download = stateFlow.value.downloads[readyId]
            try {
                if (download != null) {
                    executor.verifyAndInstall(readyId, download, executorCallbacks)
                }
            } finally {
                stateFlow.update { current ->
                    val live = current.downloads[readyId]
                    if (live == null || download == null || live.attemptId == download.attemptId) {
                        current.copy(recovering = current.recovering - readyId)
                    } else {
                        current
                    }
                }
            }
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
        var loaded = false
        refreshMutex.withLock {
            if (stateFlow.value.holdings == OfflineHoldingsState.UNREADABLE) return@withLock
            stateFlow.update { it.copy(listPhase = OfflineListPhase.LOADING) }
            try {
                val manifest = server.fetchManifest()
                val readable = manifest.readableCountries
                withContext(ioDispatcher) {
                    runCatching { store.writeCachedManifest(manifest) }
                }
                stateFlow.update { current ->
                    current.copy(
                        listPhase = OfflineListPhase.LOADED,
                        catalogRevision = catalogRevisionCounter.incrementAndGet(),
                        offered = readable
                    )
                }
                loaded = true
            } catch (_: IOException) {
                stateFlow.update { current -> current.copy(listPhase = OfflineListPhase.FAILED) }
            } catch (_: IllegalArgumentException) {
                stateFlow.update { current -> current.copy(listPhase = OfflineListPhase.FAILED) }
            }
        }
        return loaded
    }

    override suspend fun downloadCountry(countryId: String) {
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
                startDownloadLocked(country = country, roles = files.map { it.role })
            } else {
                null
            }
        }
    }

    /**
     * The row shows the retry before the list is read, so a second tap, from either screen, finds
     * nothing to try again. However the retry ends, it is not left showing one that is over.
     */
    override suspend fun retryDownload(countryId: String) = carryOut {
        ensurePrepared()
        val attemptId = stateFlow.markStarting(countryId) ?: return@carryOut
        try {
            val listRead = readCatalog()
            // Not this country's: canceled meanwhile, it must not come down after all.
            if (listRead) bringGainedFiles(except = countryId)
            startAndEnqueue {
                stateFlow.value.downloads[countryId]
                    ?.takeIf { it.attemptId == attemptId && it.phase == OfflineDownloadPhase.STARTING }
                    ?.let { retryLocked(it, listRead) }
            }
        } finally {
            updateDownloadForAttempt(countryId, attemptId) { live ->
                val isOver = live.phase == OfflineDownloadPhase.STARTING
                if (isOver) live.copy(phase = OfflineDownloadPhase.FAILED) else live
            }
        }
    }

    override suspend fun repairCountry(countryId: String) {
        startAndEnqueue {
            val current = stateFlow.value
            val ready = current.isAvailable &&
                current.holdings == OfflineHoldingsState.READY &&
                current.isSettled(countryId)
            val record = if (ready) current.installed[countryId] else null
            val targetCountry = record?.let { current.offeredBuild(it) ?: it.country }
            val files = targetCountry?.let { current.filesToFetch(it) }.orEmpty()
            if (targetCountry != null && files.isNotEmpty()) {
                startDownloadLocked(country = targetCountry, roles = files.map { it.role })
            } else {
                null
            }
        }
    }

    override suspend fun cancelDownload(countryId: String): OfflineRemovalOutcome = remove { current ->
        // Even with no download in view, a list on disk may still name one, and canceling clears it.
        current.removalOf(OfflineRemovalKind.CANCEL_DOWNLOAD, countryId)
            ?: OfflineRemoval(OfflineRemovalKind.CANCEL_DOWNLOAD, countryId)
    }

    override suspend fun deleteCountry(countryId: String): OfflineRemovalOutcome = remove { current ->
        current.removalOf(OfflineRemovalKind.DELETE_COUNTRY, countryId)
    }

    override suspend fun trimCountry(countryId: String): OfflineRemovalOutcome = remove { current ->
        current.removalOf(OfflineRemovalKind.REMOVE_EXTRAS, countryId)
    }

    override suspend fun retryRemoval(removal: OfflineRemoval): OfflineRemovalOutcome = remove { current ->
        current.retryOf(removal)
    }

    /**
     * Runs the removal [pick] finds in the state, under [mutationMutex], so it is decided and done
     * against one state: a download landing or a switch changing meanwhile waits for it.
     *
     * Each removal changes one list on disk first, the index or the list of downloads under way,
     * and only then deletes files. That write is the whole decision: refused (a full disk, or a list
     * that cannot be read), nothing changes and the outcome is [OfflineRemovalOutcome.Failed].
     * Once it is written, files are deleted, and the archives they back were closed just before
     * (see [OfflineCountryReconciler]). A file left behind then (the process ending, say) is named
     * by no list, and the next start's sweep deletes it.
     */
    private suspend fun remove(pick: (OfflineCountriesState) -> OfflineRemoval?): OfflineRemovalOutcome {
        ensurePrepared()
        if (stateFlow.value.holdings != OfflineHoldingsState.READY) return OfflineRemovalOutcome.NothingToRemove
        return mutationMutex.withLock {
            withContext(NonCancellable) {
                val removal = pick(stateFlow.value) ?: return@withContext OfflineRemovalOutcome.NothingToRemove
                val left = when (removal.kind) {
                    OfflineRemovalKind.CANCEL_DOWNLOAD -> removal.takeUnless { cancelDownloadLocked(removal.countryId) }
                    OfflineRemovalKind.DELETE_COUNTRY -> deleteCountryLocked(removal)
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
    private suspend fun deleteCountryLocked(removal: OfflineRemoval): OfflineRemoval? {
        val countryId = removal.countryId
        val existing = stateFlow.value.installed[countryId]
        return when {
            existing == null -> null

            !cancelDownloadLocked(countryId) -> removal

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
        startAndEnqueue {
            val current = stateFlow.value
            val ready = current.isAvailable && current.holdings == OfflineHoldingsState.READY
            val record = if (ready) current.installed[countryId] else null
            val listed = record?.let { current.offeredBuild(it) }
            val offer = if (listed != null) current.addition(countryId) else null
            if (listed != null && offer != null) {
                startDownloadLocked(country = listed, roles = offer.files.map { it.role })
            } else {
                null
            }
        }
    }

    override suspend fun runScheduledDownload(countryId: String): OfflineDownloadExecutionResult =
        runScheduledDownloadStep(countryId).result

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
        return executor.executeStep(countryId, executorCallbacks, waitedForTryAt)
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
                    pendingReadyToFinishIds = emptyList()
                    hadUnreadableHoldings = true
                    recoveredFromUnreadable = false
                } else {
                    val recoveredWithIds = snapshot.recoveredDownloads.mapValues { (_, download) ->
                        download.copy(attemptId = attemptIdCounter.incrementAndGet())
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
                    pendingReadyToFinishIds = snapshot.readyToFinishIds
                    if (hadUnreadableHoldings) {
                        recoveredFromUnreadable = true
                        hadUnreadableHoldings = false
                    }
                }
            }
        }
    }

    private suspend fun bringGainedFiles(except: String? = null) {
        val candidates = reconciler.findGainedMandatoryDownloads(stateFlow.value).filter { it.first.id != except }
        for ((listed, gained) in candidates) {
            startAndEnqueue {
                val current = stateFlow.value
                if (current.isSettled(listed.id) && !current.needsRepair(listed.id)) {
                    startDownloadLocked(country = listed, roles = gained.map { it.role })
                } else {
                    null
                }
            }
        }
    }

    /**
     * Starts [failed] again by the server's list. Unread ([listRead] is `false`), it cannot say whether
     * the server still has that build, so the download fails again, except where the network allows no
     * download anyway: that decides what the row says then, as it does for a first download.
     */
    private suspend fun retryLocked(failed: OfflineCountryDownload, listRead: Boolean): OfflineCountryDownload? {
        val current = stateFlow.value
        val countryId = failed.country.id
        val latestOffered = current.offered.firstOrNull { it.id == countryId }
        return when {
            !listRead && tileNetworkPolicy.decide(TileNetworkPurpose.SPECULATIVE).isAllowed -> {
                failAttemptLocked(countryId, failed.attemptId, OfflineDownloadFailure.CONNECTION, null, null)
                null
            }

            latestOffered != null && latestOffered.build > failed.country.build ->
                retryAgainstNewerBuildLocked(current, countryId, failed, latestOffered)

            else -> retrySameBuildLocked(current, countryId, failed)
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
            startDownloadLocked(country = latestOffered, roles = freshFiles.map { it.role })
        } else {
            null
        }
    }

    private suspend fun retrySameBuildLocked(
        current: OfflineCountriesState,
        countryId: String,
        failed: OfflineCountryDownload
    ): OfflineCountryDownload? {
        val retryFiles = current.filesToRetry(failed)
        if (retryFiles.isEmpty()) {
            cancelDownloadLocked(countryId)
            return null
        }
        val persistedFiles = reconciler.pendingFilesFor(countryId)
        val previousFiles = (failed.files + persistedFiles).distinctBy { it.fileName }
        val keptRoles = retryFiles.map { it.role }
        val keptNames = retryFiles.map { it.fileName }.toSet()
        val droppedFiles = previousFiles.filter { it.fileName !in keptNames }
        val keptStaged = failed.stagedRoles.filter { it in keptRoles }.toSet()
        val keptWritten = reconciler.measureStagedBytes(retryFiles)
        if (droppedFiles.isNotEmpty()) {
            work.cancel(countryId)
        }
        val started = startDownloadLocked(
            country = failed.country,
            roles = keptRoles,
            existingStaged = keptStaged,
            existingWrittenBytes = keptWritten
        )
        if (started != null && droppedFiles.isNotEmpty()) {
            reconciler.deleteStagedFiles(droppedFiles)
        }
        return started
    }

    private suspend fun startDownloadLocked(
        country: OfflineCountry,
        roles: List<OfflineFileRole>,
        existingStaged: Set<OfflineFileRole> = emptySet(),
        existingWrittenBytes: Long = 0L
    ): OfflineCountryDownload? {
        val totalBytes = country.files.filter { it.role in roles }.sumOf { it.byteCount }
        val baseDownload = OfflineCountryDownload(
            country = country,
            roles = roles,
            phase = OfflineDownloadPhase.WAITING_FOR_WIFI,
            writtenBytes = existingWrittenBytes.coerceAtMost(totalBytes),
            totalBytes = totalBytes,
            stagedRoles = existingStaged,
            attemptId = attemptIdCounter.incrementAndGet()
        )
        val wasPersisted = country.id in stateFlow.value.downloads && country.id !in unpersistedDownloadIds
        val decision = tileNetworkPolicy.decide(TileNetworkPurpose.SPECULATIVE)
        val preflightFailure = checkPreflightFailure(country.id, baseDownload, decision)
        if (preflightFailure != null) {
            if (!wasPersisted) unpersistedDownloadIds.add(country.id)
            stateFlow.recordFailure(country.id, baseDownload, preflightFailure)
            return null
        }
        val initialPhase = if (decision is TileNetworkDecision.Allowed) {
            OfflineDownloadPhase.DOWNLOADING
        } else {
            OfflineDownloadPhase.WAITING_FOR_WIFI
        }
        val nextDownload = baseDownload.copy(phase = initialPhase, failure = null)
        val nextDownloads = persistedDownloads(stateFlow.value.downloads + (country.id to nextDownload), country.id)
        return if (reconciler.persistPending(nextDownloads)) {
            unpersistedDownloadIds.remove(country.id)
            stateFlow.update { current ->
                current.copy(downloads = current.downloads + (country.id to nextDownload))
            }
            nextDownload
        } else {
            if (!wasPersisted) unpersistedDownloadIds.add(country.id)
            stateFlow.recordFailure(country.id, baseDownload, OfflineDownloadFailure.SPACE)
            null
        }
    }

    /**
     * Runs what the hiker tapped in [applicationScope], so it is carried out even when they leave the
     * screen at once. The caller waits for it, and a caller that is canceled only stops waiting.
     */
    private suspend fun carryOut(action: suspend () -> Unit) = applicationScope.launch { action() }.join()

    private suspend fun startAndEnqueue(start: suspend () -> OfflineCountryDownload?) = carryOut {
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
        val available = reconciler.availableBytes()
        val owedElsewhere = stateFlow.value.downloads
            .filterKeys { it != countryId }
            .values
            .sumOf { it.owedBytes }
        val requiredSpace = baseDownload.remainingBytes + owedElsewhere + OfflineCountryStore.SPARE_BYTES
        return if (available != null && available < requiredSpace) OfflineDownloadFailure.SPACE else null
    }

    private suspend fun cancelDownloadLocked(countryId: String): Boolean {
        val existing = stateFlow.value.downloads[countryId]
        val persistedFiles = reconciler.pendingFilesFor(countryId)
        val wasRecovering = countryId in stateFlow.value.recovering
        val inMemoryOnly = countryId in unpersistedDownloadIds && persistedFiles.isEmpty() && !wasRecovering
        return when {
            existing == null && persistedFiles.isEmpty() && !wasRecovering -> {
                unpersistedDownloadIds.remove(countryId)
                true
            }

            inMemoryOnly -> {
                unpersistedDownloadIds.remove(countryId)
                stateFlow.update { current -> current.copy(downloads = current.downloads - countryId) }
                true
            }

            else -> {
                val persisted = reconciler.persistPending(persistedDownloads(stateFlow.value.downloads - countryId))
                if (persisted) {
                    unpersistedDownloadIds.remove(countryId)
                    // A continuation waiting behind cancel can run as soon as the submission
                    // lock is released. Retire this attempt first so it cannot enqueue again.
                    stateFlow.update { current ->
                        current.copy(
                            downloads = current.downloads - countryId,
                            recovering = current.recovering - countryId
                        )
                    }
                    work.cancel(countryId)
                    val filesToDelete = (existing?.files.orEmpty() + persistedFiles).distinctBy { it.fileName }
                    if (filesToDelete.isNotEmpty()) {
                        reconciler.deleteStagedFiles(filesToDelete)
                    }
                }
                persisted
            }
        }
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
 * Shows [countryId]'s failed download as starting again. Returns its attempt, or `null` when there is
 * none to start: of two taps at once, only one gets it.
 */
private fun MutableStateFlow<OfflineCountriesState>.markStarting(countryId: String): Long? {
    val before = getAndUpdate { current ->
        val starting = current.retryable(countryId)?.copy(phase = OfflineDownloadPhase.STARTING)
        if (starting == null) current else current.copy(downloads = current.downloads + (countryId to starting))
    }
    return before.retryable(countryId)?.attemptId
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

    override suspend fun failVerificationDamaged(
        countryId: String,
        download: OfflineCountryDownload,
        damagedFiles: List<OfflineCountryFile>
    ): OfflineDownloadExecutionResult = mutationMutex.withLock {
        withContext(NonCancellable) {
            if (!isCurrentAttempt(countryId, download)) {
                OfflineDownloadExecutionResult.CANCELLED
            } else {
                reconciler.deleteStagedFiles(damagedFiles)
                val damagedRoles = damagedFiles.map { it.role }.toSet()
                val existing = stateFlow.value.downloads.getValue(countryId)
                val remainingStaged = existing.stagedRoles - damagedRoles
                val remainingWritten = existing.files
                    .filter { it.role in remainingStaged }
                    .sumOf { it.byteCount }
                failAttemptLocked(
                    countryId,
                    download.attemptId,
                    OfflineDownloadFailure.DAMAGED,
                    remainingWritten,
                    remainingStaged
                )
                OfflineDownloadExecutionResult.FAILED
            }
        }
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
