package app.openhikes.core.data

import app.openhikes.core.common.offline.OfflineCountryDigest
import app.openhikes.core.model.OfflineDownloadPhase
import app.openhikes.core.model.TileNetworkConditions
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** What a download says when its network goes while it waits for WorkManager to start its next run. */
@OptIn(ExperimentalCoroutinesApi::class)
class OfflineCountryIdleDownloadTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val dispatcher = StandardTestDispatcher()
    private val device by lazy { TappedCountryHarness(File(tempFolder.root, "OfflineCountries"), dispatcher) }

    @After
    fun tearDown() = device.close()

    @Test
    fun aDownloadNoRunHasBegunWaitsForWifiOnceItGoes() = runTest(dispatcher.scheduler) {
        val repository = repositoryWithADownloadOf("DE")
        advanceUntilIdle()
        assertThat(repository.phaseOf("DE")).isEqualTo(OfflineDownloadPhase.DOWNLOADING)

        device.policy.setConditions(OFFLINE)
        advanceUntilIdle()

        assertThat(repository.phaseOf("DE")).isEqualTo(OfflineDownloadPhase.WAITING_FOR_WIFI)
    }

    @Test
    fun aDownloadBetweenTwoSlicesWaitsForWifiOnceItGoesAndThenGoesOn() = runTest(dispatcher.scheduler) {
        val repository = repositoryWithADownloadOf("AT")
        // The first of the two files uses up the slice.
        device.executor.maxAttemptBytes = 1L
        assertThat(repository.runScheduledDownloadStep("AT").result)
            .isEqualTo(OfflineDownloadExecutionResult.CONTINUE_SLICE)
        advanceUntilIdle()
        assertThat(repository.phaseOf("AT")).isEqualTo(OfflineDownloadPhase.DOWNLOADING)

        device.policy.setConditions(OFFLINE)
        advanceUntilIdle()

        val waiting = repository.state.value.downloads.getValue("AT")
        assertThat(waiting.phase).isEqualTo(OfflineDownloadPhase.WAITING_FOR_WIFI)
        assertThat(waiting.writtenBytes).isEqualTo(device.archive.size.toLong())

        device.policy.setConditions(TappedCountryHarness.ON_WIFI)
        assertThat(repository.runScheduledDownloadStep("AT").result).isEqualTo(OfflineDownloadExecutionResult.COMPLETED)
    }

    @Test
    fun batterySaverPausesADownloadNoRunHasBegunAndTheRunTakesItUp() = runTest(dispatcher.scheduler) {
        val repository = repositoryWithADownloadOf("DE")
        device.policy.setConditions(TappedCountryHarness.ON_WIFI.copy(isPowerSaveMode = true))
        advanceUntilIdle()
        assertThat(repository.phaseOf("DE")).isEqualTo(OfflineDownloadPhase.PAUSED_CONSERVING)
        assertThat(device.pendingOnDisk().single().pausedConserving).isTrue()

        device.policy.setConditions(TappedCountryHarness.ON_WIFI)
        assertThat(repository.runScheduledDownloadStep("DE").result).isEqualTo(OfflineDownloadExecutionResult.COMPLETED)
    }

    @Test
    fun aCheckThatNeedsNoNetworkGoesOnSayingThatItChecks() = runTest(dispatcher.scheduler) {
        val repository = repositoryWithADownloadOf("DE")
        val gate = CompletableDeferred<Unit>()
        device.executor.verifyFile = { file, staged ->
            gate.await()
            OfflineCountryDigest.isWhole(file, staged)
        }
        launch { repository.runScheduledDownloadStep("DE") }
        runCurrent()

        device.policy.setConditions(OFFLINE)
        advanceUntilIdle()

        assertThat(repository.phaseOf("DE")).isEqualTo(OfflineDownloadPhase.CHECKING)
        gate.complete(Unit)
        advanceUntilIdle()
        assertThat(repository.state.value.installed.keys).containsExactly("DE")
    }

    private suspend fun repositoryWithADownloadOf(countryId: String): DefaultOfflineCountryRepository {
        device.server.payload = device.archive
        return device.newRepository().also { repository ->
            repository.start()
            repository.refreshCatalog()
            repository.downloadCountry(countryId)
        }
    }

    private companion object {
        val OFFLINE = TileNetworkConditions(isOnline = false)
    }
}
