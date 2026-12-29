package app.openhikes.core.data

import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.offline.OfflineStoreList
import app.openhikes.core.model.InstalledCountryRecord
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

class OfflineCountryRecordRecoveryTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val dispatcher = StandardTestDispatcher()
    private val device by lazy { TappedCountryHarness(File(tempFolder.root, "OfflineCountries"), dispatcher) }

    @After
    fun tearDown() = device.close()

    @Test
    fun downloadedScenarioOnlyClaimsExtrasTheCatalogLists() = runTest(dispatcher.scheduler) {
        val slovenia = device.country("SI", OfflineFileRole.BASEMAP)
        device.server.countries = listOf(slovenia)
        device.store.prepare()
        val launch = LaunchConfig(offlineCountriesScenarioName = OfflineCountryReconciler.SCENARIO_DOWNLOADED)
        val reconciler = OfflineCountryReconciler(device.store, device.archives, LaunchConfigHolder(launch), dispatcher)
        reconciler.loadInitialSnapshot(device.server, device.scheduler, device.policy)
        val index = device.store.readIndex() as OfflineStoreList.Holding
        assertThat(index.items).containsExactly(InstalledCountryRecord(slovenia, 0L))
    }

    @Test
    fun missingElevationMetadataPreservesTheInstalledArchive() = checkMissingExtra(OfflineFileRole.ELEVATION)

    @Test
    fun missingDetailMetadataPreservesTheInstalledArchive() = checkMissingExtra(OfflineFileRole.DETAIL)

    private fun checkMissingExtra(role: OfflineFileRole) = runTest(dispatcher.scheduler) {
        val country = device.country("AT", OfflineFileRole.BASEMAP, role)
        val store = device.store
        device.installOnDisk(country)
        val record = InstalledCountryRecord(country, 1_000L, hasDetail = role.isDetail, hasElevation = role.isElevation)
        store.writeInstalled(listOf(record))
        val valid = store.indexFile.readText()
        val baseOnly = country.copy(files = country.files.filterNot { it.role == role })
        store.writeInstalled(listOf(record.copy(country = baseOnly)))
        val damaged = store.indexFile.readText()

        val repository = device.newRepository()
        repository.start()
        val archive = store.fileFor(country.files.single { it.role == role })
        assertThat(archive.exists()).isTrue()
        assertThat(repository.state.value.holdings).isEqualTo(OfflineHoldingsState.UNREADABLE)
        assertThat(store.indexFile.readText()).isEqualTo(damaged)

        store.indexFile.writeText(valid)
        repository.start()
        assertThat(repository.state.value.holdings).isEqualTo(OfflineHoldingsState.READY)
        assertThat(repository.state.value.installed["AT"]).isEqualTo(record)
        assertThat(repository.state.value.needsRepair("AT")).isFalse()
        assertThat(archive.readBytes()).isEqualTo(device.archive)
    }

    private fun installWithElevation(): OfflineCountry {
        val country = device.country("AT", OfflineFileRole.BASEMAP, OfflineFileRole.ELEVATION)
        device.installOnDisk(country)
        device.store.writeInstalled(listOf(InstalledCountryRecord(country, 1_000L, hasElevation = true)))
        return country
    }

    @Test
    fun sameBuildAdditionKeepsElevationEvenWhenTheCatalogStopsListingIt() = runTest(dispatcher.scheduler) {
        installWithElevation()
        device.server.payload = device.archive
        val repository = device.newRepository()
        repository.refreshCatalog()
        repository.extendCountry("AT")
        assertThat(repository.runScheduledDownloadStep("AT").result).isEqualTo(OfflineDownloadExecutionResult.COMPLETED)
        val restarted = device.newRepository()
        restarted.start()
        val installed = restarted.state.value.installed.getValue("AT")
        assertThat(installed.files.map { it.role })
            .containsExactly(OfflineFileRole.BASEMAP, OfflineFileRole.ELEVATION, OfflineFileRole.DETAIL)
        assertThat(restarted.state.value.needsRepair("AT")).isFalse()
    }

    @Test
    fun resumingAnOlderAdditionKeepsOnlyTheDetailLayerAlreadyHeld() = runTest(dispatcher.scheduler) {
        val installed = device.country("AT", OfflineFileRole.BASEMAP, OfflineFileRole.DETAIL)
        device.installOnDisk(installed)
        val store = device.store
        store.writeInstalled(listOf(InstalledCountryRecord(installed, 1_000L, hasDetail = true)))
        val listed = device.country(
            "AT",
            OfflineFileRole.BASEMAP,
            OfflineFileRole.DETAIL_EXTRAS,
            OfflineFileRole.ELEVATION
        )
        store.writePending(listOf(PendingCountryDownload(listed, listOf(OfflineFileRole.ELEVATION))))
        store.stagedFileFor(listed.files.last()).writeBytes(device.archive)

        device.newRepository().start()
        val restarted = device.newRepository()
        restarted.start()
        val record = restarted.state.value.installed.getValue("AT")
        assertThat(record.files).containsExactlyElementsIn(installed.files + listed.files.last())
        assertThat(restarted.state.value.needsRepair("AT")).isFalse()
    }

    @Test
    fun sameBuildRepairCanRestoreAnExtraTheCatalogNoLongerLists() = runTest(dispatcher.scheduler) {
        val country = installWithElevation()
        device.store.fileFor(country.files.last()).delete()
        device.server.payload = device.archive
        val repository = device.newRepository()
        repository.refreshCatalog()
        repository.repairCountry("AT")
        assertThat(device.pendingOnDisk().single().files).containsExactly(country.files.last())
        assertThat(repository.runScheduledDownloadStep("AT").result).isEqualTo(OfflineDownloadExecutionResult.COMPLETED)
        val restarted = device.newRepository()
        restarted.start()
        assertThat(restarted.state.value.installed.getValue("AT").files).containsExactlyElementsIn(country.files)
        assertThat(restarted.state.value.needsRepair("AT")).isFalse()
    }

    @Test
    fun retryKeepsABrokenExtraUntilTheServerRelistsItWithFreshMetadata() = runTest(dispatcher.scheduler) {
        val country = installWithElevation()
        val elevation = country.files.last()
        device.store.fileFor(elevation).delete()
        val repository = device.newRepository()
        repository.refreshCatalog()
        repository.repairCountry("AT")
        assertThat(repository.runScheduledDownloadStep("AT").result).isEqualTo(OfflineDownloadExecutionResult.FAILED)

        repository.retryDownload("AT")
        assertThat(device.pendingOnDisk().single().files).containsExactly(elevation)
        assertThat(repository.runScheduledDownloadStep("AT").result).isEqualTo(OfflineDownloadExecutionResult.FAILED)

        val relisted = elevation.copy(path = "relisted/${elevation.fileName}")
        val changedBase = country.files.first().copy(path = "relisted/${country.files.first().fileName}")
        device.server.countries = listOf(country.copy(files = listOf(changedBase, relisted)))
        device.server.payload = device.archive
        repository.retryDownload("AT")
        assertThat(device.pendingOnDisk().single().files).containsExactly(relisted)
        assertThat(repository.runScheduledDownloadStep("AT").result).isEqualTo(OfflineDownloadExecutionResult.COMPLETED)
        val restarted = device.newRepository()
        restarted.start()
        val installed = restarted.state.value.installed.getValue("AT")
        assertThat(installed.files).containsExactly(country.files.first(), relisted)
        assertThat(restarted.state.value.needsRepair("AT")).isFalse()
    }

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
