package app.openhikes.core.data

import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.OfflineCountriesLaunchScenarios
import app.openhikes.core.common.offline.OfflineCountryStore
import app.openhikes.core.common.offline.OfflineStoreList
import app.openhikes.core.model.InstalledCountryRecord
import app.openhikes.core.model.OfflineCountriesState
import app.openhikes.core.model.OfflineCountry
import app.openhikes.core.model.OfflineCountryDownload
import app.openhikes.core.model.OfflineCountryFile
import app.openhikes.core.model.OfflineDownloadFailure
import app.openhikes.core.model.OfflineDownloadPhase
import app.openhikes.core.model.OfflineFileRole
import app.openhikes.core.model.OfflineHoldingsState
import app.openhikes.core.model.PendingCountryDownload
import app.openhikes.core.model.TileNetworkDecision
import app.openhikes.core.model.TileNetworkDenialReason
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.network.OfflineCountryServer
import app.openhikes.core.network.TileNetworkPolicy
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/**
 * Startup recovery, orphan sweep, disk persistence, and optional-extra trimming helper for
 * [DefaultOfflineCountryRepository].
 */
@Singleton
internal class OfflineCountryReconciler @Inject constructor(
    private val store: OfflineCountryStore,
    private val archives: OfflineCountryArchives,
    private val launchConfigHolder: LaunchConfigHolder,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) {
    data class RecoverySnapshot(
        val holdings: OfflineHoldingsState,
        val installed: Map<String, InstalledCountryRecord> = emptyMap(),
        val unopenable: Map<String, Set<OfflineFileRole>> = emptyMap(),
        val cachedOffered: List<OfflineCountry> = emptyList(),
        val pending: List<PendingCountryDownload> = emptyList(),
        val recoveredDownloads: Map<String, OfflineCountryDownload> = emptyMap(),
        val readyToFinishIds: List<String> = emptyList(),
        /** Downloads kept waiting because their WorkManager lookup failed; asked again later. */
        val unconfirmedWorkIds: Set<String> = emptySet()
    )

    sealed interface InstallOutcome {
        data class Installed(
            val nextInstalled: Map<String, InstalledCountryRecord>,
            val unopenable: Map<String, Set<OfflineFileRole>>
        ) : InstallOutcome

        data class Unopenable(val files: List<OfflineCountryFile>) : InstallOutcome
        data object FailedSpace : InstallOutcome
    }

    suspend fun loadInitialSnapshot(
        server: OfflineCountryServer,
        scheduler: OfflineCountryDownloadScheduler,
        tileNetworkPolicy: TileNetworkPolicy
    ): RecoverySnapshot = withContext(ioDispatcher) {
        if (launchConfigHolder.current.value.offlineCountriesScenarioName == SCENARIO_DOWNLOADED) {
            loadDownloadedScenarioSnapshot(server)
        } else {
            loadDiskSnapshot(scheduler, tileNetworkPolicy)
        }
    }

    suspend fun installVerifiedCountry(
        countryId: String,
        download: OfflineCountryDownload,
        files: List<OfflineCountryFile>,
        currentInstalled: Map<String, InstalledCountryRecord>,
        installedAtEpochMillis: Long
    ): InstallOutcome = withContext(ioDispatcher) {
        val previous = currentInstalled[countryId]
        val newRecord = download.installedRecord(previous, installedAtEpochMillis)
        val nextInstalled = currentInstalled + (countryId to newRecord)
        val records = nextInstalled.values.toList()
        var reopenedUnopenable = emptyMap<String, Set<OfflineFileRole>>()
        try {
            store.install(files, keeping = currentInstalled.values) {
                reopenedUnopenable = reopenArchives(records) { failed ->
                    val rejected = files.filter { it.role in failed[countryId].orEmpty() }
                    if (rejected.isNotEmpty()) throw UnopenableUpdate(rejected)
                    store.writeInstalled(records)
                }
            }
        } catch (failure: UnopenableUpdate) {
            return@withContext InstallOutcome.Unopenable(failure.files)
        } catch (_: IOException) {
            return@withContext InstallOutcome.FailedSpace
        }
        if (previous != null) {
            store.remove(previous.files, keeping = nextInstalled.values.toList())
        }
        InstallOutcome.Installed(nextInstalled = nextInstalled, unopenable = reopenedUnopenable)
    }

    suspend fun trimInstalledCountry(
        countryId: String,
        strippedRecord: InstalledCountryRecord,
        currentInstalled: Map<String, InstalledCountryRecord>,
        removedFiles: List<OfflineCountryFile>
    ): Pair<Map<String, InstalledCountryRecord>, Map<String, Set<OfflineFileRole>>>? = withContext(ioDispatcher) {
        val nextInstalled = currentInstalled + (countryId to strippedRecord)
        val persisted = runCatching { store.writeInstalled(nextInstalled.values.toList()) }.isSuccess
        if (!persisted) return@withContext null
        val reopenedUnopenable = reopenArchives(nextInstalled.values.toList())
        store.remove(removedFiles, keeping = nextInstalled.values.toList())
        nextInstalled to reopenedUnopenable
    }

    suspend fun deleteInstalledCountry(
        countryId: String,
        currentInstalled: Map<String, InstalledCountryRecord>,
        removedFiles: List<OfflineCountryFile>
    ): Pair<Map<String, InstalledCountryRecord>, Map<String, Set<OfflineFileRole>>>? = withContext(ioDispatcher) {
        val nextInstalled = currentInstalled - countryId
        val persisted = runCatching { store.writeInstalled(nextInstalled.values.toList()) }.isSuccess
        if (!persisted) return@withContext null
        val reopenedUnopenable = reopenArchives(nextInstalled.values.toList())
        store.remove(removedFiles, keeping = nextInstalled.values.toList())
        nextInstalled to reopenedUnopenable
    }

    suspend fun deleteStagedFiles(files: List<OfflineCountryFile>) = withContext(ioDispatcher) {
        var cleared = true
        for (file in files) {
            for (path in listOf(store.stagedFileFor(file), store.partialFileFor(file))) {
                if (!path.delete() && path.exists()) cleared = false
            }
        }
        cleared
    }

    suspend fun measureStagedBytes(files: List<OfflineCountryFile>): Long = withContext(ioDispatcher) {
        files.sumOf { file ->
            val disk = store.stagedFileFor(file)
            val part = store.partialFileFor(file)
            when {
                disk.isFile -> disk.length().coerceAtMost(file.byteCount)
                part.isFile -> part.length().coerceAtMost(file.byteCount)
                else -> 0L
            }
        }
    }

    suspend fun persistPending(downloads: Collection<OfflineCountryDownload>): Boolean {
        val pending = downloads.map { it.toPending() }
        return withContext(ioDispatcher) {
            if (store.readPending() is OfflineStoreList.Unreadable) return@withContext false
            runCatching { store.writePending(pending) }.isSuccess
        }
    }

    suspend fun pendingFilesFor(countryId: String): List<OfflineCountryFile> = withContext(ioDispatcher) {
        val pending = store.readPending()
        if (pending is OfflineStoreList.Holding) {
            pending.items.filter { it.country.id == countryId }.flatMap { it.files }
        } else {
            emptyList()
        }
    }

    /** Whether a download that has [byteCount] bytes to write may start. */
    suspend fun hasRoomToStart(byteCount: Long): Boolean = withContext(ioDispatcher) { store.hasRoomToStart(byteCount) }

    /**
     * Returns same-build offered countries and their newly listed mandatory (non-optional) files
     * that healthy, settled installed areas do not yet hold. Switch-controlled optional files
     * (*Extra Detail*, *Elevation Data*) are never returned here; they wait for the hiker's tap on
     * the country's Add offer.
     */
    fun findGainedMandatoryDownloads(
        state: OfflineCountriesState
    ): List<Pair<OfflineCountry, List<OfflineCountryFile>>> {
        if (state.holdings != OfflineHoldingsState.READY || state.recovering.isNotEmpty()) return emptyList()
        return state.installed.values.mapNotNull { record ->
            val id = record.country.id
            val listed = if (state.isSettled(id) && !state.needsRepair(id)) state.offeredBuild(record) else null
            val gained = listed?.let { OfflineCountriesState.gainedFiles(listed = it, record = record) }.orEmpty()
            if (listed != null && gained.isNotEmpty()) listed to gained else null
        }
    }

    private suspend fun loadDiskSnapshot(
        scheduler: OfflineCountryDownloadScheduler,
        tileNetworkPolicy: TileNetworkPolicy
    ): RecoverySnapshot {
        val records = (store.readIndex() as? OfflineStoreList.Holding)?.items
        val rawPending = (store.readPending() as? OfflineStoreList.Holding)?.items
        val installedById = records.orEmpty().associateBy { it.country.id }
        if (records == null ||
            rawPending == null ||
            rawPending.any { !it.canInstallOver(installedById[it.country.id]) }
        ) {
            return RecoverySnapshot(holdings = OfflineHoldingsState.UNREADABLE)
        }
        store.restoreReplaced(records)
        val unopenable = reopenArchives(records)
        val pending = rawPending.filterNot { isAlreadyInstalled(it, installedById, unopenable) }
        if (pending.size != rawPending.size) {
            runCatching { store.writePending(pending) }
        }
        val cachedOffered = store.readCachedManifest()?.readableCountries.orEmpty()

        val recoveredDownloads = LinkedHashMap<String, OfflineCountryDownload>()
        val readyToFinishIds = ArrayList<String>()
        val unconfirmedWorkIds = LinkedHashSet<String>()
        for (item in pending) {
            val recovered = recoverPendingItem(item, scheduler, tileNetworkPolicy)
            recoveredDownloads[item.country.id] = recovered.download
            if (recovered.isReady) {
                readyToFinishIds.add(item.country.id)
            }
            if (recovered.workState == OfflineDownloadWorkState.UNKNOWN) {
                unconfirmedWorkIds.add(item.country.id)
            }
        }
        store.sweep(keeping = records, pending = pending)
        return RecoverySnapshot(
            holdings = OfflineHoldingsState.READY,
            installed = installedById,
            unopenable = unopenable,
            cachedOffered = cachedOffered,
            pending = pending,
            recoveredDownloads = recoveredDownloads,
            readyToFinishIds = readyToFinishIds,
            unconfirmedWorkIds = unconfirmedWorkIds
        )
    }

    private suspend fun loadDownloadedScenarioSnapshot(server: OfflineCountryServer): RecoverySnapshot {
        val existingIndex = store.readIndex()
        val manifest = runCatching { server.fetchManifest() }.getOrNull()
        val readable = manifest?.readableCountries.orEmpty()
        val existingRecords = (existingIndex as? OfflineStoreList.Holding)?.items.orEmpty()
        val records = if (existingRecords.isNotEmpty()) {
            existingRecords
        } else {
            val slovenia = readable.firstOrNull { it.id == SEEDED_DOWNLOADED_COUNTRY_ID }
            val seeded = if (slovenia != null) {
                listOf(
                    InstalledCountryRecord(
                        country = slovenia,
                        installedAtEpochMillis = 0L,
                        hasDetail = slovenia.files.any { it.role.isDetail },
                        hasElevation = slovenia.files.any { it.role.isElevation }
                    )
                )
            } else {
                emptyList()
            }
            if (seeded.isNotEmpty()) {
                runCatching { store.writeInstalled(seeded) }
            }
            seeded
        }
        return RecoverySnapshot(
            holdings = OfflineHoldingsState.READY,
            installed = records.associateBy { it.country.id },
            unopenable = emptyMap(),
            cachedOffered = readable,
            pending = emptyList(),
            recoveredDownloads = emptyMap(),
            readyToFinishIds = emptyList()
        )
    }

    /**
     * Opens [records]' files for the map and the square sources. Seeded UI scenarios record areas
     * with no files on disk and skip it; the no-signal scenario opens the areas a test wrote for real.
     */
    private fun reopenArchives(
        records: List<InstalledCountryRecord>,
        commit: (Map<String, Set<OfflineFileRole>>) -> Unit = {}
    ): Map<String, Set<OfflineFileRole>> {
        val config = launchConfigHolder.current.value
        return if (config.offlineCountriesScenarioName == null || config.readsDownloadedAreasWithNoSignal) {
            archives.reopen(records, store, commit)
        } else {
            emptyMap<String, Set<OfflineFileRole>>().also(commit)
        }
    }

    private class UnopenableUpdate(val files: List<OfflineCountryFile>) : IOException()

    private fun isAlreadyInstalled(
        item: PendingCountryDownload,
        installedById: Map<String, InstalledCountryRecord>,
        unopenable: Map<String, Set<OfflineFileRole>>
    ): Boolean {
        val record = installedById[item.country.id]
        val sameBuild = record != null && record.country.build == item.country.build
        val heldNames = record?.files?.map { it.fileName }?.toSet().orEmpty()
        val failed = unopenable[item.country.id].orEmpty()
        return sameBuild &&
            item.files.all { file ->
                file.fileName in heldNames &&
                    file.role !in failed &&
                    !store.stagedFileFor(file).exists() &&
                    !store.partialFileFor(file).exists()
            }
    }

    private data class RecoveredItem(
        val download: OfflineCountryDownload,
        val isReady: Boolean,
        val workState: OfflineDownloadWorkState?
    )

    /**
     * Fully staged files stay eligible for verification whatever WorkManager says, and a failure
     * already recorded stays failed. Otherwise the country's unique work decides: a chain still
     * queued, blocked or running keeps waiting, downloading, paused for power or due to try again,
     * work confirmed failed, cancelled or missing is a connection failure the hiker retries, and a
     * lookup that failed keeps the row waiting until it can be asked again.
     */
    private suspend fun recoverPendingItem(
        item: PendingCountryDownload,
        scheduler: OfflineCountryDownloadScheduler,
        tileNetworkPolicy: TileNetworkPolicy
    ): RecoveredItem {
        val files = item.files
        val staged = files.filter { file ->
            val disk = store.stagedFileFor(file)
            disk.isFile && disk.length() == file.byteCount
        }.map { it.role }.toSet()
        val isStaged = files.isNotEmpty() && files.all { it.role in staged }
        val workState = if (isStaged || item.failure != null) {
            null
        } else {
            scheduler.lookupWorkState(item.country.id)
        }
        val failure = if (isStaged) null else item.failureAtLaunch(workState, store)
        val phase = when {
            isStaged -> OfflineDownloadPhase.CHECKING
            workState == null || failure != null -> OfflineDownloadPhase.FAILED
            else -> resolvePendingPhase(
                item = item,
                workState = workState,
                networkDecision = tileNetworkPolicy.decide(TileNetworkPurpose.SPECULATIVE)
            )
        }
        val download = OfflineCountryDownload(
            country = item.country,
            roles = item.roles,
            phase = phase,
            failure = failure,
            writtenBytes = measureStagedBytes(files),
            totalBytes = files.sumOf { it.byteCount },
            stagedRoles = staged,
            inFlightRoles = emptySet(),
            connectionRetry = item.connectionRetry
        )
        return RecoveredItem(download = download, isReady = isStaged, workState = workState)
    }

    companion object {
        const val SCENARIO_DOWNLOADED = OfflineCountriesLaunchScenarios.DOWNLOADED
        const val SEEDED_DOWNLOADED_COUNTRY_ID = "SI"
    }
}

/**
 * A repair or addition can keep files already held at this build. A first install or replacement
 * must request every file its installed record will claim, even if none has finished downloading.
 */
private fun PendingCountryDownload.canInstallOver(previous: InstalledCountryRecord?): Boolean {
    if (previous?.country?.build == country.build) return true
    return files == country.files(withDetail = roles.any { it.isDetail }, withElevation = roles.any { it.isElevation })
}

/** What `pending.json` holds of this download. */
internal fun OfflineCountryDownload.toPending(): PendingCountryDownload = PendingCountryDownload(
    country = country,
    roles = roles,
    pausedConserving = phase == OfflineDownloadPhase.PAUSED_CONSERVING,
    failure = if (isStopped) failure ?: OfflineDownloadFailure.CONNECTION else null,
    connectionRetry = connectionRetry
)

/**
 * What a download that is not all on the disk failed of, or `null` where it goes on. Unless its
 * [workState] is confirmed alive, one whose rest does not fit failed for space: a phone that ran full
 * could not write down why the download failed, and WorkManager cannot be asked on it.
 */
private fun PendingCountryDownload.failureAtLaunch(
    workState: OfflineDownloadWorkState?,
    store: OfflineCountryStore
): OfflineDownloadFailure? = when {
    workState == null || workState.isActive -> failure
    !store.hasRoomToGoOn(files) -> OfflineDownloadFailure.SPACE
    workState.isConfirmedGone -> OfflineDownloadFailure.CONNECTION
    else -> null
}

private fun resolvePendingPhase(
    item: PendingCountryDownload,
    workState: OfflineDownloadWorkState,
    networkDecision: TileNetworkDecision
): OfflineDownloadPhase = when {
    item.pausedConserving -> OfflineDownloadPhase.PAUSED_CONSERVING
    item.connectionRetry?.tryAtEpochMillis != null &&
        networkDecision is TileNetworkDecision.Allowed -> OfflineDownloadPhase.RETRYING

    workState == OfflineDownloadWorkState.RUNNING -> OfflineDownloadPhase.DOWNLOADING
    networkDecision is TileNetworkDecision.Allowed -> OfflineDownloadPhase.DOWNLOADING
    networkDecision is TileNetworkDecision.Denied &&
        (
            networkDecision.reason == TileNetworkDenialReason.LOW_POWER_MODE ||
                networkDecision.reason == TileNetworkDenialReason.THERMAL
            ) -> OfflineDownloadPhase.PAUSED_CONSERVING

    else -> OfflineDownloadPhase.WAITING_FOR_WIFI
}
