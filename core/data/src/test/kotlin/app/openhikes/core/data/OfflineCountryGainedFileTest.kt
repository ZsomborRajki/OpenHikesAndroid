package app.openhikes.core.data

import app.openhikes.core.common.offline.OfflineCountryStore
import app.openhikes.core.model.OfflineFileRole
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** A file the server adds to a build that is already down, fetched without the hiker asking. */
class OfflineCountryGainedFileTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val dispatcher = StandardTestDispatcher()
    private var freeBytes = Long.MAX_VALUE
    private val device by lazy {
        TappedCountryHarness(
            OfflineCountryStore(File(tempFolder.root, "OfflineCountries"), usableBytes = { freeBytes }),
            dispatcher
        )
    }

    @After
    fun tearDown() = device.close()

    @Test
    fun batterySaverPutsItOffAndTheAreaGoesOnSayingItIsDown() = runTest(dispatcher.scheduler) {
        val repository = repositoryWithAGainedFile()
        device.policy.setConditions(TappedCountryHarness.ON_WIFI.copy(isPowerSaveMode = true))
        repository.refreshCatalog()
        assertNothingShown(repository)

        device.policy.setConditions(TappedCountryHarness.ON_WIFI)
        assertFetchedAtTheNextRead(repository)
    }

    @Test
    fun aPhoneShortOfSpacePutsItOff() = runTest(dispatcher.scheduler) {
        val repository = repositoryWithAGainedFile()
        freeBytes = 0L
        repository.refreshCatalog()
        assertNothingShown(repository)

        freeBytes = Long.MAX_VALUE
        assertFetchedAtTheNextRead(repository)
    }

    @Test
    fun aListOfDownloadsThatCannotBeWrittenPutsItOff() = runTest(dispatcher.scheduler) {
        val repository = repositoryWithAGainedFile()
        val blocker = File(device.store.directory, "pending.json.tmp").apply { mkdir() }
        repository.refreshCatalog()
        assertNothingShown(repository)

        assertThat(blocker.delete()).isTrue()
        assertFetchedAtTheNextRead(repository)
    }

    private suspend fun repositoryWithAGainedFile(): DefaultOfflineCountryRepository {
        device.installOnDisk(device.country("AT", OfflineFileRole.BASEMAP))
        device.server.countries = listOf(device.country("AT", OfflineFileRole.BASEMAP, OfflineFileRole.ROUTING))
        device.server.payload = device.archive
        return device.newRepository().also { it.start() }
    }

    private fun assertNothingShown(repository: OfflineCountryRepository) {
        assertThat(repository.state.value.downloads).isEmpty()
        assertThat(repository.state.value.installed.keys).containsExactly("AT")
        assertThat(device.scheduler.enqueuedIds).isEmpty()
    }

    private suspend fun assertFetchedAtTheNextRead(repository: OfflineCountryRepository) {
        repository.refreshCatalog()
        assertThat(repository.runScheduledDownloadStep("AT").result).isEqualTo(OfflineDownloadExecutionResult.COMPLETED)
        assertThat(repository.state.value.installed.getValue("AT").files.map { it.role })
            .containsExactly(OfflineFileRole.BASEMAP, OfflineFileRole.ROUTING)
    }
}
