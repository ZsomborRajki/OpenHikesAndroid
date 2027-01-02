package app.openhikes.core.data

import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.offline.OfflineCountryDigest
import app.openhikes.core.common.offline.OfflineCountryStore
import app.openhikes.core.common.offline.OfflineStoreList
import app.openhikes.core.model.InstalledCountryRecord
import app.openhikes.core.model.OfflineBounds
import app.openhikes.core.model.OfflineCountry
import app.openhikes.core.model.OfflineCountryFile
import app.openhikes.core.model.OfflineCountryManifest
import app.openhikes.core.model.OfflineDownloadFailure
import app.openhikes.core.model.OfflineFileRole
import app.openhikes.core.model.PendingCountryDownload
import app.openhikes.core.model.TileNetworkConditions
import app.openhikes.core.model.UserSettings
import app.openhikes.core.network.OfflineCountryServer
import app.openhikes.core.network.OfflineFileTransferStatus
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.android.FakeTileNetworkPolicy
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.testing.pmtiles.PMTilesWriter
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher

/** One device's offline maps, for tests of what becomes of the hiker's taps on them. */
internal class TappedCountryHarness(val store: OfflineCountryStore, private val dispatcher: TestDispatcher) {
    constructor(directory: File, dispatcher: TestDispatcher) : this(OfflineCountryStore(directory), dispatcher)

    val archive = PMTilesWriter.buildArchive(
        tiles = listOf(PMTilesWriter.TileSpec(z = 4, x = 8, y = 5, payload = "whole".encodeToByteArray()))
    )
    val server = TappedCountryServer(
        country("AT", OfflineFileRole.BASEMAP, OfflineFileRole.DETAIL),
        country("DE", OfflineFileRole.BASEMAP)
    )
    val scheduler = TappedCountryScheduler()
    val policy = FakeTileNetworkPolicy(ON_WIFI)
    private val settings = FakeUserSettingsRepository(UserSettings(offlineCountriesExtraDetail = true))
    val archives = OfflineCountryArchives()
    private var process: CoroutineScope? = null
    lateinit var executor: OfflineCountryDownloadExecutor
        private set

    /**
     * A repository of a new process: the work of the one before it ends. As in the app, disk work
     * leaves the dispatcher of the application's scope.
     */
    fun newRepository(): DefaultOfflineCountryRepository {
        process?.cancel()
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(dispatcher.scheduler)).also { process = it }
        executor = OfflineCountryDownloadExecutor(store, server, policy, TestClock(100_000L), dispatcher)
        return DefaultOfflineCountryRepository(
            store = store,
            server = server,
            scheduler = scheduler,
            tileNetworkPolicy = policy,
            userSettingsRepository = settings,
            executor = executor,
            reconciler = OfflineCountryReconciler(
                store = store,
                archives = archives,
                launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
                ioDispatcher = dispatcher
            ),
            applicationScope = scope,
            ioDispatcher = dispatcher
        )
    }

    fun close() {
        process?.cancel()
        archives.close()
    }

    fun pendingOnDisk(): List<PendingCountryDownload> = (store.readPending() as OfflineStoreList.Holding).items

    fun installOnDisk(vararg countries: OfflineCountry) {
        store.prepare()
        countries.flatMap { it.files }.forEach { store.fileFor(it).writeBytes(archive) }
        store.writeInstalled(countries.map { InstalledCountryRecord(it, installedAtEpochMillis = 1_000L) })
    }

    fun country(id: String, vararg roles: OfflineFileRole, build: String = "20261117") = OfflineCountry(
        id = id,
        build = build,
        schema = 4,
        bounds = OfflineBounds(west = 9.5, south = 46.4, east = 17.2, north = 49.0),
        files = roles.map { role ->
            val name = if (role == OfflineFileRole.BASEMAP) id else "$id-${role.wireName}"
            OfflineCountryFile(
                role = role,
                path = "countries/$name-$build.pmtiles",
                byteCount = archive.size.toLong(),
                sha256 = OfflineCountryDigest.sha256Hex(archive),
                minimumZoom = 0,
                maximumZoom = 14
            )
        }
    )

    companion object {
        val ON_WIFI = TileNetworkConditions(isOnline = true)
    }
}

internal fun OfflineCountryRepository.phaseOf(countryId: String) = state.value.downloads[countryId]?.phase

internal fun OfflineCountryRepository.failureOf(countryId: String) = state.value.downloads[countryId]?.failure

/** Fails [countryId]'s download, by a server that sends damaged files. */
internal suspend fun OfflineCountryRepository.failAsDamaged(countryId: String) {
    refreshCatalog()
    downloadCountry(countryId)
    assertThat(runScheduledDownloadStep(countryId).result).isEqualTo(OfflineDownloadExecutionResult.FAILED)
    assertThat(failureOf(countryId)).isEqualTo(OfflineDownloadFailure.DAMAGED)
}

/** Offers [countries], and sends [payload], or files that never match their checksums without one. */
internal class TappedCountryServer(vararg offered: OfflineCountry) : OfflineCountryServer {
    var countries = offered.toList()
    var payload: ByteArray? = null
    var nextManifestError: Exception? = null
    var manifestFetchCount = 0
        private set
    var transferCount = 0
        private set

    /** Runs as a transfer begins, with its partial and its finished file, and can hold it back. */
    var onTransfer: suspend (partial: File, staged: File) -> Unit = { _, _ -> }
    private var listGate: CompletableDeferred<Unit>? = null

    /** Keeps the next read of the list waiting until the returned gate opens. */
    fun holdBackTheList() = CompletableDeferred<Unit>().also { listGate = it }

    override suspend fun fetchManifest(): OfflineCountryManifest {
        manifestFetchCount++
        listGate?.also { listGate = null }?.await()
        nextManifestError?.let { error ->
            nextManifestError = null
            throw error
        }
        return OfflineCountryManifest(version = 1, countries = countries)
    }

    override fun fileUrl(file: OfflineCountryFile): String = "https://tiles.openhikes.app/${file.path}"

    override suspend fun downloadFile(
        file: OfflineCountryFile,
        partialFile: File,
        destinationFile: File,
        maxBytesToTransfer: Long?,
        shouldContinue: () -> Boolean,
        onProgress: (Long) -> Unit
    ): OfflineFileTransferStatus {
        transferCount++
        destinationFile.parentFile?.mkdirs()
        onTransfer(partialFile, destinationFile)
        destinationFile.writeBytes(payload ?: ByteArray(file.byteCount.toInt()))
        onProgress(file.byteCount)
        return OfflineFileTransferStatus.COMPLETE
    }
}

/** Apart from [RecordingDownloadScheduler]: canceled work is gone, as once WorkManager pruned it. */
internal class TappedCountryScheduler : OfflineCountryDownloadScheduler {
    val enqueuedIds = mutableListOf<String>()
    private val queued = mutableSetOf<String>()

    override suspend fun enqueue(countryId: String): OfflineDownloadEnqueueResult {
        enqueuedIds += countryId
        queued += countryId
        return OfflineDownloadEnqueueResult.ENQUEUED
    }

    override suspend fun enqueueContinuation(
        countryId: String,
        delayMillis: Long,
        tryAtEpochMillis: Long?
    ): OfflineDownloadEnqueueResult = enqueue(countryId)

    override suspend fun workState(countryId: String): OfflineDownloadWorkState =
        if (countryId in queued) OfflineDownloadWorkState.ENQUEUED else OfflineDownloadWorkState.MISSING

    override suspend fun cancel(countryId: String) {
        queued -= countryId
    }
}
