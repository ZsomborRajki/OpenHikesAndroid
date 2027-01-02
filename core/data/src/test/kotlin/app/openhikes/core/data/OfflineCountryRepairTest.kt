package app.openhikes.core.data

import app.openhikes.core.model.OfflineFileRole
import app.openhikes.core.model.PendingCountryDownload
import app.openhikes.core.model.TileAddress
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** A downloaded area whose file no longer opens, and its repair at the build it already has. */
@OptIn(ExperimentalCoroutinesApi::class)
class OfflineCountryRepairTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val dispatcher = StandardTestDispatcher()
    private val device by lazy { TappedCountryHarness(File(tempFolder.root, "OfflineCountries"), dispatcher) }
    private val area by lazy { device.country("AT", OfflineFileRole.BASEMAP) }
    private val kept by lazy { device.store.fileFor(area.files.single()) }
    private val staged by lazy { device.store.stagedFileFor(area.files.single()) }

    @After
    fun tearDown() = device.close()

    @Test
    fun aDamagedMapIsRepairedInItsPlace() = runTest(dispatcher.scheduler) {
        damageTheMap()
        device.server.countries = listOf(area)
        device.server.payload = device.archive
        val repository = device.newRepository()
        repository.start()
        repository.refreshCatalog()
        assertThat(repository.state.value.needsRepair("AT")).isTrue()

        repository.repairCountry("AT")
        assertThat(repository.runScheduledDownloadStep("AT").result).isEqualTo(OfflineDownloadExecutionResult.COMPLETED)

        assertRepaired(repository)
    }

    @Test
    fun aRepairTheProcessDiedInIsFinishedAtTheNextLaunch() = runTest(dispatcher.scheduler) {
        damageTheMap()
        device.store.writePending(listOf(PendingCountryDownload(area, listOf(OfflineFileRole.BASEMAP))))
        staged.writeBytes(device.archive)
        assertThat(kept.renameTo(File(device.store.directory, ".previous-${kept.name}"))).isTrue()

        val repository = device.newRepository()
        repository.start()
        advanceUntilIdle()

        assertRepaired(repository)
    }

    /** The repaired file did not open either, and the process died as the old one was put back. */
    @Test
    fun anOldFileMovedAsideOpensAgainAtTheNextLaunch() = runTest(dispatcher.scheduler) {
        device.installOnDisk(area)
        assertThat(kept.renameTo(File(device.store.directory, ".previous-${kept.name}"))).isTrue()

        val repository = device.newRepository()
        repository.start()

        assertRepaired(repository)
    }

    private fun damageTheMap() {
        device.installOnDisk(area)
        kept.writeText("damaged")
    }

    private fun assertRepaired(repository: OfflineCountryRepository) {
        assertThat(repository.phaseOf("AT")).isNull()
        assertThat(repository.state.value.needsRepair("AT")).isFalse()
        assertThat(device.archives.readBasemapTile(TileAddress(4, 8, 5))).isEqualTo("whole".encodeToByteArray())
        assertThat(device.store.directory.list().orEmpty().filter { it.endsWith(".pmtiles") })
            .containsExactly(kept.name)
        assertThat(staged.exists()).isFalse()
    }
}
