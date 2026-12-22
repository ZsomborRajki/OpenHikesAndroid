package app.openhikes.core.data

import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.offline.OfflineCountryDigest
import app.openhikes.core.common.offline.OfflineCountryStore
import app.openhikes.core.common.offline.OfflineStoreList
import app.openhikes.core.common.pmtiles.PMTilesWriter
import app.openhikes.core.model.InstalledCountryRecord
import app.openhikes.core.model.OfflineBounds
import app.openhikes.core.model.OfflineCountry
import app.openhikes.core.model.OfflineCountryFile
import app.openhikes.core.model.OfflineCountryManifest
import app.openhikes.core.model.OfflineDownloadFailure
import app.openhikes.core.model.OfflineDownloadPhase
import app.openhikes.core.model.OfflineFileRole
import app.openhikes.core.model.PendingCountryDownload
import app.openhikes.core.model.TileNetworkConditions
import app.openhikes.core.model.UserSettings
import app.openhikes.core.network.OfflineCountryServer
import app.openhikes.core.network.OfflineFileTransferStatus
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.android.FakeTileNetworkPolicy
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.SerializationException
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * What becomes of a download the hiker taps when they leave the screen at once, tap again, change
 * their mind, or the process ends, most of it while Try Again still reads the server's list.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class OfflineCountryTappedDownloadTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    /** Not the tests' own, so the repository's disk work leaves the caller's dispatcher as it does in the app. */
    private val dispatcher = StandardTestDispatcher()
    private val archive = PMTilesWriter.buildArchive(
        tiles = listOf(PMTilesWriter.TileSpec(z = 4, x = 8, y = 5, payload = "whole".encodeToByteArray()))
    )
    private val austria = country("AT", OfflineFileRole.BASEMAP, OfflineFileRole.DETAIL)
    private val server = DamagedCountryServer(austria, country("DE", OfflineFileRole.BASEMAP))
    private val scheduler = RecordingScheduler()
    private val policy = FakeTileNetworkPolicy(ON_WIFI)
    private val settings = FakeUserSettingsRepository(UserSettings(offlineCountriesExtraDetail = true))
    private val archives = OfflineCountryArchives()
    private val store by lazy { OfflineCountryStore(File(tempFolder.root, "OfflineCountries")) }

    @After
    fun tearDown() = archives.close()

    @Test
    fun retryIsShownAtOnceAndQueuedOnceThoughTheHikerLeavesWhileTheListIsRead() = runTest(dispatcher.scheduler) {
        val repository = newRepository()
        repository.failAsDamaged("AT")
        val fetchesBefore = server.manifestFetchCount
        val listGate = server.holdBackTheList()

        val offlineMaps = launch { repository.retryDownload("AT") }
        runCurrent()
        assertThat(repository.phaseOf("AT")).isEqualTo(OfflineDownloadPhase.STARTING)
        // A tap on the hike's page has nothing to try again, and does not wait for the first.
        val hikePage = launch { repository.retryDownload("AT") }
        runCurrent()
        assertThat(hikePage.isCompleted).isTrue()

        offlineMaps.cancelAndJoin()
        runCurrent()
        assertThat(repository.phaseOf("AT")).isEqualTo(OfflineDownloadPhase.STARTING)
        // The failed attempt's request, run again meanwhile, transfers nothing.
        val transfersBefore = server.transferCount
        assertThat(repository.runScheduledDownload("AT")).isEqualTo(OfflineDownloadExecutionResult.FAILED)
        assertThat(server.transferCount).isEqualTo(transfersBefore)
        assertThat(scheduler.enqueuedIds).containsExactly("AT")

        listGate.complete(Unit)
        advanceUntilIdle()
        assertThat(repository.phaseOf("AT")).isEqualTo(OfflineDownloadPhase.DOWNLOADING)
        assertThat(scheduler.enqueuedIds).containsExactly("AT", "AT")
        assertThat(server.manifestFetchCount).isEqualTo(fetchesBefore + 1)
    }

    @Test
    fun retryCanceledOrItsAreaDeletedWhileTheListIsReadNeverStartsLater() = runTest(dispatcher.scheduler) {
        installOnDisk(country("AT", OfflineFileRole.BASEMAP))
        val repository = newRepository()
        repository.refreshCatalog()
        // The list names a new file of the area, which a read of it brings to an area at rest.
        val grown = country("AT", OfflineFileRole.BASEMAP, OfflineFileRole.DETAIL, OfflineFileRole.TRAILS)
        server.countries = listOf(grown)

        for (stop in listOf(repository::cancelDownload, repository::deleteCountry)) {
            repository.extendCountry("AT")
            assertThat(repository.runScheduledDownload("AT")).isEqualTo(OfflineDownloadExecutionResult.FAILED)
            val enqueuedBefore = scheduler.enqueuedIds.size
            val listGate = server.holdBackTheList()
            val retry = launch { repository.retryDownload("AT") }
            runCurrent()
            // Neither an update nor another download of the area starts beside the retry.
            repository.downloadCountry("AT")
            assertThat(repository.phaseOf("AT")).isEqualTo(OfflineDownloadPhase.STARTING)

            assertThat(stop("AT")).isEqualTo(OfflineRemovalOutcome.Removed)
            assertThat(repository.state.value.downloads).isEmpty()
            listGate.complete(Unit)
            retry.join()
            advanceUntilIdle()
            assertThat(repository.state.value.offered).containsExactly(grown)
            assertThat(repository.state.value.downloads).isEmpty()
            assertThat(pendingOnDisk()).isEmpty()
            assertThat(scheduler.enqueuedIds).hasSize(enqueuedBefore)
        }
        assertThat(repository.state.value.installed).isEmpty()
    }

    @Test
    fun retryWithAnUnreadableListFailsWithItsReason() = runTest(dispatcher.scheduler) {
        val repository = newRepository()
        repository.failAsDamaged("AT")

        for (error in listOf(IOException("Weak signal"), SerializationException("Truncated JSON"))) {
            server.nextManifestError = error
            repository.retryDownload("AT")
            assertThat(repository.phaseOf("AT")).isEqualTo(OfflineDownloadPhase.FAILED)
            assertThat(repository.failureOf("AT")).isEqualTo(OfflineDownloadFailure.CONNECTION)
            assertThat(pendingOnDisk().single().failure).isEqualTo(OfflineDownloadFailure.CONNECTION)
        }
        assertThat(scheduler.enqueuedIds).containsExactly("AT")
    }

    @Test
    fun retryWhereNoDownloadMayRunSaysSoWhateverBecomesOfTheList() = runTest(dispatcher.scheduler) {
        val repository = newRepository()
        val waiting = listOf(
            TileNetworkConditions(isOnline = false),
            TileNetworkConditions(isOnline = true, isMetered = true),
            TileNetworkConditions(isOnline = true, isMetered = true, isDataSaverEnabled = true)
        )
        for (conditions in waiting) {
            policy.setConditions(ON_WIFI)
            repository.failAsDamaged("AT")

            policy.setConditions(ON_WIFI.copy(isPowerSaveMode = true))
            server.nextManifestError = IOException("No answer")
            repository.retryDownload("AT")
            assertThat(repository.failureOf("AT")).isEqualTo(OfflineDownloadFailure.CONSERVING)

            policy.setConditions(conditions)
            server.nextManifestError = IOException("No answer")
            repository.retryDownload("AT")
            assertThat(repository.phaseOf("AT")).isEqualTo(OfflineDownloadPhase.WAITING_FOR_WIFI)
            repository.cancelDownload("AT")
        }
    }

    @Test
    fun retryLostWithTheProcessWhileTheListIsReadShowsItsFailureAgain() = runTest(dispatcher.scheduler) {
        val repository = newRepository()
        repository.failAsDamaged("AT")
        server.holdBackTheList()
        val retry = launch { repository.retryDownload("AT") }
        runCurrent()
        // Another country's download writes the list of downloads meanwhile.
        repository.downloadCountry("DE")
        assertThat(repository.phaseOf("AT")).isEqualTo(OfflineDownloadPhase.STARTING)
        retry.cancelAndJoin()

        val relaunched = newRepository()
        relaunched.start()
        assertThat(relaunched.phaseOf("AT")).isEqualTo(OfflineDownloadPhase.FAILED)
        assertThat(relaunched.failureOf("AT")).isEqualTo(OfflineDownloadFailure.DAMAGED)
        assertThat(relaunched.phaseOf("DE")).isEqualTo(OfflineDownloadPhase.DOWNLOADING)
        assertThat(scheduler.enqueuedIds).containsExactly("AT", "DE").inOrder()
    }

    @Test
    fun firstDownloadIsQueuedThoughTheHikerLeavesAtOnce() = runTest(dispatcher.scheduler) {
        newRepository().refreshCatalog()

        // A cold start still has the lists on disk to read. Undispatched, as a tap on the main thread is.
        val repository = newRepository()
        val tap = launch(start = CoroutineStart.UNDISPATCHED) { repository.downloadCountry("AT") }
        tap.cancelAndJoin()
        advanceUntilIdle()
        assertThat(repository.phaseOf("AT")).isEqualTo(OfflineDownloadPhase.DOWNLOADING)
        assertThat(scheduler.enqueuedIds).containsExactly("AT")
    }

    private fun OfflineCountryRepository.phaseOf(countryId: String) = state.value.downloads[countryId]?.phase

    private fun OfflineCountryRepository.failureOf(countryId: String) = state.value.downloads[countryId]?.failure

    private suspend fun OfflineCountryRepository.failAsDamaged(countryId: String) {
        refreshCatalog()
        downloadCountry(countryId)
        assertThat(runScheduledDownload(countryId)).isEqualTo(OfflineDownloadExecutionResult.FAILED)
        assertThat(failureOf(countryId)).isEqualTo(OfflineDownloadFailure.DAMAGED)
    }

    private fun pendingOnDisk(): List<PendingCountryDownload> = (store.readPending() as OfflineStoreList.Holding).items

    private fun installOnDisk(country: OfflineCountry) {
        store.prepare()
        country.files.forEach { store.fileFor(it).writeBytes(archive) }
        store.writeInstalled(listOf(InstalledCountryRecord(country, installedAtEpochMillis = 1_000L)))
    }

    private fun newRepository(): DefaultOfflineCountryRepository = DefaultOfflineCountryRepository(
        store = store,
        server = server,
        scheduler = scheduler,
        tileNetworkPolicy = policy,
        userSettingsRepository = settings,
        executor = OfflineCountryDownloadExecutor(store, server, policy, TestClock(100_000L), dispatcher),
        reconciler = OfflineCountryReconciler(
            store = store,
            archives = archives,
            launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
            ioDispatcher = dispatcher
        ),
        applicationScope = CoroutineScope(dispatcher),
        ioDispatcher = dispatcher
    )

    private fun country(id: String, vararg roles: OfflineFileRole): OfflineCountry = OfflineCountry(
        id = id,
        build = "20261117",
        schema = 4,
        bounds = OfflineBounds(west = 9.5, south = 46.4, east = 17.2, north = 49.0),
        files = roles.map { role ->
            val name = if (role == OfflineFileRole.BASEMAP) id else "$id-${role.wireName}"
            OfflineCountryFile(
                role = role,
                path = "countries/$name-20261117.pmtiles",
                byteCount = archive.size.toLong(),
                sha256 = OfflineCountryDigest.sha256Hex(archive),
                minimumZoom = 0,
                maximumZoom = 14
            )
        }
    )

    /** Offers [countries], and sends files that never match their checksums. */
    private class DamagedCountryServer(vararg offered: OfflineCountry) : OfflineCountryServer {
        var countries = offered.toList()
        var nextManifestError: Exception? = null
        var manifestFetchCount = 0
            private set
        var transferCount = 0
            private set
        private var listGate: CompletableDeferred<Unit>? = null

        /** Keeps every read of the list waiting until the returned gate opens. */
        fun holdBackTheList() = CompletableDeferred<Unit>().also { listGate = it }

        override suspend fun fetchManifest(): OfflineCountryManifest {
            manifestFetchCount++
            listGate?.await()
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
            destinationFile.writeBytes(ByteArray(file.byteCount.toInt()))
            onProgress(file.byteCount)
            return OfflineFileTransferStatus.COMPLETE
        }
    }

    private class RecordingScheduler : OfflineCountryDownloadScheduler {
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

    private companion object {
        val ON_WIFI = TileNetworkConditions(isOnline = true)
    }
}
