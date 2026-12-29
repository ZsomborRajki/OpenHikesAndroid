package app.openhikes.core.data

import app.openhikes.core.model.OfflineDownloadFailure
import app.openhikes.core.model.OfflineDownloadPhase
import app.openhikes.core.model.OfflineFileRole
import app.openhikes.core.model.OfflineHoldingsState
import app.openhikes.core.model.OfflineListPhase
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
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

/**
 * The last thing the hiker asked for wins, whatever the order and speed of the taps, and nothing comes
 * down after a Cancel or a Delete.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class OfflineCountryTapOrderTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    /** Not the tests' own, so the repository's work leaves the caller's dispatcher as it does in the app. */
    private val dispatcher = StandardTestDispatcher()
    private val device by lazy { TappedCountryHarness(File(tempFolder.root, "OfflineCountries"), dispatcher) }

    @After
    fun tearDown() = device.close()

    @Test
    fun retryCanceledOrItsAreaDeletedWhileTheListIsReadNeverStartsLater() = runTest(dispatcher.scheduler) {
        device.installOnDisk(device.country("AT", OfflineFileRole.BASEMAP))
        val repository = device.newRepository()
        repository.refreshCatalog()
        for (stop in listOf(repository::cancelDownload, repository::deleteCountry)) {
            repository.extendCountry("AT")
            assertThat(repository.runScheduledDownloadStep("AT").result)
                .isEqualTo(OfflineDownloadExecutionResult.FAILED)
            val enqueuedBefore = device.scheduler.enqueuedIds.size
            val listGate = device.server.holdBackTheList()
            val retry = launch { repository.retryDownload("AT") }
            runCurrent()
            // Neither an update nor another download of the area starts beside the retry.
            repository.downloadCountry("AT")
            assertThat(repository.phaseOf("AT")).isEqualTo(OfflineDownloadPhase.STARTING)

            assertThat(stop("AT")).isEqualTo(OfflineRemovalOutcome.Removed)
            // The read nobody waits for any more is given up, and holds up no other.
            retry.join()
            assertThat(repository.state.value.listPhase).isEqualTo(OfflineListPhase.LOADED)
            repository.refreshCatalog()
            listGate.complete(Unit)
            advanceUntilIdle()
            assertThat(repository.state.value.downloads).isEmpty()
            assertThat(device.pendingOnDisk()).isEmpty()
            assertThat(device.scheduler.enqueuedIds).hasSize(enqueuedBefore)
        }
        assertThat(repository.state.value.installed).isEmpty()
    }

    @Test
    fun newFilesOfACanceledAreaWaitForTheNextList() = runTest(dispatcher.scheduler) {
        val roles = arrayOf(OfflineFileRole.BASEMAP, OfflineFileRole.TRAILS)
        device.installOnDisk(device.country("AT", roles[0]), device.country("DE", roles[0]))
        val repository = device.newRepository()
        repository.refreshCatalog()
        repository.extendCountry("AT")
        assertThat(repository.runScheduledDownloadStep("AT").result).isEqualTo(OfflineDownloadExecutionResult.FAILED)

        device.server.payload = device.archive
        device.server.countries = listOf(device.country("AT", *roles), device.country("DE", *roles))
        val listGate = device.server.holdBackTheList()
        val screen = launch { repository.refreshCatalog() }
        runCurrent()
        repository.cancelDownload("AT")
        listGate.complete(Unit)
        screen.join()
        assertThat(repository.state.value.downloads.keys).containsExactly("DE")
        // An area that is installed looks for new files of every area again.
        assertThat(repository.runScheduledDownloadStep("DE").result).isEqualTo(OfflineDownloadExecutionResult.COMPLETED)
        advanceUntilIdle()
        assertThat(repository.state.value.downloads).isEmpty()

        repository.refreshCatalog()
        assertThat(repository.state.value.downloads.keys).containsExactly("AT")
    }

    @Test
    fun areaDeletedRightAfterItsUpdateWasTappedStaysDeleted() = runTest(dispatcher.scheduler) {
        device.installOnDisk(device.country("AT", OfflineFileRole.BASEMAP, build = "20260101"))
        val repository = device.newRepository()
        repository.refreshCatalog()
        assertThat(repository.state.value.hasUpdate(device.server.countries.first())).isTrue()

        tap { repository.downloadCountry("AT") }
        tap { repository.deleteCountry("AT") }
        advanceUntilIdle()
        assertThat(repository.state.value.installed).isEmpty()
        assertThat(repository.state.value.downloads).isEmpty()
        assertThat(device.pendingOnDisk()).isEmpty()
        assertThat(device.scheduler.workState("AT")).isEqualTo(OfflineDownloadWorkState.MISSING)
    }

    @Test
    fun lastOfCancelAndTryAgainWins() = runTest(dispatcher.scheduler) {
        val repository = device.newRepository()
        repository.failAsDamaged("AT")
        repository.failAsDamaged("DE")

        // The other area's cancel is under way, so both taps on this one wait for it.
        tap { repository.cancelDownload("DE") }
        tap { repository.cancelDownload("AT") }
        tap { repository.retryDownload("AT") }
        assertThat(repository.phaseOf("AT")).isEqualTo(OfflineDownloadPhase.STARTING)
        advanceUntilIdle()
        assertThat(repository.phaseOf("AT")).isEqualTo(OfflineDownloadPhase.DOWNLOADING)
        assertThat(repository.phaseOf("DE")).isNull()

        repository.runScheduledDownloadStep("AT").result
        tap { repository.retryDownload("AT") }
        tap { repository.cancelDownload("AT") }
        advanceUntilIdle()
        assertThat(repository.state.value.downloads).isEmpty()
        assertThat(device.scheduler.workState("AT")).isEqualTo(OfflineDownloadWorkState.MISSING)
    }

    @Test
    fun retryOfAnAdditionAfterDeleteKeepsTheMapIfTheListFails() = runTest(dispatcher.scheduler) {
        val repository = failedAddition()
        device.server.nextManifestError = IOException("Offline")
        deleteThenRetry(repository)
        advanceUntilIdle()
        assertThat(repository.failureOf("AT")).isEqualTo(OfflineDownloadFailure.CONNECTION)
        checkAdditionAfterRestart(OfflineDownloadFailure.CONNECTION)
    }

    @Test
    fun retryOfAnAdditionAfterDeleteCanRestartWhileStillReadingTheList() = runTest(dispatcher.scheduler) {
        val repository = failedAddition()
        device.server.holdBackTheList()
        deleteThenRetry(repository)
        runCurrent()
        assertThat(repository.state.value.listPhase).isEqualTo(OfflineListPhase.LOADING)
        assertThat(repository.phaseOf("DE")).isNull()
        checkAdditionAfterRestart(OfflineDownloadFailure.DAMAGED)
    }

    @Test
    fun retryOfAnAdditionAfterDeleteKeepsThePreviousFailureIfTheWriteIsRefused() = runTest(dispatcher.scheduler) {
        val repository = failedAddition()
        val listGate = device.server.holdBackTheList()
        deleteThenRetry(repository)
        runCurrent()
        val refusal = File(device.store.directory, "pending.json.tmp")
        assertThat(refusal.mkdirs()).isTrue()
        listGate.complete(Unit)
        advanceUntilIdle()
        assertThat(repository.failureOf("AT")).isEqualTo(OfflineDownloadFailure.SPACE)
        assertThat(refusal.delete()).isTrue()
        checkAdditionAfterRestart(OfflineDownloadFailure.DAMAGED)
    }

    @Test
    fun retryOfARepairAfterDeleteOnlyFetchesTheBrokenFile() = runTest(dispatcher.scheduler) {
        val installed = device.country("AT", OfflineFileRole.BASEMAP, OfflineFileRole.TRAILS)
        device.installOnDisk(installed)
        assertThat(device.store.fileFor(installed.files.last()).delete()).isTrue()
        device.server.countries = listOf(installed, device.server.countries.last())
        val repository = device.newRepository()
        repository.failAsDamaged("DE")
        repository.repairCountry("AT")
        assertThat(repository.runScheduledDownloadStep("AT").result).isEqualTo(OfflineDownloadExecutionResult.FAILED)

        device.server.payload = device.archive
        deleteThenRetry(repository)
        advanceUntilIdle()
        assertThat(device.pendingOnDisk().single().roles).containsExactly(OfflineFileRole.TRAILS)
        assertThat(repository.runScheduledDownloadStep("AT").result).isEqualTo(OfflineDownloadExecutionResult.COMPLETED)
        assertThat(repository.state.value.needsRepair("AT")).isFalse()
        assertThat(repository.state.value.installed.getValue("AT").files).containsExactlyElementsIn(installed.files)
    }

    @Test
    fun retryOfAnUpdateAfterDeleteCanProceedWithoutTheOldBuild() = runTest(dispatcher.scheduler) {
        device.installOnDisk(device.country("AT", OfflineFileRole.BASEMAP, build = "20260101"))
        val repository = device.newRepository()
        repository.failAsDamaged("DE")
        repository.failAsDamaged("AT")

        deleteThenRetry(repository)
        advanceUntilIdle()
        assertThat(repository.state.value.installed).isEmpty()
        assertThat(repository.phaseOf("AT")).isEqualTo(OfflineDownloadPhase.DOWNLOADING)
        assertThat(device.pendingOnDisk().single().roles)
            .containsExactly(OfflineFileRole.BASEMAP, OfflineFileRole.DETAIL)
    }

    private suspend fun failedAddition(): DefaultOfflineCountryRepository {
        device.installOnDisk(
            device.country("AT", OfflineFileRole.BASEMAP),
            device.country("SI", OfflineFileRole.BASEMAP)
        )
        val repository = device.newRepository()
        repository.failAsDamaged("DE")
        repository.extendCountry("AT")
        assertThat(repository.runScheduledDownloadStep("AT").result).isEqualTo(OfflineDownloadExecutionResult.FAILED)
        val addition = device.pendingOnDisk().single { it.country.id == "AT" }
        assertThat(addition.roles).containsExactly(OfflineFileRole.DETAIL)
        return repository
    }

    private fun CoroutineScope.deleteThenRetry(repository: OfflineCountryRepository) {
        // Both taps queue behind the other area's cancel, while Try Again marks its attempt at once.
        tap { repository.cancelDownload("DE") }
        tap { repository.deleteCountry("AT") }
        tap { repository.retryDownload("AT") }
        assertThat(repository.phaseOf("AT")).isEqualTo(OfflineDownloadPhase.STARTING)
    }

    private suspend fun checkAdditionAfterRestart(failure: OfflineDownloadFailure) {
        val restarted = device.newRepository()
        restarted.start()
        assertThat(restarted.state.value.holdings).isEqualTo(OfflineHoldingsState.READY)
        assertThat(restarted.state.value.installed.keys).containsExactly("AT", "SI")
        assertThat(restarted.state.value.unopenable.values.flatten()).isEmpty()
        assertThat(restarted.failureOf("AT")).isEqualTo(failure)
        assertThat(device.pendingOnDisk().single().roles).containsExactly(OfflineFileRole.DETAIL)
    }

    @Test
    fun cancelIsCarriedOutThoughTheHikerLeavesAtOnce() = runTest(dispatcher.scheduler) {
        val repository = device.newRepository()
        repository.refreshCatalog()
        repository.downloadCountry("AT")

        tap { repository.downloadCountry("DE") }
        tap { repository.cancelDownload("AT") }.cancelAndJoin()
        advanceUntilIdle()
        assertThat(repository.state.value.downloads.keys).containsExactly("DE")
        assertThat(device.scheduler.workState("AT")).isEqualTo(OfflineDownloadWorkState.MISSING)
    }

    /** Runs [action] up to its first wait before the next tap, as a tap on the main thread is. */
    private fun CoroutineScope.tap(action: suspend () -> Unit): Job =
        launch(start = CoroutineStart.UNDISPATCHED) { action() }
}
