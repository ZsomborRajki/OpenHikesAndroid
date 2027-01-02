package app.openhikes.core.data

import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.offline.OfflineCountryDigest
import app.openhikes.core.common.offline.OfflineCountryStore
import app.openhikes.core.common.offline.OfflineStoreList
import app.openhikes.core.model.HikeListSort
import app.openhikes.core.model.InstalledCountryRecord
import app.openhikes.core.model.OfflineBounds
import app.openhikes.core.model.OfflineCountry
import app.openhikes.core.model.OfflineCountryExtra
import app.openhikes.core.model.OfflineCountryFile
import app.openhikes.core.model.OfflineCountryManifest
import app.openhikes.core.model.OfflineDownloadFailure
import app.openhikes.core.model.OfflineDownloadPhase
import app.openhikes.core.model.OfflineFileRole
import app.openhikes.core.model.PendingCountryDownload
import app.openhikes.core.model.RouteColoring
import app.openhikes.core.model.ThermalSeverity
import app.openhikes.core.model.TileNetworkConditions
import app.openhikes.core.model.TileNetworkDecision
import app.openhikes.core.model.TileNetworkPolicyEvaluator
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.UserSettings
import app.openhikes.core.network.OfflineCountryServer
import app.openhikes.core.network.OfflineFileTransferStatus
import app.openhikes.core.network.TileNetworkPolicy
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.pmtiles.PMTilesWriter
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.io.IOException
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OfflineCountryMutationSafetyTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun heldBatterySaverPauseWriteCannotRecreateCanceledDownloadAndDeletesPartials() = runGatedTest { ioDispatcher ->
        val callerDispatcher = StandardTestDispatcher(testScheduler)
        val basemap = sampleTileArchive(z = 14, payload = "a".repeat(256))
        val austria = buildCountry(id = "AT", basemap = basemap)
        val harness = createHarness(listOf(austria), mapOf(basemapEntry(austria, basemap)), ioDispatcher)
        val repo = harness.repository
        repo.refreshCatalog()
        repo.downloadCountry("AT")
        testScheduler.advanceUntilIdle()

        // Stream 32 partial bytes, then trip Battery Saver and hold the pause write to pending.json.
        harness.server.onMidChunk = {
            harness.policy.setPowerSave(true)
            ioDispatcher.holdNextDispatch = true
        }
        val workerJob = async(callerDispatcher) { repo.runScheduledDownloadStep("AT").result }
        testScheduler.advanceUntilIdle()
        harness.server.onMidChunk = null
        assertThat(ioDispatcher.heldCount).isEqualTo(1)
        val partialFile = harness.store.partialFileFor(austria.files.first())
        assertThat(partialFile.isFile).isTrue()

        // Cancel waits on the serialized pause write instead of racing past it.
        val cancelJob = launch(callerDispatcher) { repo.cancelDownload("AT") }
        testScheduler.advanceUntilIdle()
        assertThat(cancelJob.isCompleted).isFalse()
        assertThat(harness.scheduler.cancelledIds).isEmpty()

        ioDispatcher.releaseNext()
        testScheduler.advanceUntilIdle()

        assertThat(workerJob.await()).isEqualTo(OfflineDownloadExecutionResult.RETRY_LATER)
        cancelJob.join()
        assertThat(repo.state.value.downloads).isEmpty()
        assertThat(harness.scheduler.cancelledIds).containsExactly("AT")
        assertThat(partialFile.exists()).isFalse()
        val reopenedStore = OfflineCountryStore(harness.store.directory)
        assertThat((reopenedStore.readPending() as OfflineStoreList.Holding).items).isEmpty()
        val relaunched = harness.newRepository()
        relaunched.start()
        assertThat(relaunched.state.value.downloads).isEmpty()
        assertThat(relaunched.state.value.installed).isEmpty()
        harness.archives.close()
    }

    @Test
    fun lateWorkerPauseAfterCancellationOrReplacementIgnoresStaleAttempt() = runGatedTest { workerDispatcher ->
        val ioDispatcher = StandardTestDispatcher(testScheduler)
        val oldBasemap = sampleTileArchive(z = 14, payload = "at-old-".repeat(32))
        val newBasemap = sampleTileArchive(z = 14, payload = "at-new-".repeat(32))
        val oldAustria = buildCountry(id = "AT", build = "20261117", basemap = oldBasemap)
        val newAustria = buildCountry(id = "AT", build = "20261201", basemap = newBasemap)
        val harness = createHarness(
            listOf(oldAustria),
            mapOf(basemapEntry(oldAustria, oldBasemap), basemapEntry(newAustria, newBasemap)),
            ioDispatcher
        )
        val repo = harness.repository
        repo.refreshCatalog()
        repo.downloadCountry("AT")
        testScheduler.advanceUntilIdle()

        // Gate the worker dispatcher right as Battery Saver stops transfer, before commitPendingPhase runs.
        harness.server.onMidChunk = {
            harness.policy.setPowerSave(true)
            workerDispatcher.holdAll = true
        }
        val stalePauseJob = async(workerDispatcher) { repo.runScheduledDownloadStep("AT").result }
        testScheduler.advanceUntilIdle()
        harness.server.onMidChunk = null
        assertThat(workerDispatcher.heldCount).isAtLeast(1)

        // Replace AT with build 20261201 before the stale worker reaches commitPendingPhase.
        harness.policy.setPowerSave(false)
        harness.server.manifest = OfflineCountryManifest(1, listOf(newAustria))
        repo.refreshCatalog()
        repo.cancelDownload("AT")
        repo.downloadCountry("AT")
        testScheduler.advanceUntilIdle()
        val oldPartial = harness.store.partialFileFor(oldAustria.files.first())
        assertThat(oldPartial.exists()).isFalse()

        workerDispatcher.holdAll = false
        workerDispatcher.releaseAll()
        testScheduler.advanceUntilIdle()
        assertThat(stalePauseJob.await()).isEqualTo(OfflineDownloadExecutionResult.CANCELLED)

        val live = requireNotNull(repo.state.value.downloads["AT"])
        assertThat(live.country.build).isEqualTo("20261201")
        assertThat(live.phase).isEqualTo(OfflineDownloadPhase.DOWNLOADING)
        assertThat(repo.runScheduledDownloadStep("AT").result).isEqualTo(OfflineDownloadExecutionResult.COMPLETED)

        val reopenedStore = OfflineCountryStore(harness.store.directory)
        assertThat((reopenedStore.readPending() as OfflineStoreList.Holding).items).isEmpty()
        val installed = (reopenedStore.readIndex() as OfflineStoreList.Holding).items.single()
        assertThat(installed.country.build).isEqualTo("20261201")
        assertThat(reopenedStore.fileFor(newAustria.files.first()).isFile).isTrue()
        assertThat(harness.scheduler.cancelledIds).containsExactly("AT")
        harness.archives.close()
    }

    @Test
    fun heldResumeWriteCannotResurrectCanceledOrReplacedAttempt() = runGatedTest { ioDispatcher ->
        val callerDispatcher = StandardTestDispatcher(testScheduler)
        val oldBasemap = sampleTileArchive(z = 14, payload = "at-v1-".repeat(20))
        val newBasemap = sampleTileArchive(z = 14, payload = "at-v2-".repeat(20))
        val oldAustria = buildCountry(id = "AT", build = "20261117", basemap = oldBasemap)
        val newAustria = buildCountry(id = "AT", build = "20261201", basemap = newBasemap)
        val harness = createHarness(
            listOf(oldAustria),
            mapOf(basemapEntry(oldAustria, oldBasemap), basemapEntry(newAustria, newBasemap)),
            ioDispatcher
        )
        val repo = harness.repository
        repo.refreshCatalog()
        repo.downloadCountry("AT")
        harness.policy.setPowerSave(true)
        assertThat(repo.runScheduledDownloadStep("AT").result).isEqualTo(OfflineDownloadExecutionResult.RETRY_LATER)

        // Hold the resume write (PAUSED_CONSERVING -> DOWNLOADING) while cancel and replacement queue behind it.
        harness.policy.setPowerSave(false)
        ioDispatcher.holdNextDispatch = true
        val resumeJob = async(callerDispatcher) { repo.runScheduledDownloadStep("AT").result }
        testScheduler.advanceUntilIdle()
        assertThat(ioDispatcher.heldCount).isEqualTo(1)

        harness.server.manifest = OfflineCountryManifest(1, listOf(newAustria))
        val replaceJob = launch(callerDispatcher) {
            repo.refreshCatalog()
            repo.cancelDownload("AT")
            repo.downloadCountry("AT")
        }
        testScheduler.advanceUntilIdle()
        assertThat(replaceJob.isCompleted).isFalse()

        ioDispatcher.releaseNext()
        testScheduler.advanceUntilIdle()
        assertThat(resumeJob.await()).isEqualTo(OfflineDownloadExecutionResult.CANCELLED)
        replaceJob.join()

        assertThat(repo.state.value.downloads.getValue("AT").country.build).isEqualTo("20261201")
        assertThat(repo.runScheduledDownloadStep("AT").result).isEqualTo(OfflineDownloadExecutionResult.COMPLETED)
        val reopenedStore = OfflineCountryStore(harness.store.directory)
        assertThat((reopenedStore.readPending() as OfflineStoreList.Holding).items).isEmpty()
        assertThat((reopenedStore.readIndex() as OfflineStoreList.Holding).items.single().country.build)
            .isEqualTo("20261201")
        assertThat(reopenedStore.fileFor(newAustria.files.first()).isFile).isTrue()
        assertThat(reopenedStore.fileFor(oldAustria.files.first()).exists()).isFalse()
        harness.archives.close()
    }

    @Test
    fun heldPauseAndResumeWritesPreserveSiblingCountriesAddedInInterim() = runGatedTest { ioDispatcher ->
        val callerDispatcher = StandardTestDispatcher(testScheduler)
        val archive = sampleTileArchive(z = 14, payload = "eu-".repeat(64))
        val austria = buildCountry(id = "AT", basemap = archive)
        val germany = buildCountry(id = "DE", basemap = archive)
        val switzerland = buildCountry(id = "CH", basemap = archive)
        val payloads = listOf(austria, germany, switzerland).associate { basemapEntry(it, archive) }
        val harness = createHarness(listOf(austria, germany, switzerland), payloads, ioDispatcher)
        val repo = harness.repository
        repo.refreshCatalog()
        repo.downloadCountry("AT")
        testScheduler.advanceUntilIdle()

        // Hold Battery Saver pause write for AT while adding DE concurrently.
        harness.server.onMidChunk = {
            harness.policy.setPowerSave(true)
            ioDispatcher.holdNextDispatch = true
        }
        val pauseJob = async(callerDispatcher) { repo.runScheduledDownloadStep("AT").result }
        testScheduler.advanceUntilIdle()
        harness.server.onMidChunk = null
        harness.policy.setPowerSave(false)
        val addDeJob = launch(callerDispatcher) { repo.downloadCountry("DE") }
        testScheduler.advanceUntilIdle()
        ioDispatcher.releaseNext()
        testScheduler.advanceUntilIdle()
        assertThat(pauseJob.await()).isEqualTo(OfflineDownloadExecutionResult.RETRY_LATER)
        addDeJob.join()
        val pendingAfterPause =
            (OfflineCountryStore(harness.store.directory).readPending() as OfflineStoreList.Holding)
                .items.associateBy { it.country.id }
        assertThat(pendingAfterPause.keys).containsExactly("AT", "DE")
        assertThat(pendingAfterPause.getValue("AT").pausedConserving).isTrue()

        // Reopen store, hold AT's resume write while adding CH concurrently, and verify CH survives.
        val relaunched = harness.newRepository()
        relaunched.start()
        harness.policy.setPowerSave(false)
        ioDispatcher.holdNextDispatch = true
        val resumeJob = async(callerDispatcher) { relaunched.runScheduledDownloadStep("AT").result }
        testScheduler.advanceUntilIdle()
        val addChJob = launch(callerDispatcher) { relaunched.downloadCountry("CH") }
        testScheduler.advanceUntilIdle()
        ioDispatcher.releaseNext()
        testScheduler.advanceUntilIdle()
        assertThat(resumeJob.await()).isEqualTo(OfflineDownloadExecutionResult.COMPLETED)
        addChJob.join()

        val reopenedStore = OfflineCountryStore(harness.store.directory)
        val finalPending = (reopenedStore.readPending() as OfflineStoreList.Holding).items.map { it.country.id }
        assertThat(finalPending).containsExactly("CH", "DE")
        assertThat((reopenedStore.readIndex() as OfflineStoreList.Holding).items.map { it.country.id })
            .containsExactly("AT")
        assertThat(reopenedStore.fileFor(austria.files.first()).isFile).isTrue()
        assertThat(reopenedStore.partialFileFor(austria.files.first()).exists()).isFalse()
        assertThat(harness.scheduler.enqueuedIds).containsExactly("AT", "DE", "CH")
        harness.archives.close()
    }

    @Test
    fun queuedResumeWakingAfterCancelAndSiblingAddKeepsQueueConsistent() = runGatedTest { workerDispatcher ->
        val ioDispatcher = StandardTestDispatcher(testScheduler)
        val archive = sampleTileArchive(z = 14, payload = "at-".repeat(64))
        val austria = buildCountry(id = "AT", basemap = archive)
        val germany = buildCountry(id = "DE", basemap = archive)
        val harness = createHarness(
            listOf(austria, germany),
            mapOf(basemapEntry(austria, archive), basemapEntry(germany, archive)),
            ioDispatcher
        )
        harness.repository.refreshCatalog()
        harness.repository.downloadCountry("AT")
        harness.policy.setPowerSave(true)
        assertThat(harness.repository.runScheduledDownloadStep("AT").result)
            .isEqualTo(OfflineDownloadExecutionResult.RETRY_LATER)

        // Hold a queued worker resume on workerDispatcher while cancel AT and download DE complete first.
        val coldRepo = harness.newRepository()
        coldRepo.ensurePrepared()
        harness.policy.setPowerSave(false)
        workerDispatcher.holdNextDispatch = true
        val staleResumeJob = async(workerDispatcher) { coldRepo.runScheduledDownloadStep("AT").result }
        testScheduler.advanceUntilIdle()
        assertThat(workerDispatcher.heldCount).isEqualTo(1)

        coldRepo.refreshCatalog()
        coldRepo.cancelDownload("AT")
        coldRepo.downloadCountry("DE")
        testScheduler.advanceUntilIdle()

        workerDispatcher.releaseNext()
        testScheduler.advanceUntilIdle()
        assertThat(staleResumeJob.await()).isEqualTo(OfflineDownloadExecutionResult.CANCELLED)

        val reopenedStore = OfflineCountryStore(harness.store.directory)
        val pendingIds = (reopenedStore.readPending() as OfflineStoreList.Holding).items.map { it.country.id }
        assertThat(pendingIds).containsExactly("DE")
        assertThat(coldRepo.state.value.downloads.keys).containsExactly("DE")
        assertThat(harness.scheduler.cancelledIds).containsExactly("AT")
        assertThat(harness.scheduler.enqueuedIds).containsExactly("AT", "DE")
        harness.archives.close()
    }

    @Test
    fun persistenceFailureDuringPauseOrResumeFailsSafelyAndPreservesPartialFiles() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val archive = sampleTileArchive(z = 14, payload = "p".repeat(256))
        val austria = buildCountry(id = "AT", basemap = archive)
        val harness = createHarness(listOf(austria), mapOf(basemapEntry(austria, archive)), dispatcher)
        val repo = harness.repository
        repo.refreshCatalog()
        repo.downloadCountry("AT")
        harness.executor.maxAttemptBytes = 64L
        assertThat(repo.runScheduledDownloadStep("AT").result).isEqualTo(OfflineDownloadExecutionResult.CONTINUE_SLICE)
        val partialFile = harness.store.partialFileFor(austria.files.first())
        assertThat(partialFile.length()).isEqualTo(64L)

        // Block pending.json atomic temp file during thermal pause -> FAILED/SPACE (not CANCELLED or RETRY_LATER).
        val blocker = File(harness.store.directory, "pending.json.tmp").apply {
            mkdirs()
            File(this, "blocker").createNewFile()
        }
        harness.policy.setThermalSeverity(ThermalSeverity.SEVERE)
        assertThat(repo.runScheduledDownloadStep("AT").result).isEqualTo(OfflineDownloadExecutionResult.FAILED)
        val failedPause = repo.state.value.downloads.getValue("AT")
        assertThat(failedPause.phase).isEqualTo(OfflineDownloadPhase.FAILED)
        assertThat(failedPause.failure).isEqualTo(OfflineDownloadFailure.SPACE)
        assertThat(failedPause.writtenBytes).isEqualTo(64L)
        assertThat(partialFile.length()).isEqualTo(64L)

        // Unblock, pause cleanly under Battery Saver, then block persistence during resume.
        assertThat(blocker.deleteRecursively()).isTrue()
        harness.policy.setThermalSeverity(ThermalSeverity.NOMINAL)
        repo.retryDownload("AT")
        harness.policy.setPowerSave(true)
        assertThat(repo.runScheduledDownloadStep("AT").result).isEqualTo(OfflineDownloadExecutionResult.RETRY_LATER)
        assertThat(repo.state.value.downloads.getValue("AT").phase).isEqualTo(OfflineDownloadPhase.PAUSED_CONSERVING)

        harness.policy.setPowerSave(false)
        blocker.mkdirs()
        File(blocker, "blocker").createNewFile()
        val transfersBeforeResume = harness.server.transferCount
        assertThat(repo.runScheduledDownloadStep("AT").result).isEqualTo(OfflineDownloadExecutionResult.FAILED)
        assertThat(harness.server.transferCount).isEqualTo(transfersBeforeResume)
        assertThat(repo.state.value.downloads.getValue("AT").phase).isEqualTo(OfflineDownloadPhase.FAILED)
        assertThat(repo.state.value.downloads.getValue("AT").failure).isEqualTo(OfflineDownloadFailure.SPACE)
        assertThat(partialFile.length()).isEqualTo(64L)

        // Clear blocker and retry -> finishes from the preserved partial file.
        assertThat(blocker.deleteRecursively()).isTrue()
        harness.executor.maxAttemptBytes = OfflineCountryDownloadExecutor.DEFAULT_MAX_ATTEMPT_BYTES
        repo.retryDownload("AT")
        assertThat(repo.runScheduledDownloadStep("AT").result).isEqualTo(OfflineDownloadExecutionResult.COMPLETED)
        assertThat(repo.state.value.installed.keys).containsExactly("AT")
        harness.archives.close()
    }

    @Test
    fun persistenceFailureDuringCancelAndSiblingStartPreservesActiveStateAndWaitingClearsConserving() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val atArchive = sampleTileArchive(z = 14, payload = "a".repeat(256))
        val deArchive = sampleTileArchive(z = 14, payload = "d".repeat(256))
        val austria = buildCountry(id = "AT", basemap = atArchive)
        val germany = buildCountry(id = "DE", basemap = deArchive)
        val harness = createHarness(
            listOf(austria, germany),
            mapOf(basemapEntry(austria, atArchive), basemapEntry(germany, deArchive)),
            dispatcher
        )
        val repo = harness.repository
        repo.refreshCatalog()
        repo.downloadCountry("AT")
        harness.executor.maxAttemptBytes = 64L
        assertThat(repo.runScheduledDownloadStep("AT").result).isEqualTo(OfflineDownloadExecutionResult.CONTINUE_SLICE)
        harness.policy.setPowerSave(true)
        assertThat(repo.runScheduledDownloadStep("AT").result).isEqualTo(OfflineDownloadExecutionResult.RETRY_LATER)
        val atPartial = harness.store.partialFileFor(austria.files.first())

        // Cancel fails to write pending.json -> keeps AT, scheduler, and partial bytes intact.
        val blocker = File(harness.store.directory, "pending.json.tmp").apply {
            mkdirs()
            File(this, "blocker").createNewFile()
        }
        repo.cancelDownload("AT")
        assertThat(repo.state.value.downloads.getValue("AT").phase).isEqualTo(OfflineDownloadPhase.PAUSED_CONSERVING)
        assertThat(harness.scheduler.cancelledIds).isEmpty()
        assertThat(atPartial.length()).isEqualTo(64L)

        // Failed start of DE keeps AT's live progress untouched.
        harness.policy.setPowerSave(false)
        repo.downloadCountry("DE")
        assertThat(repo.state.value.downloads.getValue("DE").failure).isEqualTo(OfflineDownloadFailure.SPACE)
        assertThat(repo.state.value.downloads.getValue("AT").writtenBytes).isEqualTo(64L)

        // Switching onto metered Wi-Fi clears pausedConserving on disk.
        assertThat(blocker.deleteRecursively()).isTrue()
        harness.policy.setMetered(true)
        assertThat(repo.runScheduledDownloadStep("AT").result).isEqualTo(OfflineDownloadExecutionResult.RETRY_LATER)
        assertThat(repo.state.value.downloads.getValue("AT").phase).isEqualTo(OfflineDownloadPhase.WAITING_FOR_WIFI)
        val pendingAfterWifiWait =
            (OfflineCountryStore(harness.store.directory).readPending() as OfflineStoreList.Holding)
                .items.single()
        assertThat(pendingAfterWifiWait.pausedConserving).isFalse()

        // Once writable, cancel AT cleanly while failed DE stays in memory only (not pending.json).
        repo.cancelDownload("AT")
        assertThat(repo.state.value.downloads.keys).containsExactly("DE")
        repo.cancelDownload("DE")
        assertThat(repo.state.value.downloads).isEmpty()
        assertThat(harness.scheduler.cancelledIds).containsExactly("AT")
        assertThat(atPartial.exists()).isFalse()
        assertThat(
            (OfflineCountryStore(harness.store.directory).readPending() as OfflineStoreList.Holding).items
        ).isEmpty()
        harness.archives.close()
    }

    @Test
    fun cancelledTrimStillPublishesCommittedIndexAndUnlocksAddOffer() = runTest {
        val callerDispatcher = StandardTestDispatcher(testScheduler)
        val ioDispatcher = InterceptingDispatcher(StandardTestDispatcher(testScheduler))
        val basemap = sampleTileArchive(z = 14, payload = "si-z14")
        val elevation = sampleTileArchive(z = 12, payload = "si-elev")
        val slovenia = buildCountry(basemap = basemap, elevation = elevation)
        val payloads = mapOf(basemapEntry(slovenia, basemap), elevationEntry(slovenia, elevation))
        val harness = createHarness(slovenia, payloads, ioDispatcher)
        harness.installOnDisk(
            country = slovenia,
            hasDetail = false,
            hasElevation = true,
            basemap = basemap,
            elevation = elevation
        )

        val repo = harness.repository
        repo.start()
        repo.refreshCatalog()
        repo.setIncludesElevation(false)
        assertThat(repo.state.value.removal("SI")?.extras).containsExactly(OfflineCountryExtra.ELEVATION)

        var trimJob: kotlinx.coroutines.Job? = null
        ioDispatcher.onAfterNextDispatch = { trimJob?.cancel() }
        trimJob = launch(callerDispatcher) { repo.trimCountry("SI") }
        testScheduler.advanceUntilIdle()

        assertThat(repo.state.value.installed["SI"]?.hasElevation).isFalse()
        assertThat(repo.state.value.removal("SI")).isNull()
        val persisted = (harness.store.readIndex() as OfflineStoreList.Holding).items.single()
        assertThat(persisted.hasElevation).isFalse()
        val elevationFile = slovenia.files.first { it.role == OfflineFileRole.ELEVATION }
        assertThat(harness.store.fileFor(elevationFile).exists()).isFalse()

        repo.setIncludesElevation(true)
        assertThat(repo.state.value.addition("SI")?.extras).containsExactly(OfflineCountryExtra.ELEVATION)
        harness.archives.close()
    }

    @Test
    fun refusedSmallerRetryPreservesDroppedFileCleanupOnLaterRetry() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val basemap = sampleTileArchive(z = 14, payload = "si-z14")
        val detail = sampleTileArchive(z = 15, payload = "si-z15")
        val elevation = sampleTileArchive(z = 12, payload = "si-elev")
        val listed = buildCountry(basemap = basemap, detail = detail, elevation = elevation)
        val harness = createHarness(
            listed,
            mapOf(basemapEntry(listed, basemap), detailEntry(listed, detail), elevationEntry(listed, elevation)),
            dispatcher
        )
        harness.installOnDisk(listed, hasDetail = false, hasElevation = false, basemap = basemap)
        val repo = harness.repository
        repo.start()
        repo.refreshCatalog()
        repo.extendCountry("SI")

        harness.server.failingFileNames.add("SI-elevation-20261117.pmtiles")
        assertThat(repo.runScheduledDownloadStep("SI").result).isEqualTo(OfflineDownloadExecutionResult.FAILED)
        val detailFile = listed.files.first { it.role == OfflineFileRole.DETAIL }
        assertThat(harness.store.stagedFileFor(detailFile).isFile).isTrue()

        // Turn Extra Detail off and retry while Battery Saver refuses preflight.
        repo.setIncludesDetail(false)
        harness.policy.setPowerSave(true)
        repo.retryDownload("SI")
        assertThat(repo.state.value.downloads["SI"]?.failure).isEqualTo(OfflineDownloadFailure.CONSERVING)
        assertThat(repo.state.value.downloads["SI"]?.roles).containsExactly(OfflineFileRole.ELEVATION)
        assertThat(harness.store.stagedFileFor(detailFile).isFile).isTrue()

        // Once Battery Saver clears, the second retry shrinks pending.json and deletes the dropped Detail file.
        harness.server.failingFileNames.clear()
        harness.policy.setPowerSave(false)
        repo.retryDownload("SI")
        assertThat(repo.state.value.downloads["SI"]?.phase).isEqualTo(OfflineDownloadPhase.DOWNLOADING)
        assertThat(harness.store.stagedFileFor(detailFile).exists()).isFalse()
        val pendingOnDisk = (harness.store.readPending() as OfflineStoreList.Holding).items.single()
        assertThat(pendingOnDisk.roles).containsExactly(OfflineFileRole.ELEVATION)
        harness.archives.close()
    }

    @Test
    fun cancelAfterRefusedSmallerRetryDeletesDroppedStagedFile() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val basemap = sampleTileArchive(z = 14, payload = "si-z14")
        val detail = sampleTileArchive(z = 15, payload = "si-z15")
        val elevation = sampleTileArchive(z = 12, payload = "si-elev")
        val listed = buildCountry(basemap = basemap, detail = detail, elevation = elevation)
        val harness = createHarness(
            listed,
            mapOf(basemapEntry(listed, basemap), detailEntry(listed, detail), elevationEntry(listed, elevation)),
            dispatcher
        )
        harness.installOnDisk(listed, hasDetail = false, hasElevation = false, basemap = basemap)
        val repo = harness.repository
        repo.start()
        repo.refreshCatalog()
        repo.extendCountry("SI")

        harness.server.failingFileNames.add("SI-elevation-20261117.pmtiles")
        assertThat(repo.runScheduledDownloadStep("SI").result).isEqualTo(OfflineDownloadExecutionResult.FAILED)
        val detailFile = listed.files.first { it.role == OfflineFileRole.DETAIL }

        repo.setIncludesDetail(false)
        harness.policy.setPowerSave(true)
        repo.retryDownload("SI")
        assertThat(repo.state.value.downloads["SI"]?.roles).containsExactly(OfflineFileRole.ELEVATION)

        repo.cancelDownload("SI")
        assertThat(repo.state.value.downloads).isEmpty()
        assertThat(harness.store.stagedFileFor(detailFile).exists()).isFalse()
        assertThat((harness.store.readPending() as OfflineStoreList.Holding).items).isEmpty()
        harness.archives.close()
    }

    @Test
    fun staleRecoveryVerificationIgnoresReplacementAttemptWithSameBuildAndRoles() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val basemap = sampleTileArchive(z = 14, payload = "si-z14")
        val detail = sampleTileArchive(z = 15, payload = "si-z15")
        val listed = buildCountry(basemap = basemap, detail = detail)
        val harness = createHarness(
            listed,
            mapOf(basemapEntry(listed, basemap), detailEntry(listed, detail)),
            dispatcher
        )
        harness.installOnDisk(listed, hasDetail = false, hasElevation = false, basemap = basemap)
        val detailFile = listed.files.first { it.role == OfflineFileRole.DETAIL }
        harness.store.stagedFileFor(detailFile).writeBytes(detail)
        harness.store.writePending(listOf(PendingCountryDownload(listed, listOf(OfflineFileRole.DETAIL))))

        val verified = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        harness.executor.verifyFile = { file, staged ->
            val whole = OfflineCountryDigest.isWhole(file, staged)
            verified.complete(Unit)
            release.await()
            whole
        }

        val repo = harness.repository
        repo.refreshCatalog()
        val startJob = launch(dispatcher) { repo.start() }
        verified.await()

        // Cancel recovery and queue a brand-new addition for the exact same country, build, and roles.
        repo.cancelDownload("SI")
        assertThat(harness.store.stagedFileFor(detailFile).exists()).isFalse()
        repo.extendCountry("SI")
        val replacementAttemptId = requireNotNull(repo.state.value.downloads["SI"]).attemptId

        release.complete(Unit)
        startJob.join()

        val live = requireNotNull(repo.state.value.downloads["SI"])
        assertThat(live.attemptId).isEqualTo(replacementAttemptId)
        assertThat(live.phase).isEqualTo(OfflineDownloadPhase.DOWNLOADING)
        assertThat(live.failure).isNull()

        harness.executor.verifyFile = { file, staged -> OfflineCountryDigest.isWhole(file, staged) }
        assertThat(repo.runScheduledDownloadStep("SI").result).isEqualTo(OfflineDownloadExecutionResult.COMPLETED)
        assertThat(repo.state.value.installed["SI"]?.hasDetail).isTrue()
        harness.archives.close()
    }

    @Test
    fun staleFailedVerificationDoesNotDeleteOrDamageReplacementAttempt() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val basemap = sampleTileArchive(z = 14, payload = "si-z14")
        val detail = sampleTileArchive(z = 15, payload = "si-z15")
        val listed = buildCountry(basemap = basemap, detail = detail)
        val harness = createHarness(
            listed,
            mapOf(basemapEntry(listed, basemap), detailEntry(listed, detail)),
            dispatcher
        )
        harness.installOnDisk(listed, hasDetail = false, hasElevation = false, basemap = basemap)
        val detailFile = listed.files.first { it.role == OfflineFileRole.DETAIL }
        harness.store.stagedFileFor(detailFile).writeBytes(detail)
        harness.store.writePending(listOf(PendingCountryDownload(listed, listOf(OfflineFileRole.DETAIL))))

        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        harness.executor.verifyFile = { _, _ ->
            entered.complete(Unit)
            release.await()
            false
        }

        val repo = harness.repository
        repo.refreshCatalog()
        val startJob = launch(dispatcher) { repo.start() }
        entered.await()

        repo.cancelDownload("SI")
        repo.extendCountry("SI")
        harness.store.stagedFileFor(detailFile).writeBytes(detail)

        release.complete(Unit)
        startJob.join()

        assertThat(repo.state.value.downloads["SI"]?.phase).isEqualTo(OfflineDownloadPhase.DOWNLOADING)
        assertThat(repo.state.value.downloads["SI"]?.failure).isNull()
        assertThat(harness.store.stagedFileFor(detailFile).isFile).isTrue()
        harness.archives.close()
    }

    private fun sampleTileArchive(z: Int, payload: String): ByteArray = PMTilesWriter.buildArchive(
        tiles = listOf(PMTilesWriter.TileSpec(z = z, x = 8, y = 5, payload = payload.encodeToByteArray()))
    )

    private fun basemapEntry(country: OfflineCountry, bytes: ByteArray): Pair<String, ByteArray> =
        country.files.first { it.role == OfflineFileRole.BASEMAP }.fileName to bytes

    private fun detailEntry(country: OfflineCountry, bytes: ByteArray): Pair<String, ByteArray> =
        country.files.first { it.role == OfflineFileRole.DETAIL }.fileName to bytes

    private fun elevationEntry(country: OfflineCountry, bytes: ByteArray): Pair<String, ByteArray> =
        country.files.first { it.role == OfflineFileRole.ELEVATION }.fileName to bytes

    private fun buildCountry(
        id: String = "SI",
        build: String = "20261117",
        basemap: ByteArray,
        detail: ByteArray? = null,
        elevation: ByteArray? = null
    ): OfflineCountry {
        val files = buildList {
            add(countryFile(OfflineFileRole.BASEMAP, "countries/$id-$build.pmtiles", basemap, 0, 14))
            if (detail != null) {
                add(countryFile(OfflineFileRole.DETAIL, "countries/$id-detail-$build.pmtiles", detail, 15, 15))
            }
            if (elevation != null) {
                add(
                    countryFile(OfflineFileRole.ELEVATION, "countries/$id-elevation-$build.pmtiles", elevation, 12, 12)
                )
            }
        }
        return OfflineCountry(
            id = id,
            build = build,
            schema = 4,
            bounds = OfflineBounds(13.6, 45.45, 16.6, 46.85),
            files = files
        )
    }

    private fun countryFile(
        role: OfflineFileRole,
        path: String,
        bytes: ByteArray,
        minZoom: Int,
        maxZoom: Int
    ): OfflineCountryFile = OfflineCountryFile(
        role = role,
        path = path,
        byteCount = bytes.size.toLong(),
        sha256 = OfflineCountryDigest.sha256Hex(bytes),
        minimumZoom = minZoom,
        maximumZoom = maxZoom
    )

    private fun createHarness(
        country: OfflineCountry,
        payloads: Map<String, ByteArray>,
        dispatcher: CoroutineDispatcher
    ): Harness = createHarness(listOf(country), payloads, dispatcher)

    private fun createHarness(
        countries: List<OfflineCountry>,
        payloads: Map<String, ByteArray>,
        dispatcher: CoroutineDispatcher
    ): Harness = Harness(
        store = OfflineCountryStore(File(tempFolder.root, "OfflineCountries")),
        server = StubServer(OfflineCountryManifest(1, countries), payloads, dispatcher),
        scheduler = RecordingScheduler(),
        policy = MutablePolicy(),
        settingsRepo = InMemorySettingsRepo(),
        archives = OfflineCountryArchives(),
        clock = TestClock(100_000L),
        dispatcher = dispatcher
    )

    /**
     * [runTest] with one [GatedDispatcher] that hands back every held dispatch when the body ends, so a
     * regression fails its assertion instead of hanging on a coroutine that can never be resumed.
     */
    private fun runGatedTest(body: suspend TestScope.(GatedDispatcher) -> Unit): TestResult = runTest {
        val gate = GatedDispatcher(StandardTestDispatcher(testScheduler))
        try {
            body(gate)
        } finally {
            gate.holdAll = false
            gate.holdNextDispatch = false
            gate.releaseAll()
        }
    }

    /** Meddles with the disk work alone: as in the app, the application's scope runs on another dispatcher. */
    private abstract class DiskDispatcher(val delegate: CoroutineDispatcher) : CoroutineDispatcher()

    private class GatedDispatcher(delegate: CoroutineDispatcher) : DiskDispatcher(delegate) {
        var holdNextDispatch = false
        var holdAll = false
        private val held = ArrayDeque<Pair<CoroutineContext, Runnable>>()
        val heldCount: Int
            get() = held.size

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            if (holdAll || holdNextDispatch) {
                holdNextDispatch = false
                held.addLast(context to block)
            } else {
                delegate.dispatch(context, block)
            }
        }

        fun releaseNext() {
            val (ctx, block) = held.removeFirst()
            delegate.dispatch(ctx, block)
        }

        fun releaseAll() {
            while (held.isNotEmpty()) {
                val (ctx, block) = held.removeFirst()
                delegate.dispatch(ctx, block)
            }
        }
    }

    private class InterceptingDispatcher(delegate: CoroutineDispatcher) : DiskDispatcher(delegate) {
        var onAfterNextDispatch: (() -> Unit)? = null

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            delegate.dispatch(context) {
                block.run()
                val callback = onAfterNextDispatch
                if (callback != null) {
                    onAfterNextDispatch = null
                    callback()
                }
            }
        }
    }

    private class Harness(
        val store: OfflineCountryStore,
        val server: StubServer,
        val scheduler: RecordingScheduler,
        val policy: MutablePolicy,
        val settingsRepo: InMemorySettingsRepo,
        val archives: OfflineCountryArchives,
        val clock: TestClock,
        val dispatcher: CoroutineDispatcher
    ) {
        val executor = OfflineCountryDownloadExecutor(store, server, policy, clock, dispatcher)
        val repository = newRepository()

        fun newRepository(): DefaultOfflineCountryRepository = DefaultOfflineCountryRepository(
            store = store,
            server = server,
            scheduler = scheduler,
            tileNetworkPolicy = policy,
            userSettingsRepository = settingsRepo,
            executor = executor,
            reconciler = OfflineCountryReconciler(
                store = store,
                archives = archives,
                launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
                ioDispatcher = dispatcher
            ),
            applicationScope = CoroutineScope((dispatcher as? DiskDispatcher)?.delegate ?: dispatcher),
            ioDispatcher = dispatcher
        )

        fun installOnDisk(
            country: OfflineCountry,
            hasDetail: Boolean,
            hasElevation: Boolean,
            basemap: ByteArray,
            elevation: ByteArray? = null
        ) {
            store.prepare()
            store.fileFor(country.files.first { it.role == OfflineFileRole.BASEMAP }).writeBytes(basemap)
            if (elevation != null) {
                store.fileFor(country.files.first { it.role == OfflineFileRole.ELEVATION }).writeBytes(elevation)
            }
            store.writeInstalled(
                listOf(
                    InstalledCountryRecord(
                        country = country,
                        installedAtEpochMillis = 1_000L,
                        hasDetail = hasDetail,
                        hasElevation = hasElevation
                    )
                )
            )
        }
    }

    private class StubServer(
        var manifest: OfflineCountryManifest,
        private val payloads: Map<String, ByteArray>,
        private val ioDispatcher: CoroutineDispatcher
    ) : OfflineCountryServer {
        val failingFileNames = mutableSetOf<String>()
        var onMidChunk: (() -> Unit)? = null
        var transferCount = 0
            private set

        override suspend fun fetchManifest(): OfflineCountryManifest = manifest

        override fun fileUrl(file: OfflineCountryFile): String =
            "https://tiles.openhikes.app/countries/${file.fileName}"

        override suspend fun downloadFile(
            file: OfflineCountryFile,
            partialFile: File,
            destinationFile: File,
            maxBytesToTransfer: Long?,
            shouldContinue: () -> Boolean,
            onProgress: (Long) -> Unit
        ): OfflineFileTransferStatus = withContext(ioDispatcher) {
            transferCount++
            if (file.fileName in failingFileNames) throw IOException("Simulated failure for ${file.fileName}")
            val bytes = payloads.getValue(file.fileName)
            partialFile.parentFile?.mkdirs()
            val existing = if (partialFile.isFile) partialFile.length().toInt().coerceAtMost(bytes.size) else 0
            val budget = maxBytesToTransfer?.toInt()?.coerceAtLeast(1) ?: (bytes.size - existing)
            val targetEnd = (existing + budget).coerceAtMost(bytes.size)
            var cursor = existing
            while (cursor < targetEnd) {
                if (!shouldContinue()) return@withContext OfflineFileTransferStatus.INTERRUPTED
                val nextCursor = (cursor + 32).coerceAtMost(targetEnd)
                partialFile.appendBytes(bytes.copyOfRange(cursor, nextCursor))
                cursor = nextCursor
                onProgress(cursor.toLong())
                onMidChunk?.invoke()
            }
            if (cursor < bytes.size) {
                OfflineFileTransferStatus.PARTIAL_SLICE
            } else {
                destinationFile.parentFile?.mkdirs()
                destinationFile.delete()
                partialFile.renameTo(destinationFile)
                OfflineFileTransferStatus.COMPLETE
            }
        }
    }

    private class RecordingScheduler : OfflineCountryDownloadScheduler {
        val enqueuedIds = mutableListOf<String>()
        val continuedIds = mutableListOf<String>()
        val cancelledIds = mutableListOf<String>()
        private val workStates = mutableMapOf<String, OfflineDownloadWorkState>()

        override suspend fun enqueue(countryId: String): OfflineDownloadEnqueueResult {
            enqueuedIds.add(countryId)
            workStates[countryId] = OfflineDownloadWorkState.ENQUEUED
            return OfflineDownloadEnqueueResult.ENQUEUED
        }

        override suspend fun enqueueContinuation(
            countryId: String,
            delayMillis: Long,
            tryAtEpochMillis: Long?
        ): OfflineDownloadEnqueueResult {
            continuedIds.add(countryId)
            workStates[countryId] = OfflineDownloadWorkState.ENQUEUED
            return OfflineDownloadEnqueueResult.ENQUEUED
        }

        override suspend fun workState(countryId: String): OfflineDownloadWorkState =
            workStates[countryId] ?: OfflineDownloadWorkState.MISSING

        override suspend fun cancel(countryId: String) {
            cancelledIds.add(countryId)
            workStates[countryId] = OfflineDownloadWorkState.CANCELLED
        }
    }

    private class MutablePolicy : TileNetworkPolicy {
        private val conditionsFlow = MutableStateFlow(
            TileNetworkConditions(
                isOnline = true,
                isMetered = false,
                isDataSaverEnabled = false,
                isPowerSaveMode = false,
                thermalSeverity = ThermalSeverity.NOMINAL
            )
        )
        override val conditions: StateFlow<TileNetworkConditions> = conditionsFlow.asStateFlow()
        override val allowsInteractiveRequests: StateFlow<Boolean> = MutableStateFlow(true)
        fun setPowerSave(enabled: Boolean) {
            conditionsFlow.update { it.copy(isPowerSaveMode = enabled) }
        }

        fun setThermalSeverity(severity: ThermalSeverity) {
            conditionsFlow.update { it.copy(thermalSeverity = severity) }
        }

        fun setMetered(enabled: Boolean) {
            conditionsFlow.update { it.copy(isMetered = enabled) }
        }

        override fun decide(purpose: TileNetworkPurpose): TileNetworkDecision =
            TileNetworkPolicyEvaluator.evaluate(purpose, conditionsFlow.value)
    }

    private class InMemorySettingsRepo : UserSettingsRepository {
        private val state = MutableStateFlow(UserSettings())
        override val userSettings: Flow<UserSettings> = state.asStateFlow()
        override suspend fun setShowsHikingRoutes(enabled: Boolean) =
            state.update { it.copy(showsHikingRoutes = enabled) }

        override suspend fun setAutoPauseEnabled(enabled: Boolean) =
            state.update { it.copy(autoPauseEnabled = enabled) }

        override suspend fun setHikeRemindersEnabled(enabled: Boolean) =
            state.update { it.copy(hikeRemindersEnabled = enabled) }

        override suspend fun setLiveUpdatesEnabled(enabled: Boolean) =
            state.update { it.copy(liveUpdatesEnabled = enabled) }

        override suspend fun setKeepScreenAwake(enabled: Boolean) = state.update { it.copy(keepScreenAwake = enabled) }
        override suspend fun setAutoSaveTilesEnabled(enabled: Boolean) =
            state.update { it.copy(autoSaveTilesEnabled = enabled) }

        override suspend fun setSavePhotosToLibrary(enabled: Boolean) =
            state.update { it.copy(savePhotosToLibrary = enabled) }

        override suspend fun setSavesHikesToHealthConnect(enabled: Boolean) =
            state.update { it.copy(savesHikesToHealthConnect = enabled) }

        override suspend fun setBackgroundTrailTrackingEnabled(enabled: Boolean) =
            state.update { it.copy(backgroundTrailTrackingEnabled = enabled) }

        override suspend fun setCommonsPhotosEnabled(enabled: Boolean) =
            state.update { it.copy(commonsPhotosEnabled = enabled) }

        override suspend fun setMapStyleId(styleId: String) = state.update { it.copy(mapStyleId = styleId) }
        override suspend fun useOpenHikesMap() = Unit
        override suspend fun setOfflineCountriesExtraDetail(enabled: Boolean) =
            state.update { it.copy(offlineCountriesExtraDetail = enabled) }

        override suspend fun setOfflineCountriesElevationData(enabled: Boolean) =
            state.update { it.copy(offlineCountriesElevationData = enabled) }

        override suspend fun setJunctionWarningsEnabled(enabled: Boolean) =
            state.update { it.copy(junctionWarningsEnabled = enabled) }

        override suspend fun setShowsPlacePins(enabled: Boolean) = state.update { it.copy(showsPlacePins = enabled) }
        override suspend fun setPlaceSymbolVisible(symbol: TrailPlaceSymbol, visible: Boolean) = Unit
        override suspend fun setTrailPhotosShown(shown: Boolean) = Unit

        override suspend fun setMotionAccessAsked(asked: Boolean) = Unit
        override suspend fun setMotionDisclosureAccepted(version: Int) = Unit
        override suspend fun setNotificationsDeclined(declined: Boolean) = Unit
        override suspend fun setHikeListSort(sort: HikeListSort) = state.update { it.copy(hikeListSort = sort) }
        override suspend fun setRouteColoring(coloring: RouteColoring) =
            state.update { it.copy(routeColoring = coloring) }

        override suspend fun setWalkShareLayout(layout: app.openhikes.core.model.WalkShareLayout) =
            state.update { it.copy(walkShareLayout = layout) }
    }
}
