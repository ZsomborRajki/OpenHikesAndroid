package app.openhikes.core.data

import app.openhikes.core.model.OfflineDownloadFailure
import app.openhikes.core.model.OfflineDownloadPhase
import app.openhikes.core.model.OfflineFileRole
import app.openhikes.core.model.PendingCountryDownload
import app.openhikes.core.model.TileNetworkConditions
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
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
 * What becomes of a download the hiker taps when they leave the screen at once, the server's list
 * cannot be read, or the process ends.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class OfflineCountryTappedDownloadTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    /** Not the tests' own, so the repository's work leaves the caller's dispatcher as it does in the app. */
    private val dispatcher = StandardTestDispatcher()
    private val device by lazy { TappedCountryHarness(File(tempFolder.root, "OfflineCountries"), dispatcher) }

    @After
    fun tearDown() = device.close()

    @Test
    fun retryIsShownAtOnceAndQueuedOnceThoughTheHikerLeavesWhileTheListIsRead() = runTest(dispatcher.scheduler) {
        val repository = device.newRepository()
        repository.failAsDamaged("AT")
        val fetchesBefore = device.server.manifestFetchCount
        val listGate = device.server.holdBackTheList()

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
        val transfersBefore = device.server.transferCount
        assertThat(repository.runScheduledDownloadStep("AT").result).isEqualTo(OfflineDownloadExecutionResult.FAILED)
        assertThat(device.server.transferCount).isEqualTo(transfersBefore)
        assertThat(device.scheduler.enqueuedIds).containsExactly("AT")

        listGate.complete(Unit)
        advanceUntilIdle()
        assertThat(repository.phaseOf("AT")).isEqualTo(OfflineDownloadPhase.DOWNLOADING)
        assertThat(device.scheduler.enqueuedIds).containsExactly("AT", "AT")
        assertThat(device.server.manifestFetchCount).isEqualTo(fetchesBefore + 1)
    }

    @Test
    fun retryWithAnUnreadableListFailsWithItsReason() = runTest(dispatcher.scheduler) {
        val repository = device.newRepository()
        repository.failAsDamaged("AT")

        for (error in listOf(IOException("Weak signal"), SerializationException("Truncated JSON"))) {
            device.server.nextManifestError = error
            repository.retryDownload("AT")
            assertThat(repository.phaseOf("AT")).isEqualTo(OfflineDownloadPhase.FAILED)
            assertThat(repository.failureOf("AT")).isEqualTo(OfflineDownloadFailure.CONNECTION)
            assertThat(device.pendingOnDisk().single().failure).isEqualTo(OfflineDownloadFailure.CONNECTION)
        }
        assertThat(device.scheduler.enqueuedIds).containsExactly("AT")
    }

    @Test
    fun retryWithAnUnreadableListGoesOnOnlyWhereTheDeviceSavesDataOrPower() = runTest(dispatcher.scheduler) {
        val repository = device.newRepository()
        repository.failAsDamaged("AT")
        suspend fun retryUnread(conditions: TileNetworkConditions) {
            device.policy.setConditions(conditions)
            device.server.nextManifestError = IOException("No answer")
            repository.retryDownload("AT")
        }

        // No signal, or a weak one: *Couldn’t download. Try again on Wi-Fi.*
        for (conditions in listOf(
            TileNetworkConditions(isOnline = false),
            TappedCountryHarness.ON_WIFI.copy(isMetered = true)
        )) {
            retryUnread(conditions)
            assertThat(repository.phaseOf("AT")).isEqualTo(OfflineDownloadPhase.FAILED)
            assertThat(repository.failureOf("AT")).isEqualTo(OfflineDownloadFailure.CONNECTION)
        }
        retryUnread(TappedCountryHarness.ON_WIFI.copy(isPowerSaveMode = true))
        assertThat(repository.failureOf("AT")).isEqualTo(OfflineDownloadFailure.CONSERVING)
        assertThat(device.scheduler.enqueuedIds).containsExactly("AT")

        retryUnread(TappedCountryHarness.ON_WIFI.copy(isMetered = true, isDataSaverEnabled = true))
        assertThat(repository.phaseOf("AT")).isEqualTo(OfflineDownloadPhase.WAITING_FOR_WIFI)
        assertThat(device.scheduler.enqueuedIds).containsExactly("AT", "AT")
    }

    @Test
    fun retryLostWithTheProcessWhileTheListIsReadShowsItsFailureAgain() = runTest(dispatcher.scheduler) {
        val repository = device.newRepository()
        repository.failAsDamaged("AT")
        device.server.holdBackTheList()
        val retry = launch { repository.retryDownload("AT") }
        runCurrent()
        // Another country's download writes the list of downloads meanwhile.
        repository.downloadCountry("DE")
        assertThat(repository.phaseOf("AT")).isEqualTo(OfflineDownloadPhase.STARTING)
        retry.cancel()

        val relaunched = device.newRepository()
        relaunched.start()
        assertThat(relaunched.phaseOf("AT")).isEqualTo(OfflineDownloadPhase.FAILED)
        assertThat(relaunched.failureOf("AT")).isEqualTo(OfflineDownloadFailure.DAMAGED)
        assertThat(relaunched.phaseOf("DE")).isEqualTo(OfflineDownloadPhase.DOWNLOADING)
        assertThat(device.scheduler.enqueuedIds).containsExactly("AT", "DE").inOrder()
    }

    @Test
    fun failureOfATriedAgainDownloadIsStillThereAfterARestart() = runTest(dispatcher.scheduler) {
        var repository = device.newRepository()
        repository.refreshCatalog()
        device.policy.setConditions(TappedCountryHarness.ON_WIFI.copy(isPowerSaveMode = true))
        repository.downloadCountry("AT")
        assertThat(repository.failureOf("AT")).isEqualTo(OfflineDownloadFailure.CONSERVING)

        device.policy.setConditions(TappedCountryHarness.ON_WIFI)
        device.server.nextManifestError = IOException("No answer")
        repository.retryDownload("AT")
        repository = device.newRepository()
        repository.start()
        assertThat(repository.phaseOf("AT")).isEqualTo(OfflineDownloadPhase.FAILED)
        assertThat(repository.failureOf("AT")).isEqualTo(OfflineDownloadFailure.CONNECTION)

        // The server has moved on to a newer build, which is refused.
        device.server.countries = listOf(device.country("AT", OfflineFileRole.BASEMAP, build = "20261201"))
        device.policy.setConditions(TappedCountryHarness.ON_WIFI.copy(isPowerSaveMode = true))
        repository.retryDownload("AT")
        repository = device.newRepository()
        repository.start()
        assertThat(repository.failureOf("AT")).isEqualTo(OfflineDownloadFailure.CONSERVING)
        assertThat(repository.state.value.downloads.getValue("AT").country.build).isEqualTo("20261201")
        assertThat(device.scheduler.enqueuedIds).isEmpty()
    }

    @Test
    fun firstDownloadIsQueuedThoughTheHikerLeavesAtOnce() = runTest(dispatcher.scheduler) {
        device.newRepository().refreshCatalog()

        // A cold start still has the lists on disk to read. Undispatched, as a tap on the main thread is.
        val repository = device.newRepository()
        val tap = launch(start = CoroutineStart.UNDISPATCHED) { repository.downloadCountry("AT") }
        tap.cancelAndJoin()
        advanceUntilIdle()
        assertThat(repository.phaseOf("AT")).isEqualTo(OfflineDownloadPhase.DOWNLOADING)
        assertThat(device.scheduler.enqueuedIds).containsExactly("AT")
    }

    @Test
    fun downloadThatOnlyHasToBeCheckedIsInstalledThoughTheHikerLeavesAtOnce() = runTest(dispatcher.scheduler) {
        val germany = device.country("DE", OfflineFileRole.BASEMAP)
        device.store.prepare()
        device.store.writePending(listOf(PendingCountryDownload(germany, listOf(OfflineFileRole.BASEMAP))))
        device.store.stagedFileFor(germany.files.single()).writeBytes(device.archive)

        val repository = device.newRepository()
        val screen = launch { repository.start() }
        repository.state.first { it.downloads["DE"]?.phase == OfflineDownloadPhase.CHECKING }
        screen.cancelAndJoin()
        advanceUntilIdle()
        assertThat(repository.state.value.installed.keys).containsExactly("DE")
        assertThat(repository.state.value.downloads).isEmpty()
        assertThat(repository.state.value.recovering).isEmpty()
    }
}
