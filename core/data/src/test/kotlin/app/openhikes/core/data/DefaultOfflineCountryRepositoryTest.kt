package app.openhikes.core.data

import app.openhikes.core.common.offline.OfflineCountryDigest
import app.openhikes.core.common.offline.OfflineCountryStore
import app.openhikes.core.common.offline.OfflineStoreList
import app.openhikes.core.common.pmtiles.PMTilesWriter
import app.openhikes.core.model.OfflineBounds
import app.openhikes.core.model.OfflineCountry
import app.openhikes.core.model.OfflineCountryFile
import app.openhikes.core.model.OfflineCountryManifest
import app.openhikes.core.model.OfflineDownloadFailure
import app.openhikes.core.model.OfflineDownloadPhase
import app.openhikes.core.model.OfflineFileRole
import app.openhikes.core.model.OfflineHoldingsState
import app.openhikes.core.model.OfflineListPhase
import app.openhikes.core.model.PendingCountryDownload
import app.openhikes.core.model.ThermalSeverity
import app.openhikes.core.model.TileAddress
import app.openhikes.core.model.TileNetworkConditions
import app.openhikes.core.model.TileNetworkDecision
import app.openhikes.core.model.TileNetworkPolicyEvaluator
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.model.UserSettings
import app.openhikes.core.network.OfflineCountryServer
import app.openhikes.core.network.OfflineFileTransferStatus
import app.openhikes.core.network.TileNetworkPolicy
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.SerializationException
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class DefaultOfflineCountryRepositoryTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun downloadsVerifiesSha256InstallsServesExactZoomTilesTogglesDetailAndDeletes() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val basemapTile = "austria-z14-mvt".encodeToByteArray()
        val detailTile = "austria-z15-mvt".encodeToByteArray()
        val basemapArchive = PMTilesWriter.buildArchive(
            tiles = listOf(PMTilesWriter.TileSpec(z = 14, x = 8_770, y = 5_710, payload = basemapTile))
        )
        val detailArchive = PMTilesWriter.buildArchive(
            tiles = listOf(PMTilesWriter.TileSpec(z = 15, x = 17_540, y = 11_420, payload = detailTile))
        )
        val austria = buildCountry("AT", "20261117", basemapArchive, detailArchive)
        val server = InMemoryCountryServer(
            manifest = OfflineCountryManifest(version = 1, countries = listOf(austria)),
            payloads = mapOf("AT-20261117.pmtiles" to basemapArchive, "AT-detail-20261117.pmtiles" to detailArchive)
        )
        val harness = createHarness(server, dispatcher)
        val repo = harness.repository

        repo.refreshCatalog()
        repo.downloadCountry("AT")
        assertThat(harness.scheduler.enqueuedIds).containsExactly("AT")
        assertThat(repo.runScheduledDownload("AT")).isEqualTo(OfflineDownloadExecutionResult.COMPLETED)
        assertThat(harness.archives.maximumBasemapZoom.value).isEqualTo(15)
        assertThat(harness.archives.readBasemapTile(TileAddress(14, 8_770, 5_710))).isEqualTo(basemapTile)
        assertThat(harness.archives.readBasemapTile(TileAddress(15, 17_540, 11_420))).isEqualTo(detailTile)

        // Turning Extra Detail OFF leaves Austria intact and offers removal; tapping trim strips z15.
        repo.setIncludesDetail(false)
        assertThat(repo.state.value.installed["AT"]?.hasDetail).isTrue()
        assertThat(repo.state.value.removal("AT")?.extras)
            .containsExactly(app.openhikes.core.model.OfflineCountryExtra.DETAIL)
        repo.trimCountry("AT")
        assertThat(repo.state.value.installed["AT"]?.hasDetail).isFalse()
        assertThat(repo.state.value.removal("AT")).isNull()
        assertThat(harness.archives.maximumBasemapZoom.value).isEqualTo(14)
        assertThat(harness.archives.readBasemapTile(TileAddress(14, 8_770, 5_710))).isEqualTo(basemapTile)
        assertThat(harness.archives.readBasemapTile(TileAddress(15, 17_540, 11_420))).isNull()
        assertThat(harness.archives.readBasemapTile(TileAddress(15, 17_541, 11_420))).isNull()

        // Turning Extra Detail back ON starts nothing unasked; extend queues detail-only; deleting clears everything.
        repo.setIncludesDetail(true)
        assertThat(repo.state.value.downloads).isEmpty()
        assertThat(repo.state.value.addition("AT")?.extras)
            .containsExactly(app.openhikes.core.model.OfflineCountryExtra.DETAIL)
        repo.extendCountry("AT")
        assertThat(repo.state.value.downloads["AT"]?.roles).containsExactly(OfflineFileRole.DETAIL)
        repo.deleteCountry("AT")
        assertThat(repo.state.value.installed).isEmpty()
        assertThat(repo.state.value.downloads).isEmpty()
        assertThat(harness.store.fileFor(austria.files.first { it.role == OfflineFileRole.BASEMAP }).exists()).isFalse()
        harness.archives.close()
    }

    @Test
    fun rejectsCorruptSha256RefusesUnderBatterySaverAndPreservesUnreadableIndexWithoutSweeping() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val validArchive = buildSampleArchive(z = 4, x = 8, y = 5, payload = "ok")
        val deTileAddress = TileAddress(z = 14, x = 8_776, y = 5_754)
        val deTilePayload = "germany-z14-mvt".encodeToByteArray()
        val deArchive = buildSampleArchive(deTileAddress.z, deTileAddress.x, deTileAddress.y, "germany-z14-mvt")
        val germany = buildCountry("DE", "20261117", deArchive, deArchive)
        val austria = buildCountry("AT", "20261117", validArchive, validArchive)
        val server = InMemoryCountryServer(
            manifest = OfflineCountryManifest(version = 1, countries = listOf(austria, germany)),
            payloads = mapOf(
                "AT-20261117.pmtiles" to "tampered-bytes".encodeToByteArray(),
                "AT-detail-20261117.pmtiles" to validArchive,
                "DE-20261117.pmtiles" to deArchive,
                "DE-detail-20261117.pmtiles" to deArchive
            )
        )
        val harness = createHarness(server, dispatcher)
        val repo = harness.repository
        repo.refreshCatalog()

        assertBatterySaverWifiAndDamagedSha256Rejections(harness, austria)
        repo.downloadCountry("DE")
        assertThat(repo.runScheduledDownload("DE")).isEqualTo(OfflineDownloadExecutionResult.COMPLETED)
        val validIndexJson = harness.store.indexFile.readText()
        harness.archives.close()

        val preservedArchive = harness.store.fileFor(germany.files.first { it.role == OfflineFileRole.BASEMAP })
        harness.store.indexFile.writeText("{corrupt-json")
        server.nextManifestError = IOException("No signal")
        val fetchesBefore = server.manifestFetchCount
        val freshRepo = harness.newRepository()
        repeat(2) {
            freshRepo.start()
            freshRepo.refreshCatalog()
            assertThat(freshRepo.state.value.holdings).isEqualTo(OfflineHoldingsState.UNREADABLE)
            assertThat(freshRepo.state.value.isAvailable).isFalse()
            assertThat(freshRepo.state.value.isPrepared).isFalse()
        }
        assertThat(server.manifestFetchCount).isEqualTo(fetchesBefore)
        assertThat(preservedArchive.isFile).isTrue()
        assertThat(harness.archives.readBasemapTile(deTileAddress)).isNull()

        harness.store.indexFile.writeText(validIndexJson)
        freshRepo.start()
        assertThat(freshRepo.state.value.holdings).isEqualTo(OfflineHoldingsState.READY)
        assertThat(freshRepo.state.value.isAvailable).isTrue()
        assertThat(freshRepo.state.value.isPrepared).isTrue()
        assertThat(freshRepo.state.value.installed.keys).containsExactly("DE")
        assertThat(harness.archives.readBasemapTile(deTileAddress)).isEqualTo(deTilePayload)
        harness.archives.close()
    }

    @Test
    fun unreadablePendingListPreservesFilesAndIndexThenReconcilesOnceAndServesTileOffline() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val deTileAddress = TileAddress(z = 14, x = 8_776, y = 5_754)
        val deTilePayload = "germany-z14-mvt".encodeToByteArray()
        val deArchive = buildSampleArchive(deTileAddress.z, deTileAddress.x, deTileAddress.y, "germany-z14-mvt")
        val siArchive = buildSampleArchive(z = 14, x = 8_852, y = 5_824, payload = "slovenia-z14")
        val germany = buildCountry("DE", "20261117", deArchive, deArchive)
        val slovenia = buildCountry("SI", "20261117", siArchive, siArchive)
        val server = InMemoryCountryServer(OfflineCountryManifest(1, listOf(germany, slovenia)), emptyMap())
        val harness = createHarness(server, dispatcher)
        harness.installCountryWithStagedPending(
            installed = germany,
            pending = slovenia,
            basemap = deArchive,
            staged = siArchive
        )
        val validPendingJson = harness.store.pendingFile.readText()
        val validIndexJson = harness.store.indexFile.readText()

        harness.store.pendingFile.writeText("{corrupt-pending")
        server.nextManifestError = IOException("No signal")
        val repo = harness.newRepository()
        var verifyCount = 0
        harness.executor.verifyFile = { file, staged ->
            verifyCount += 1
            OfflineCountryDigest.isWhole(file, staged)
        }
        repeat(2) {
            repo.start()
            repo.ensurePrepared()
            repo.refreshCatalog()
            assertThat(repo.state.value.holdings).isEqualTo(OfflineHoldingsState.UNREADABLE)
            assertThat(repo.state.value.isAvailable).isFalse()
            assertThat(repo.state.value.isPrepared).isFalse()
            assertThat(repo.runScheduledDownload("SI")).isEqualTo(OfflineDownloadExecutionResult.RETRY_LATER)
        }
        assertMutationsWhileUnreadableChangeNothing(repo, pendingId = "SI", installedId = "DE")
        assertThat(verifyCount).isEqualTo(0)
        assertThat(harness.store.indexFile.readText()).isEqualTo(validIndexJson)
        assertThat(harness.store.pendingFile.readText()).isEqualTo("{corrupt-pending")
        assertThat(harness.store.fileFor(germany.files.first()).isFile).isTrue()
        assertThat(harness.store.stagedFileFor(slovenia.files.first()).isFile).isTrue()
        assertThat(harness.archives.readBasemapTile(deTileAddress)).isNull()

        harness.store.pendingFile.writeText(validPendingJson)
        // The square sources' passive reads never retry a failed read on their own.
        repo.ensurePrepared()
        assertThat(repo.state.value.holdings).isEqualTo(OfflineHoldingsState.UNREADABLE)
        assertThat(harness.archives.readBasemapTile(deTileAddress)).isNull()
        repo.start()
        repo.start()
        repo.ensurePrepared()
        assertThat(repo.state.value.holdings).isEqualTo(OfflineHoldingsState.READY)
        assertThat(repo.state.value.isAvailable).isTrue()
        assertThat(repo.state.value.isPrepared).isTrue()
        assertThat(repo.state.value.installed.keys).containsExactly("DE", "SI")
        assertThat(repo.state.value.downloads).isEmpty()
        assertThat(verifyCount).isEqualTo(2) // Two files for SI (BASEMAP + DETAIL), verified in a single reconcile.
        assertThat((harness.store.readPending() as OfflineStoreList.Holding).items).isEmpty()
        assertThat(harness.archives.readBasemapTile(deTileAddress)).isEqualTo(deTilePayload)
        assertThat(harness.archives.containsTile(deTileAddress)).isTrue()
        harness.archives.close()
    }

    @Test
    fun concurrentPreparationAfterUnreadableIndexReconcilesPendingWorkExactlyOnce() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val deTileAddress = TileAddress(z = 14, x = 8_776, y = 5_754)
        val deTilePayload = "germany-z14-mvt".encodeToByteArray()
        val deArchive = buildSampleArchive(deTileAddress.z, deTileAddress.x, deTileAddress.y, "germany-z14-mvt")
        val siArchive = buildSampleArchive(z = 14, x = 8_852, y = 5_824, payload = "slovenia-z14")
        val germany = buildCountry("DE", "20261117", deArchive, deArchive)
        val slovenia = buildCountry("SI", "20261117", siArchive, siArchive)
        val server = InMemoryCountryServer(OfflineCountryManifest(1, listOf(germany, slovenia)), emptyMap())
        val harness = createHarness(server, dispatcher)
        harness.installCountryWithStagedPending(
            installed = germany,
            pending = slovenia,
            basemap = deArchive,
            staged = siArchive
        )
        val validIndexJson = harness.store.indexFile.readText()

        harness.store.indexFile.writeText("{corrupt-index")
        val repo = harness.newRepository()
        repo.start()
        assertThat(repo.state.value.holdings).isEqualTo(OfflineHoldingsState.UNREADABLE)

        harness.store.indexFile.writeText(validIndexJson)
        server.nextManifestError = IOException("No signal")
        var verifyCount = 0
        harness.executor.verifyFile = { file, staged ->
            verifyCount += 1
            OfflineCountryDigest.isWhole(file, staged)
        }
        coroutineScope {
            listOf(
                async { repo.start() },
                async { repo.ensurePrepared() },
                async { repo.start() },
                async { repo.refreshCatalog() }
            ).awaitAll()
        }
        assertThat(repo.state.value.holdings).isEqualTo(OfflineHoldingsState.READY)
        assertThat(repo.state.value.isAvailable).isTrue()
        assertThat(repo.state.value.isPrepared).isTrue()
        assertThat(repo.state.value.installed.keys).containsExactly("DE", "SI")
        assertThat(repo.state.value.downloads).isEmpty()
        assertThat(verifyCount).isEqualTo(2) // BASEMAP + DETAIL verified once across all 4 concurrent callers.
        assertThat(harness.archives.readBasemapTile(deTileAddress)).isEqualTo(deTilePayload)
        harness.archives.close()
    }

    @Test
    fun concurrentInstallsPersistBothCountriesAtomicallyAndSurviveRestart() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val atArchive = buildSampleArchive(z = 4, x = 8, y = 5, payload = "at")
        val chArchive = buildSampleArchive(z = 4, x = 8, y = 5, payload = "ch")
        val austria = buildCountry("AT", "20261117", atArchive, atArchive)
        val switzerland = buildCountry("CH", "20261117", chArchive, chArchive)
        val server = InMemoryCountryServer(
            manifest = OfflineCountryManifest(version = 1, countries = listOf(austria, switzerland)),
            payloads = mapOf(
                "AT-20261117.pmtiles" to atArchive,
                "AT-detail-20261117.pmtiles" to atArchive,
                "CH-20261117.pmtiles" to chArchive,
                "CH-detail-20261117.pmtiles" to chArchive
            )
        )
        val harness = createHarness(server, dispatcher)
        val repo = harness.repository
        repo.refreshCatalog()
        repo.downloadCountry("AT")
        repo.downloadCountry("CH")

        val results = listOf(
            async { repo.runScheduledDownload("AT") },
            async { repo.runScheduledDownload("CH") }
        ).awaitAll()
        assertThat(results).containsExactly(
            OfflineDownloadExecutionResult.COMPLETED,
            OfflineDownloadExecutionResult.COMPLETED
        )

        val onDisk = harness.store.readIndex() as OfflineStoreList.Holding
        assertThat(onDisk.items.map { it.country.id }).containsExactly("AT", "CH")

        val restarted = harness.newRepository()
        restarted.start()
        assertThat(restarted.state.value.installed.keys).containsExactly("AT", "CH")
        assertThat(harness.store.fileFor(austria.files.first()).isFile).isTrue()
        assertThat(harness.store.fileFor(switzerland.files.first()).isFile).isTrue()
        harness.archives.close()
    }

    @Test
    fun coldStartedWorkerRecoversPendingJsonBeforeExecutingDownload() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val archive = buildSampleArchive(z = 4, x = 8, y = 5, payload = "cold-start")
        val austria = buildCountry("AT", "20261117", archive, archive)
        val server = InMemoryCountryServer(
            manifest = OfflineCountryManifest(version = 1, countries = listOf(austria)),
            payloads = mapOf("AT-20261117.pmtiles" to archive, "AT-detail-20261117.pmtiles" to archive)
        )
        val harness = createHarness(server, dispatcher)
        harness.repository.refreshCatalog()
        harness.repository.downloadCountry("AT")

        // Brand-new repository without calling start() mimics WorkManager starting a cold process.
        val coldRepo = harness.newRepository()
        val result = coldRepo.runScheduledDownload("AT")
        assertThat(result).isEqualTo(OfflineDownloadExecutionResult.COMPLETED)
        assertThat(coldRepo.state.value.installed.keys).containsExactly("AT")
        harness.archives.close()
    }

    @Test
    fun malformedCatalogErrorSetsFailedAndKeepsCachedCatalog() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val archive = buildSampleArchive(z = 4, x = 8, y = 5, payload = "cached")
        val austria = buildCountry("AT", "20261117", archive, archive)
        val server = InMemoryCountryServer(
            manifest = OfflineCountryManifest(version = 1, countries = listOf(austria)),
            payloads = emptyMap()
        )
        val harness = createHarness(server, dispatcher)
        harness.repository.refreshCatalog()
        assertThat(harness.repository.state.value.offered).containsExactly(austria)

        server.nextManifestError = SerializationException("Truncated JSON")
        harness.repository.refreshCatalog()
        assertThat(harness.repository.state.value.listPhase).isEqualTo(OfflineListPhase.FAILED)
        assertThat(harness.repository.state.value.offered).containsExactly(austria)
        harness.archives.close()
    }

    @Test
    fun failedRefreshPreservesInstalledCountryAndLoadsUpdatesAfterRetry() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val basemapTile = "austria-z14-mvt".encodeToByteArray()
        val basemapArchive = PMTilesWriter.buildArchive(
            tiles = listOf(PMTilesWriter.TileSpec(z = 14, x = 8_770, y = 5_710, payload = basemapTile))
        )
        val detailArchive = buildSampleArchive(z = 15, x = 17_540, y = 11_420, payload = "detail")
        val austriaOld = buildCountry("AT", "20261117", basemapArchive, detailArchive)
        val austriaNew = buildCountry("AT", "20261126", basemapArchive, detailArchive)
        val switzerland = buildCountry("CH", "20261126", basemapArchive, detailArchive)
        val server = InMemoryCountryServer(
            manifest = OfflineCountryManifest(version = 1, countries = listOf(austriaOld)),
            payloads = mapOf(
                "AT-20261117.pmtiles" to basemapArchive,
                "AT-detail-20261117.pmtiles" to detailArchive
            )
        )
        val harness = createHarness(server, dispatcher)
        harness.repository.refreshCatalog()
        harness.repository.downloadCountry("AT")
        assertThat(harness.repository.runScheduledDownload("AT")).isEqualTo(OfflineDownloadExecutionResult.COMPLETED)

        // Simulate reopening Offline Maps when the manifest host is unreachable.
        server.nextManifestError = IOException("Host unreachable")
        val reopenedRepo = harness.newRepository()
        reopenedRepo.refreshCatalog()
        assertThat(reopenedRepo.state.value.listPhase).isEqualTo(OfflineListPhase.FAILED)
        assertThat(reopenedRepo.state.value.installed.keys).containsExactly("AT")
        assertThat(reopenedRepo.state.value.offered).containsExactly(austriaOld)
        assertThat(harness.archives.readBasemapTile(TileAddress(14, 8_770, 5_710))).isEqualTo(basemapTile)

        // Restore connection with an update for Austria and a newly added country.
        server.manifest = OfflineCountryManifest(version = 1, countries = listOf(austriaNew, switzerland))
        reopenedRepo.refreshCatalog()
        assertThat(reopenedRepo.state.value.listPhase).isEqualTo(OfflineListPhase.LOADED)
        assertThat(reopenedRepo.state.value.offered).containsExactly(austriaNew, switzerland).inOrder()
        assertThat(reopenedRepo.state.value.hasUpdate(austriaNew)).isTrue()
        assertThat(reopenedRepo.state.value.installed.keys).containsExactly("AT")
        harness.archives.close()
    }

    @Test
    fun boundedSlicesReturnContinueSliceAndBatterySaverPausesMidFileThenResumesFromPartial() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val largeArchive = buildSampleArchive(z = 4, x = 8, y = 5, payload = "a".repeat(2_048))
        val austria = buildCountry("AT", "20261117", largeArchive, largeArchive)
        val server = InMemoryCountryServer(
            manifest = OfflineCountryManifest(version = 1, countries = listOf(austria)),
            payloads = mapOf("AT-20261117.pmtiles" to largeArchive, "AT-detail-20261117.pmtiles" to largeArchive)
        )
        val harness = createHarness(server, dispatcher)
        harness.executor.maxAttemptBytes = 64L
        harness.repository.refreshCatalog()
        harness.repository.downloadCountry("AT")

        // First slice stops cleanly at 64 bytes and asks worker to continue without backoff.
        assertThat(
            harness.repository.runScheduledDownload("AT")
        ).isEqualTo(OfflineDownloadExecutionResult.CONTINUE_SLICE)
        val partialFile = harness.store.partialFileFor(austria.files.first())
        assertThat(partialFile.length()).isEqualTo(64L)
        assertThat(harness.repository.state.value.downloads["AT"]?.phase).isEqualTo(OfflineDownloadPhase.DOWNLOADING)

        // Flipping Battery Saver mid-stream pauses the download, keeping its partial bytes, and asks
        // WorkManager to retry rather than ending the attempt as failed.
        harness.executor.maxAttemptBytes = OfflineCountryDownloadExecutor.DEFAULT_MAX_ATTEMPT_BYTES
        server.onMidChunk = {
            harness.networkPolicy.update(TileNetworkConditions(isOnline = true, isPowerSaveMode = true))
        }
        assertThat(
            harness.repository.runScheduledDownload("AT")
        ).isEqualTo(OfflineDownloadExecutionResult.RETRY_LATER)
        val paused = harness.repository.state.value.downloads.getValue("AT")
        assertThat(paused.phase).isEqualTo(OfflineDownloadPhase.PAUSED_CONSERVING)
        assertThat(paused.failure).isNull()
        assertThat(paused.inFlightRoles).isEmpty()
        assertThat(paused.writtenBytes).isAtLeast(64L)
        assertThat(partialFile.isFile).isTrue()
        assertThat(partialFile.length()).isAtLeast(64L)

        // A retry while Battery Saver is still on stays paused without touching the partial file.
        server.onMidChunk = null
        val pausedLength = partialFile.length()
        assertThat(
            harness.repository.runScheduledDownload("AT")
        ).isEqualTo(OfflineDownloadExecutionResult.RETRY_LATER)
        assertThat(partialFile.length()).isEqualTo(pausedLength)

        // Reopening the app during WorkManager's backoff still shows the pause, not a failure to retry.
        val relaunched = harness.newRepository()
        relaunched.start()
        val restored = relaunched.state.value.downloads.getValue("AT")
        assertThat(restored.phase).isEqualTo(OfflineDownloadPhase.PAUSED_CONSERVING)
        assertThat(restored.failure).isNull()
        // Try Again is no answer for a pause: it neither cancels the scheduled retry nor fails preflight.
        relaunched.retryDownload("AT")
        assertThat(relaunched.state.value.downloads.getValue("AT").phase)
            .isEqualTo(OfflineDownloadPhase.PAUSED_CONSERVING)
        assertThat(harness.scheduler.cancelledIds).isEmpty()

        // Once Battery Saver is off, the scheduled retry resumes from the partial file with no Try Again.
        harness.networkPolicy.update(TileNetworkConditions(isOnline = true, isPowerSaveMode = false))
        assertThat(relaunched.runScheduledDownload("AT")).isEqualTo(OfflineDownloadExecutionResult.COMPLETED)
        assertThat(relaunched.state.value.installed.keys).containsExactly("AT")
        assertThat(relaunched.state.value.downloads).isEmpty()
        harness.archives.close()
    }

    @Test
    fun queuedDownloadWaitsUnderBatterySaverWithoutTransferringAndStartsWhenItTurnsOff() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val archive = buildSampleArchive(z = 4, x = 8, y = 5, payload = "queued")
        val austria = buildCountry("AT", "20261117", archive, archive)
        val server = InMemoryCountryServer(
            manifest = OfflineCountryManifest(version = 1, countries = listOf(austria)),
            payloads = mapOf("AT-20261117.pmtiles" to archive, "AT-detail-20261117.pmtiles" to archive)
        )
        val harness = createHarness(server, dispatcher)
        harness.repository.refreshCatalog()
        harness.networkPolicy.update(TileNetworkConditions(isOnline = true, isMetered = true))
        harness.repository.downloadCountry("AT")
        assertThat(harness.repository.state.value.downloads["AT"]?.phase)
            .isEqualTo(OfflineDownloadPhase.WAITING_FOR_WIFI)

        // Wi-Fi arrives while Battery Saver is on: the queued download pauses instead of failing.
        harness.networkPolicy.update(TileNetworkConditions(isOnline = true, isPowerSaveMode = true))
        assertThat(
            harness.repository.runScheduledDownload("AT")
        ).isEqualTo(OfflineDownloadExecutionResult.RETRY_LATER)
        assertThat(harness.repository.state.value.downloads["AT"]?.phase)
            .isEqualTo(OfflineDownloadPhase.PAUSED_CONSERVING)
        assertThat(server.transferCount).isEqualTo(0)

        harness.networkPolicy.update(TileNetworkConditions(isOnline = true, isPowerSaveMode = false))
        assertThat(harness.repository.runScheduledDownload("AT")).isEqualTo(OfflineDownloadExecutionResult.COMPLETED)
        assertThat(harness.repository.state.value.installed.keys).containsExactly("AT")
        harness.archives.close()
    }

    @Test
    fun thermalPressureMidTransferPausesAndCancellingWhilePausedDeletesPartialAndEndsRetry() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val largeArchive = buildSampleArchive(z = 4, x = 8, y = 5, payload = "t".repeat(2_048))
        val austria = buildCountry("AT", "20261117", largeArchive, largeArchive)
        val server = InMemoryCountryServer(
            manifest = OfflineCountryManifest(version = 1, countries = listOf(austria)),
            payloads = mapOf("AT-20261117.pmtiles" to largeArchive, "AT-detail-20261117.pmtiles" to largeArchive)
        )
        val harness = createHarness(server, dispatcher)
        harness.repository.refreshCatalog()
        harness.repository.downloadCountry("AT")

        server.onMidChunk = {
            harness.networkPolicy.update(
                TileNetworkConditions(isOnline = true, thermalSeverity = ThermalSeverity.SEVERE)
            )
        }
        assertThat(
            harness.repository.runScheduledDownload("AT")
        ).isEqualTo(OfflineDownloadExecutionResult.RETRY_LATER)
        server.onMidChunk = null
        assertThat(harness.repository.state.value.downloads["AT"]?.phase)
            .isEqualTo(OfflineDownloadPhase.PAUSED_CONSERVING)
        val partialFile = harness.store.partialFileFor(austria.files.first())
        assertThat(partialFile.isFile).isTrue()
        val pending = harness.store.readPending() as OfflineStoreList.Holding
        assertThat(pending.items.map { it.country.id }).containsExactly("AT")

        // Cancelling while paused stops the scheduled retry and keeps nothing it brought down.
        harness.repository.cancelDownload("AT")
        assertThat(harness.repository.state.value.downloads).isEmpty()
        assertThat(harness.scheduler.cancelledIds).containsExactly("AT")
        assertThat(partialFile.exists()).isFalse()
        val afterCancel = harness.store.readPending() as OfflineStoreList.Holding
        assertThat(afterCancel.items).isEmpty()

        // A retry WorkManager had already queued finds nothing to resume once the device cools.
        harness.networkPolicy.update(TileNetworkConditions(isOnline = true))
        assertThat(harness.repository.runScheduledDownload("AT")).isEqualTo(OfflineDownloadExecutionResult.CANCELLED)
        assertThat(harness.repository.state.value.installed).isEmpty()
        assertThat(server.transferCount).isEqualTo(1)
        harness.archives.close()
    }

    @Test
    fun downloadsAndServesOfflineElevationSquaresWithNewestBuildWinningAndTopsUpSameBuildCatalog() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val square = app.openhikes.core.model.ElevationSquare(row = 338, column = 1_542)
        val basemapArchive = buildSampleArchive(z = 4, x = 8, y = 5, payload = "at-base")
        val detailArchive = buildSampleArchive(z = 15, x = 17_540, y = 11_420, payload = "at-detail")
        val olderPayload = "older-elevation".encodeToByteArray()
        val newerPayload = "newer-elevation".encodeToByteArray()
        val olderArchive = buildElevationArchive(square, olderPayload)
        val newerArchive = buildElevationArchive(square, newerPayload)

        val austriaBase = buildCountry("AT", "20261117", basemapArchive, detailArchive)
        val austriaWithElevation = withElevationFile(austriaBase, olderArchive)
        val germanyNewer =
            withElevationFile(buildCountry("DE", "20261126", basemapArchive, detailArchive), newerArchive)

        val server = InMemoryCountryServer(
            manifest = OfflineCountryManifest(version = 1, countries = listOf(austriaBase)),
            payloads = mapOf(
                "AT-20261117.pmtiles" to basemapArchive,
                "AT-detail-20261117.pmtiles" to detailArchive,
                "AT-elevation-20261117.pmtiles" to olderArchive,
                "DE-20261126.pmtiles" to basemapArchive,
                "DE-detail-20261126.pmtiles" to detailArchive,
                "DE-elevation-20261126.pmtiles" to newerArchive
            )
        )
        val harness = createHarness(server, dispatcher)
        val repo = harness.repository

        repo.refreshCatalog()
        repo.downloadCountry("AT")
        assertThat(repo.runScheduledDownload("AT")).isEqualTo(OfflineDownloadExecutionResult.COMPLETED)
        assertThat(harness.archives.elevationSquares(listOf(square))).isEmpty()

        server.manifest = OfflineCountryManifest(version = 1, countries = listOf(austriaWithElevation, germanyNewer))
        repo.refreshCatalog()
        // Newly listed optional elevation waits for the hiker's tap on the Add offer instead of auto-downloading.
        assertThat(repo.state.value.downloads["AT"]).isNull()
        assertThat(repo.state.value.addition("AT")?.extras)
            .containsExactly(app.openhikes.core.model.OfflineCountryExtra.ELEVATION)
        repo.extendCountry("AT")
        assertThat(repo.state.value.downloads["AT"]?.files?.map { it.role })
            .containsExactly(OfflineFileRole.ELEVATION)
        assertThat(repo.runScheduledDownload("AT")).isEqualTo(OfflineDownloadExecutionResult.COMPLETED)
        assertThat(repo.state.value.installed["AT"]?.hasElevation).isTrue()
        assertThat(harness.archives.elevationSquares(listOf(square))[square]).isEqualTo(olderPayload)

        repo.downloadCountry("DE")
        assertThat(repo.runScheduledDownload("DE")).isEqualTo(OfflineDownloadExecutionResult.COMPLETED)
        assertThat(repo.state.value.installed["DE"]?.hasElevation).isTrue()
        assertThat(harness.archives.elevationSquares(listOf(square))[square]).isEqualTo(newerPayload)
        harness.archives.close()
    }

    @Test
    fun retryIsShownAtOnceAndQueuedOnceThoughTheHikerLeavesWhileTheListIsRead() = runTest {
        val server = damagedCountryServer("AT")
        val harness = createHarness(server, StandardTestDispatcher(testScheduler))
        val repo = harness.repository
        failAsDamaged(harness, "AT")
        val fetchesBefore = server.manifestFetchCount
        val listGate = CompletableDeferred<Unit>().also { server.manifestGate = it }

        val offlineMaps = launch { repo.retryDownload("AT") }
        runCurrent()
        assertThat(repo.state.value.downloads["AT"]?.phase).isEqualTo(OfflineDownloadPhase.STARTING)
        // A tap on the hike's page has nothing to try again, and does not wait for the first.
        val hikePage = launch { repo.retryDownload("AT") }
        runCurrent()
        assertThat(hikePage.isCompleted).isTrue()

        offlineMaps.cancelAndJoin()
        runCurrent()
        assertThat(repo.state.value.downloads["AT"]?.phase).isEqualTo(OfflineDownloadPhase.STARTING)
        // The failed attempt's request, run again meanwhile, transfers nothing.
        val transfersBefore = server.transferCount
        assertThat(repo.runScheduledDownload("AT")).isEqualTo(OfflineDownloadExecutionResult.FAILED)
        assertThat(server.transferCount).isEqualTo(transfersBefore)
        assertThat(harness.scheduler.enqueuedIds).containsExactly("AT")

        listGate.complete(Unit)
        advanceUntilIdle()
        assertThat(repo.state.value.downloads["AT"]?.phase).isEqualTo(OfflineDownloadPhase.DOWNLOADING)
        assertThat(harness.scheduler.enqueuedIds).containsExactly("AT", "AT")
        assertThat(server.manifestFetchCount).isEqualTo(fetchesBefore + 1)
        harness.archives.close()
    }

    @Test
    fun retryCanceledOrItsAreaDeletedWhileTheListIsReadNeverStartsLater() = runTest {
        val server = damagedCountryServer("AT")
        val austria = server.manifest.countries.single()
        val harness = createHarness(server, StandardTestDispatcher(testScheduler))
        val repo = harness.repository
        harness.settingsRepo.setOfflineCountriesExtraDetail(false)
        harness.installOnDisk(
            country = austria.copy(files = austria.files.filter { it.role == OfflineFileRole.BASEMAP }),
            archive = wholeArchive()
        )
        repo.refreshCatalog()
        repo.setIncludesDetail(true)
        // The list names a new file of the area, which a read of it brings to an area at rest.
        val trails = austria.files.first()
            .copy(role = OfflineFileRole.TRAILS, path = "countries/AT-trails-20261117.pmtiles")
        server.manifest = server.manifest.copy(countries = listOf(austria.copy(files = austria.files + trails)))

        for (stop in listOf(repo::cancelDownload, repo::deleteCountry)) {
            repo.extendCountry("AT")
            assertThat(repo.runScheduledDownload("AT")).isEqualTo(OfflineDownloadExecutionResult.FAILED)
            val enqueuedBefore = harness.scheduler.enqueuedIds.size
            val listGate = CompletableDeferred<Unit>().also { server.manifestGate = it }
            val retry = launch { repo.retryDownload("AT") }
            runCurrent()
            // Neither an update nor another download of the area starts beside the retry.
            repo.downloadCountry("AT")
            assertThat(repo.state.value.downloads["AT"]?.phase).isEqualTo(OfflineDownloadPhase.STARTING)

            assertThat(stop("AT")).isEqualTo(OfflineRemovalOutcome.Removed)
            assertThat(repo.state.value.downloads).isEmpty()
            listGate.complete(Unit)
            retry.join()
            advanceUntilIdle()
            assertThat(repo.state.value.offered.single().files).contains(trails)
            assertThat(repo.state.value.downloads).isEmpty()
            assertThat((harness.store.readPending() as OfflineStoreList.Holding).items).isEmpty()
            assertThat(harness.scheduler.enqueuedIds).hasSize(enqueuedBefore)
        }
        assertThat(repo.state.value.installed).isEmpty()
        harness.archives.close()
    }

    @Test
    fun retryWithAnUnreadableListFailsWithItsReasonAndOtherwiseSaysWhatTheNetworkAllows() = runTest {
        val server = damagedCountryServer("AT")
        val harness = createHarness(server, StandardTestDispatcher(testScheduler))
        val repo = harness.repository
        failAsDamaged(harness, "AT")

        for (error in listOf(IOException("Weak signal"), SerializationException("Truncated JSON"))) {
            server.nextManifestError = error
            repo.retryDownload("AT")
            val failed = repo.state.value.downloads.getValue("AT")
            assertThat(failed.phase).isEqualTo(OfflineDownloadPhase.FAILED)
            assertThat(failed.failure).isEqualTo(OfflineDownloadFailure.CONNECTION)
            val pending = (harness.store.readPending() as OfflineStoreList.Holding).items.single()
            assertThat(pending.failure).isEqualTo(OfflineDownloadFailure.CONNECTION)
        }
        assertThat(harness.scheduler.enqueuedIds).containsExactly("AT")

        // Battery Saver refuses it as before, whatever becomes of the list.
        harness.networkPolicy.update(TileNetworkConditions(isOnline = true, isPowerSaveMode = true))
        server.nextManifestError = IOException("Weak signal")
        repo.retryDownload("AT")
        assertThat(repo.state.value.downloads["AT"]?.failure).isEqualTo(OfflineDownloadFailure.CONSERVING)

        val waiting = listOf(
            TileNetworkConditions(isOnline = false),
            TileNetworkConditions(isOnline = true, isMetered = true),
            TileNetworkConditions(isOnline = true, isMetered = true, isDataSaverEnabled = true)
        )
        for (conditions in waiting) {
            harness.networkPolicy.update(TileNetworkConditions(isOnline = true, isPowerSaveMode = true))
            repo.cancelDownload("AT")
            repo.downloadCountry("AT")
            assertThat(repo.state.value.downloads["AT"]?.phase).isEqualTo(OfflineDownloadPhase.FAILED)
            harness.networkPolicy.update(conditions)
            server.nextManifestError = IOException("No answer")
            repo.retryDownload("AT")
            assertThat(repo.state.value.downloads["AT"]?.phase).isEqualTo(OfflineDownloadPhase.WAITING_FOR_WIFI)
        }
        harness.archives.close()
    }

    @Test
    fun retryLostWithTheProcessWhileTheListIsReadShowsItsFailureAgain() = runTest {
        val server = damagedCountryServer("AT", "DE")
        val harness = createHarness(server, StandardTestDispatcher(testScheduler))
        failAsDamaged(harness, "AT")
        server.manifestGate = CompletableDeferred()
        val retry = launch { harness.repository.retryDownload("AT") }
        runCurrent()
        // Another country's download writes the list of downloads meanwhile.
        harness.repository.downloadCountry("DE")
        assertThat(harness.repository.state.value.downloads["AT"]?.phase).isEqualTo(OfflineDownloadPhase.STARTING)
        retry.cancelAndJoin()

        val relaunched = harness.newRepository()
        relaunched.start()
        val restored = relaunched.state.value.downloads.getValue("AT")
        assertThat(restored.phase).isEqualTo(OfflineDownloadPhase.FAILED)
        assertThat(restored.failure).isEqualTo(OfflineDownloadFailure.DAMAGED)
        assertThat(relaunched.state.value.downloads["DE"]?.phase).isEqualTo(OfflineDownloadPhase.DOWNLOADING)
        assertThat(harness.scheduler.enqueuedIds).containsExactly("AT", "DE").inOrder()
        harness.archives.close()
    }

    @Test
    fun firstDownloadIsQueuedThoughTheHikerLeavesAtOnce() = runTest {
        val harness = createHarness(damagedCountryServer("AT"), StandardTestDispatcher(testScheduler))
        harness.repository.refreshCatalog()

        // A cold start still has the lists on disk to read. Undispatched, as a tap on the main thread is.
        val repo = harness.newRepository()
        val tap = launch(start = CoroutineStart.UNDISPATCHED) { repo.downloadCountry("AT") }
        tap.cancelAndJoin()
        advanceUntilIdle()
        assertThat(repo.state.value.downloads["AT"]?.phase).isEqualTo(OfflineDownloadPhase.DOWNLOADING)
        assertThat(harness.scheduler.enqueuedIds).containsExactly("AT")
        harness.archives.close()
    }

    /** Offers [ids], whose files never match their checksums. */
    private fun damagedCountryServer(vararg ids: String): InMemoryCountryServer {
        val countries = ids.map { buildCountry(it, "20261117", wholeArchive(), wholeArchive()) }
        return InMemoryCountryServer(
            manifest = OfflineCountryManifest(version = 1, countries = countries),
            payloads = emptyMap<String, ByteArray>().withDefault { "tampered".encodeToByteArray() }
        )
    }

    private fun wholeArchive(): ByteArray = buildSampleArchive(z = 4, x = 8, y = 5, payload = "whole")

    private suspend fun failAsDamaged(harness: RepoHarness, countryId: String) {
        harness.repository.refreshCatalog()
        harness.repository.downloadCountry(countryId)
        assertThat(harness.repository.runScheduledDownload(countryId)).isEqualTo(OfflineDownloadExecutionResult.FAILED)
        assertThat(harness.repository.state.value.downloads[countryId]?.failure)
            .isEqualTo(OfflineDownloadFailure.DAMAGED)
    }

    /** Downloads, cancels and removals asked for while the lists are unreadable change nothing. */
    private suspend fun assertMutationsWhileUnreadableChangeNothing(
        repo: DefaultOfflineCountryRepository,
        pendingId: String,
        installedId: String
    ) {
        repo.downloadCountry(pendingId)
        repo.cancelDownload(pendingId)
        repo.deleteCountry(installedId)
        repo.trimCountry(installedId)
        assertThat(repo.state.value.downloads).isEmpty()
        assertThat(repo.state.value.holdings).isEqualTo(OfflineHoldingsState.UNREADABLE)
    }

    private suspend fun assertBatterySaverWifiAndDamagedSha256Rejections(
        harness: RepoHarness,
        austria: OfflineCountry
    ) {
        val repo = harness.repository
        harness.networkPolicy.update(TileNetworkConditions(isOnline = true, isPowerSaveMode = true))
        repo.downloadCountry("AT")
        assertThat(repo.state.value.downloads["AT"]?.failure).isEqualTo(OfflineDownloadFailure.CONSERVING)
        repo.cancelDownload("AT")

        harness.networkPolicy.update(TileNetworkConditions(isOnline = true, isMetered = true))
        repo.downloadCountry("AT")
        assertThat(repo.state.value.downloads["AT"]?.phase).isEqualTo(OfflineDownloadPhase.WAITING_FOR_WIFI)

        harness.networkPolicy.update(TileNetworkConditions(isOnline = true, isMetered = false))
        assertThat(repo.runScheduledDownload("AT")).isEqualTo(OfflineDownloadExecutionResult.FAILED)
        assertThat(repo.state.value.downloads["AT"]?.failure).isEqualTo(OfflineDownloadFailure.DAMAGED)
        assertThat(harness.store.stagedFileFor(austria.files.first()).exists()).isFalse()
    }

    private fun buildElevationArchive(square: app.openhikes.core.model.ElevationSquare, payload: ByteArray): ByteArray =
        PMTilesWriter.buildArchive(
            tiles = listOf(
                PMTilesWriter.TileSpec(
                    z = app.openhikes.core.model.ElevationSquareGrid.ARCHIVE_ZOOM,
                    x = square.column,
                    y = square.row,
                    payload = payload
                )
            )
        )

    private fun withElevationFile(country: OfflineCountry, elevationArchive: ByteArray): OfflineCountry = country.copy(
        files = country.files + OfflineCountryFile(
            role = OfflineFileRole.ELEVATION,
            path = "countries/${country.id}-elevation-${country.build}.pmtiles",
            byteCount = elevationArchive.size.toLong(),
            sha256 = OfflineCountryDigest.sha256Hex(elevationArchive),
            minimumZoom = 12,
            maximumZoom = 12
        )
    )

    private fun buildSampleArchive(z: Int, x: Int, y: Int, payload: String): ByteArray = PMTilesWriter.buildArchive(
        tiles = listOf(PMTilesWriter.TileSpec(z = z, x = x, y = y, payload = payload.encodeToByteArray()))
    )

    private class RepoHarness(
        val store: OfflineCountryStore,
        val server: OfflineCountryServer,
        val scheduler: RecordingScheduler,
        val networkPolicy: MutableTileNetworkPolicy,
        val settingsRepo: InMemorySettingsRepo,
        val archives: OfflineCountryArchives,
        val clock: TestClock,
        val dispatcher: kotlinx.coroutines.CoroutineDispatcher
    ) {
        lateinit var executor: OfflineCountryDownloadExecutor
        val repository: DefaultOfflineCountryRepository = newRepository()

        fun installOnDisk(country: OfflineCountry, archive: ByteArray) {
            store.prepare()
            country.files.forEach { store.fileFor(it).writeBytes(archive) }
            store.writeInstalled(
                listOf(app.openhikes.core.model.InstalledCountryRecord(country, installedAtEpochMillis = 1_000L))
            )
        }

        fun installCountryWithStagedPending(
            installed: OfflineCountry,
            pending: OfflineCountry,
            basemap: ByteArray,
            staged: ByteArray
        ) {
            store.prepare()
            installed.files.forEach { store.fileFor(it).writeBytes(basemap) }
            store.writeInstalled(
                listOf(app.openhikes.core.model.InstalledCountryRecord(installed, installedAtEpochMillis = 1_000L))
            )
            pending.files.forEach { store.stagedFileFor(it).writeBytes(staged) }
            store.writePending(listOf(PendingCountryDownload(pending, pending.files.map { it.role })))
        }

        fun newRepository(): DefaultOfflineCountryRepository {
            val exec = OfflineCountryDownloadExecutor(store, server, networkPolicy, clock, dispatcher)
            executor = exec
            val reconciler = OfflineCountryReconciler(
                store = store,
                archives = archives,
                launchConfigHolder = app.openhikes.core.common.LaunchConfigHolder(
                    app.openhikes.core.common.LaunchConfig.Production
                ),
                ioDispatcher = dispatcher
            )
            return DefaultOfflineCountryRepository(
                store = store,
                server = server,
                scheduler = scheduler,
                tileNetworkPolicy = networkPolicy,
                userSettingsRepository = settingsRepo,
                executor = exec,
                reconciler = reconciler,
                applicationScope = CoroutineScope(dispatcher),
                ioDispatcher = dispatcher
            )
        }
    }

    private fun createHarness(
        server: OfflineCountryServer,
        dispatcher: kotlinx.coroutines.CoroutineDispatcher
    ): RepoHarness = RepoHarness(
        store = OfflineCountryStore(File(tempFolder.root, "OfflineCountries")),
        server = server,
        scheduler = RecordingScheduler(),
        networkPolicy = MutableTileNetworkPolicy(),
        settingsRepo = InMemorySettingsRepo(),
        archives = OfflineCountryArchives(),
        clock = TestClock(initialEpochMillis = 50_000L),
        dispatcher = dispatcher
    )

    private fun buildCountry(
        id: String,
        build: String,
        basemapBytes: ByteArray,
        detailBytes: ByteArray
    ): OfflineCountry = OfflineCountry(
        id = id,
        build = build,
        schema = 4,
        bounds = OfflineBounds(west = 0.0, south = 0.0, east = 45.0, north = 60.0),
        outline = listOf(
            listOf(
                listOf(0.0, 0.0),
                listOf(45.0, 0.0),
                listOf(45.0, 60.0),
                listOf(0.0, 60.0),
                listOf(0.0, 0.0)
            )
        ),
        files = listOf(
            OfflineCountryFile(
                role = OfflineFileRole.BASEMAP,
                path = "countries/$id-$build.pmtiles",
                byteCount = basemapBytes.size.toLong(),
                sha256 = OfflineCountryDigest.sha256Hex(basemapBytes),
                minimumZoom = 0,
                maximumZoom = 14
            ),
            OfflineCountryFile(
                role = OfflineFileRole.DETAIL,
                path = "countries/$id-detail-$build.pmtiles",
                byteCount = detailBytes.size.toLong(),
                sha256 = OfflineCountryDigest.sha256Hex(detailBytes),
                minimumZoom = 15,
                maximumZoom = 15
            )
        )
    )

    private class InMemoryCountryServer(
        var manifest: OfflineCountryManifest,
        private val payloads: Map<String, ByteArray>
    ) : OfflineCountryServer {
        var nextManifestError: Throwable? = null
        var onMidChunk: (() -> Unit)? = null
        var transferGate: CompletableDeferred<Unit>? = null
        var manifestGate: CompletableDeferred<Unit>? = null
        var transferCount = 0
            private set
        var manifestFetchCount = 0
            private set

        override suspend fun fetchManifest(): OfflineCountryManifest {
            manifestFetchCount++
            manifestGate?.await()
            nextManifestError?.let { error ->
                nextManifestError = null
                throw error
            }
            return manifest
        }

        override fun fileUrl(file: OfflineCountryFile): String =
            "https://tiles.openhikes.app/countries/${file.fileName}"

        override suspend fun downloadFile(
            file: OfflineCountryFile,
            partialFile: File,
            destinationFile: File,
            maxBytesToTransfer: Long?,
            shouldContinue: () -> Boolean,
            onProgress: (Long) -> Unit
        ): OfflineFileTransferStatus {
            transferCount++
            transferGate?.await()
            val bytes = payloads.getValue(file.fileName)
            partialFile.parentFile?.mkdirs()
            val existing = if (partialFile.isFile) partialFile.length().toInt().coerceAtMost(bytes.size) else 0
            val budget = maxBytesToTransfer?.toInt()?.coerceAtLeast(1) ?: (bytes.size - existing)
            val targetEnd = (existing + budget).coerceAtMost(bytes.size)
            var cursor = existing
            while (cursor < targetEnd) {
                if (!shouldContinue()) return OfflineFileTransferStatus.INTERRUPTED
                val nextCursor = (cursor + 32).coerceAtMost(targetEnd)
                partialFile.appendBytes(bytes.copyOfRange(cursor, nextCursor))
                cursor = nextCursor
                onProgress(cursor.toLong())
                onMidChunk?.invoke()
            }
            return if (cursor < bytes.size) {
                OfflineFileTransferStatus.PARTIAL_SLICE
            } else {
                destinationFile.parentFile?.mkdirs()
                partialFile.renameTo(destinationFile)
                OfflineFileTransferStatus.COMPLETE
            }
        }
    }

    private class RecordingScheduler : OfflineCountryDownloadScheduler {
        val enqueuedIds = mutableListOf<String>()
        val continuedIds = mutableListOf<String>()
        val cancelledIds = mutableListOf<String>()
        val workStates = mutableMapOf<String, OfflineDownloadWorkState>()
        var nextEnqueueResult: OfflineDownloadEnqueueResult = OfflineDownloadEnqueueResult.ENQUEUED
        var enqueueGate: CompletableDeferred<Unit>? = null

        override suspend fun enqueue(countryId: String): OfflineDownloadEnqueueResult {
            enqueuedIds.add(countryId)
            enqueueGate?.await()
            val result = nextEnqueueResult
            if (result == OfflineDownloadEnqueueResult.ENQUEUED) {
                workStates[countryId] = OfflineDownloadWorkState.ENQUEUED
            }
            return result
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

    private class MutableTileNetworkPolicy : TileNetworkPolicy {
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
        fun update(next: TileNetworkConditions) {
            conditionsFlow.value = next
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
        override suspend fun setRouteColoring(coloring: app.openhikes.core.model.RouteColoring) =
            state.update { it.copy(routeColoring = coloring) }
        override suspend fun setOfflineCountriesExtraDetail(enabled: Boolean) =
            state.update { it.copy(offlineCountriesExtraDetail = enabled) }

        override suspend fun setOfflineCountriesElevationData(enabled: Boolean) =
            state.update { it.copy(offlineCountriesElevationData = enabled) }

        override suspend fun setJunctionWarningsEnabled(enabled: Boolean) =
            state.update { it.copy(junctionWarningsEnabled = enabled) }

        override suspend fun setShowsPlacePins(enabled: Boolean) = state.update { it.copy(showsPlacePins = enabled) }

        override suspend fun setTrailPhotosShown(shown: Boolean) = state.update { it.copy(trailPhotosShown = shown) }

        override suspend fun setMotionAccessAsked(asked: Boolean) = state.update { it.copy(motionAccessAsked = asked) }
        override suspend fun setMotionDisclosureAccepted(version: Int) =
            state.update { it.copy(motionDisclosureAcceptedVersion = version) }
        override suspend fun setNotificationsDeclined(declined: Boolean) =
            state.update { it.copy(notificationsDeclined = declined) }
        override suspend fun setPlaceSymbolVisible(
            symbol: app.openhikes.core.model.TrailPlaceSymbol,
            visible: Boolean
        ) = state.update { current ->
            val next = if (visible) current.hiddenPlaceSymbols - symbol else current.hiddenPlaceSymbols + symbol
            current.copy(hiddenPlaceSymbols = next)
        }

        override suspend fun setHikeListSort(sort: app.openhikes.core.model.HikeListSort) =
            state.update { it.copy(hikeListSort = sort) }

        override suspend fun setWalkShareLayout(layout: app.openhikes.core.model.WalkShareLayout) =
            state.update { it.copy(walkShareLayout = layout) }
    }
}
