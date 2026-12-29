package app.openhikes.core.data

import app.openhikes.core.model.OfflineCountry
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

class OfflineCountryPendingSelectionTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val dispatcher = StandardTestDispatcher()
    private val device by lazy { TappedCountryHarness(File(tempFolder.root, "OfflineCountries"), dispatcher) }

    @After
    fun tearDown() = device.close()

    @Test
    fun partialBasemapCanStillBeCancelledWithElevationAlreadyStaged() = runTest(dispatcher.scheduler) {
        val store = device.store
        val country = device.country("AT", OfflineFileRole.BASEMAP, OfflineFileRole.ELEVATION)
        store.writePending(listOf(PendingCountryDownload(country, country.files.map { it.role })))
        val base = store.partialFileFor(country.files.first()).apply { writeBytes(device.archive.copyOf(40)) }
        val elevation = store.stagedFileFor(country.files.last()).apply { writeBytes(device.archive) }

        val repository = device.newRepository()
        repository.start()
        assertThat(repository.state.value.holdings).isEqualTo(OfflineHoldingsState.READY)
        assertThat(base.exists()).isTrue()
        assertThat(elevation.exists()).isTrue()
        assertThat(repository.cancelDownload("AT")).isEqualTo(OfflineRemovalOutcome.Removed)
        assertThat(device.pendingOnDisk()).isEmpty()
        assertThat(base.exists()).isFalse()
        assertThat(elevation.exists()).isFalse()
    }

    @Test
    fun updateWithoutItsBasemapPreservesTheWorkingBuildAndStaging() = runTest(dispatcher.scheduler) {
        val old = device.country("AT", OfflineFileRole.BASEMAP, build = "20261116")
        device.installOnDisk(old)
        val archive = device.store.fileFor(old.files.single())
        val update = device.country("AT", OfflineFileRole.BASEMAP, OfflineFileRole.ELEVATION)
        checkMissingSelection(update, OfflineFileRole.BASEMAP) {
            assertThat(archive.exists()).isTrue()
            assertThat(archive.readBytes()).isEqualTo(device.archive)
        }
        assertThat(archive.exists()).isFalse()
    }

    @Test
    fun firstDownloadCannotOmitMandatoryTrails() = runTest(dispatcher.scheduler) {
        val country = device.country("AT", OfflineFileRole.BASEMAP, OfflineFileRole.TRAILS)
        checkMissingSelection(country, OfflineFileRole.TRAILS)
    }

    @Test
    fun firstDownloadCannotSelectOnlyOneOfTwoDetailLayers() = runTest(dispatcher.scheduler) {
        val country = device.country(
            "AT",
            OfflineFileRole.BASEMAP,
            OfflineFileRole.DETAIL,
            OfflineFileRole.DETAIL_EXTRAS
        )
        checkMissingSelection(country, OfflineFileRole.DETAIL_EXTRAS)
    }

    private suspend fun checkMissingSelection(
        country: OfflineCountry,
        missing: OfflineFileRole,
        checkPreserved: () -> Unit = {}
    ) {
        val store = device.store
        store.prepare()
        val index = store.indexFile.takeIf { it.exists() }?.readText()
        val staged = country.files.map { store.stagedFileFor(it).apply { writeBytes(device.archive) } }
        val valid = PendingCountryDownload(country, country.files.map { it.role })
        store.writePending(listOf(valid.copy(roles = valid.roles - missing)))
        val damaged = store.pendingFile.readText()

        val repository = device.newRepository()
        repository.start()
        checkPreserved()
        assertThat(repository.state.value.holdings).isEqualTo(OfflineHoldingsState.UNREADABLE)
        assertThat(store.indexFile.takeIf { it.exists() }?.readText()).isEqualTo(index)
        assertThat(store.pendingFile.readText()).isEqualTo(damaged)
        staged.forEach { assertThat(it.readBytes()).isEqualTo(device.archive) }

        store.writePending(listOf(valid))
        repository.start()
        assertThat(repository.state.value.holdings).isEqualTo(OfflineHoldingsState.READY)
        assertThat(repository.state.value.installed.getValue(country.id).files).containsExactlyElementsIn(country.files)
        assertThat(repository.state.value.needsRepair(country.id)).isFalse()
        assertThat(device.pendingOnDisk()).isEmpty()
        assertThat(device.archives.containsTile(TileAddress(4, 8, 5))).isTrue()
    }
}
