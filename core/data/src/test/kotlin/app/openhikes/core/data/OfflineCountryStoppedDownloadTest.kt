package app.openhikes.core.data

import app.openhikes.core.common.offline.OfflineCountryDigest
import app.openhikes.core.model.OfflineDownloadPhase
import app.openhikes.core.model.OfflineFileRole
import app.openhikes.core.model.TileNetworkConditions
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** What a download says, and what becomes of it, once WorkManager stops its worker and the process goes on. */
@OptIn(ExperimentalCoroutinesApi::class)
class OfflineCountryStoppedDownloadTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val dispatcher = StandardTestDispatcher()
    private val device by lazy { TappedCountryHarness(File(tempFolder.root, "OfflineCountries"), dispatcher) }

    @After
    fun tearDown() = device.close()

    @Test
    fun aStoppedTransferWaitsForWifiWithWhatItBrought() = runTest(dispatcher.scheduler) {
        val repository = repositoryWithADownload()
        holdBackTheTransfer()
        val worker = launch { repository.runScheduledDownloadStep("DE") }
        runCurrent()
        assertThat(repository.phaseOf("DE")).isEqualTo(OfflineDownloadPhase.DOWNLOADING)

        // The stop comes before the app's own look at the network.
        worker.cancelAndJoin()
        device.policy.setConditions(OFFLINE)
        advanceUntilIdle()

        val waiting = repository.state.value.downloads.getValue("DE")
        assertThat(waiting.phase).isEqualTo(OfflineDownloadPhase.WAITING_FOR_WIFI)
        assertThat(waiting.writtenBytes).isEqualTo(PARTIAL_BYTES)
        assertThat(waiting.inFlightRoles).isEmpty()

        device.server.onTransfer = { _, _ -> }
        device.policy.setConditions(TappedCountryHarness.ON_WIFI)
        assertThat(repository.runScheduledDownloadStep("DE").result).isEqualTo(OfflineDownloadExecutionResult.COMPLETED)
    }

    @Test
    fun aStopRightBehindBatterySaverKeepsThePause() = runTest(dispatcher.scheduler) {
        val repository = repositoryWithADownload()
        holdBackTheTransfer()
        val worker = launch { repository.runScheduledDownloadStep("DE") }
        runCurrent()

        device.policy.setConditions(TappedCountryHarness.ON_WIFI.copy(isPowerSaveMode = true))
        worker.cancelAndJoin()

        assertThat(repository.phaseOf("DE")).isEqualTo(OfflineDownloadPhase.PAUSED_CONSERVING)
        assertThat(device.pendingOnDisk().single().pausedConserving).isTrue()
    }

    @Test
    fun aStopWhileTheFilesAreCheckedStillInstallsThemWithNoConnection() = runTest(dispatcher.scheduler) {
        val repository = repositoryWithADownload()
        val gate = CompletableDeferred<Unit>()
        var checks = 0
        device.executor.verifyFile = { file, staged ->
            checks++
            gate.await()
            OfflineCountryDigest.isWhole(file, staged)
        }
        val worker = launch { repository.runScheduledDownloadStep("DE") }
        runCurrent()
        assertThat(repository.phaseOf("DE")).isEqualTo(OfflineDownloadPhase.CHECKING)

        worker.cancelAndJoin()
        device.policy.setConditions(OFFLINE)
        assertThat(repository.phaseOf("DE")).isEqualTo(OfflineDownloadPhase.CHECKING)
        // A worker that runs again meanwhile leaves the check to the one under way.
        assertThat(repository.runScheduledDownloadStep("DE").result).isEqualTo(OfflineDownloadExecutionResult.CANCELLED)
        gate.complete(Unit)
        advanceUntilIdle()

        assertInstalled(repository)
        assertThat(checks).isEqualTo(1)
    }

    @Test
    fun aStopAsTheLastFileLandsInstallsTheAreaWithNoConnection() = runTest(dispatcher.scheduler) {
        val repository = repositoryWithADownload()
        device.server.onTransfer = { _, staged ->
            staged.writeBytes(device.archive)
            awaitCancellation()
        }
        val worker = launch { repository.runScheduledDownloadStep("DE") }
        runCurrent()

        worker.cancelAndJoin()
        device.policy.setConditions(OFFLINE)
        advanceUntilIdle()

        assertInstalled(repository)
    }

    @Test
    fun aStoppedRunLeavesTheAttemptThatTookItsPlaceAlone() = runTest(dispatcher.scheduler) {
        val repository = repositoryWithADownload()
        holdBackTheTransfer()
        val worker = launch { repository.runScheduledDownloadStep("DE") }
        runCurrent()
        repository.cancelDownload("DE")
        repository.downloadCountry("DE")

        worker.cancelAndJoin()
        advanceUntilIdle()

        assertThat(repository.phaseOf("DE")).isEqualTo(OfflineDownloadPhase.DOWNLOADING)
        assertThat(repository.state.value.downloads.getValue("DE").writtenBytes).isEqualTo(0L)
    }

    @Test
    fun anAreaThatGainedAFileGetsItWhileAnotherOneIsChecked() = runTest(dispatcher.scheduler) {
        device.installOnDisk(device.country("AT", OfflineFileRole.BASEMAP))
        val repository = repositoryWithADownload()
        val gate = CompletableDeferred<Unit>()
        device.executor.verifyFile = { file, staged ->
            gate.await()
            OfflineCountryDigest.isWhole(file, staged)
        }
        launch { repository.runScheduledDownloadStep("DE") }
        runCurrent()

        val gained = device.country("AT", OfflineFileRole.BASEMAP, OfflineFileRole.TRAILS)
        device.server.countries = listOf(gained, device.server.countries.last())
        repository.refreshCatalog()

        assertThat(repository.state.value.downloads["AT"]?.roles).containsExactly(OfflineFileRole.TRAILS)
        gate.complete(Unit)
    }

    private suspend fun repositoryWithADownload(): DefaultOfflineCountryRepository {
        device.server.payload = device.archive
        return device.newRepository().also { repository ->
            repository.start()
            repository.refreshCatalog()
            repository.downloadCountry("DE")
        }
    }

    private fun holdBackTheTransfer() {
        device.server.onTransfer = { partial, _ ->
            partial.writeBytes(device.archive.copyOf(PARTIAL_BYTES.toInt()))
            awaitCancellation()
        }
    }

    private fun assertInstalled(repository: OfflineCountryRepository) {
        assertThat(repository.state.value.installed.keys).containsExactly("DE")
        assertThat(repository.state.value.downloads).isEmpty()
        assertThat(repository.state.value.recovering).isEmpty()
        assertThat(device.pendingOnDisk()).isEmpty()
    }

    private companion object {
        const val PARTIAL_BYTES = 40L
        val OFFLINE = TileNetworkConditions(isOnline = false)
    }
}
