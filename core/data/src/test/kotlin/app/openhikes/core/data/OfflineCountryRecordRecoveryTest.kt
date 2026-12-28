package app.openhikes.core.data

import app.openhikes.core.model.InstalledCountryRecord
import app.openhikes.core.model.OfflineFileRole
import app.openhikes.core.model.OfflineHoldingsState
import app.openhikes.core.model.PendingCountryDownload
import app.openhikes.core.model.TileAddress
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OfflineCountryRecordRecoveryTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val dispatcher = StandardTestDispatcher()
    private val device by lazy { TappedCountryHarness(File(tempFolder.root, "OfflineCountries"), dispatcher) }

    @After
    fun tearDown() = device.close()

    @Test
    fun aBasemapCannotClaimAnotherRoleRegionOrBuild() = runTest(dispatcher.scheduler) {
        val germany = device.country("DE", OfflineFileRole.BASEMAP)
        val store = device.store
        val archive = store.fileFor(germany.files.single())
        val wrongNames = listOf("DE-detail-20261117.pmtiles", "DE-XX-20261117.pmtiles", "DE-20261118.pmtiles")
        for (name in wrongNames) {
            device.installOnDisk(germany)
            val valid = store.indexFile.readText()
            store.indexFile.writeText(valid.replace(archive.name, name))
            val repository = device.newRepository()
            repository.start()
            assertThat(archive.readBytes()).isEqualTo(device.archive)
            assertThat(repository.state.value.holdings).isEqualTo(OfflineHoldingsState.UNREADABLE)
            store.indexFile.writeText(valid)
            repository.start()
            assertThat(repository.state.value.holdings).isEqualTo(OfflineHoldingsState.READY)
            assertThat(device.archives.containsTile(TileAddress(4, 8, 5))).isTrue()
        }
    }

    @Test
    fun missingFileListPreservesBothInstalledMapsUntilTheIndexIsRestored() = runTest(dispatcher.scheduler) {
        val austria = device.country("AT", OfflineFileRole.BASEMAP)
        val germany = device.country("DE", OfflineFileRole.BASEMAP)
        device.installOnDisk(austria, germany)
        val store = device.store
        val valid = store.indexFile.readText()
        store.writeInstalled(
            listOf(
                InstalledCountryRecord(austria, 1_000L),
                InstalledCountryRecord(germany.copy(files = emptyList()), 1_000L)
            )
        )
        val damaged = store.indexFile.readText()
        val partial = File(store.stagingDirectory, "SI-20261117.pmtiles.part").apply { writeText("partial") }

        val repository = device.newRepository()
        repository.start()
        assertThat(repository.state.value.holdings).isEqualTo(OfflineHoldingsState.UNREADABLE)
        assertThat(store.indexFile.readText()).isEqualTo(damaged)
        assertThat(store.fileFor(austria.files.single()).readBytes()).isEqualTo(device.archive)
        assertThat(store.fileFor(germany.files.single()).readBytes()).isEqualTo(device.archive)
        assertThat(partial.readText()).isEqualTo("partial")

        store.indexFile.writeText(valid)
        repository.start()
        assertThat(repository.state.value.holdings).isEqualTo(OfflineHoldingsState.READY)
        assertThat(repository.state.value.installed.keys).containsExactly("AT", "DE")
        assertThat(device.archives.containsTile(TileAddress(4, 8, 5))).isTrue()
        assertThat(partial.exists()).isFalse()
    }

    @Test
    fun damagedPendingNameLeavesEveryStagedMapForRecovery() = runTest(dispatcher.scheduler) {
        val store = device.store
        store.prepare()
        val countries = listOf("AT", "DE").map { device.country(it, OfflineFileRole.BASEMAP) }
        val staged = countries.map { store.stagedFileFor(it.files.single()).apply { writeBytes(device.archive) } }
        store.writePending(countries.map { PendingCountryDownload(it, listOf(OfflineFileRole.BASEMAP)) })
        val valid = store.pendingFile.readText()
        val damaged = valid.replace("DE-20261117.pmtiles", "DE-2026111x.pmtiles")
        store.pendingFile.writeText(damaged)

        val repository = device.newRepository()
        repository.start()
        assertThat(repository.state.value.holdings).isEqualTo(OfflineHoldingsState.UNREADABLE)
        assertThat(store.pendingFile.readText()).isEqualTo(damaged)
        assertThat(store.indexFile.exists()).isFalse()
        staged.forEach { assertThat(it.readBytes()).isEqualTo(device.archive) }

        store.pendingFile.writeText(valid)
        repository.start()
        assertThat(repository.state.value.holdings).isEqualTo(OfflineHoldingsState.READY)
        assertThat(repository.state.value.installed.keys).containsExactly("AT", "DE")
        assertThat(device.pendingOnDisk()).isEmpty()
        assertThat(device.archives.containsTile(TileAddress(4, 8, 5))).isTrue()
    }
}
