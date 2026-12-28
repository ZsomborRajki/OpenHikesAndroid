package app.openhikes.core.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.OfflineCountriesLaunchScenarios
import app.openhikes.core.common.offline.OfflineCountryManifestParser
import app.openhikes.core.common.offline.OfflineCountryStore
import app.openhikes.core.common.offline.OfflineStoreList
import app.openhikes.core.data.di.OfflineStoreProvidesModule
import app.openhikes.core.model.InstalledCountryRecord
import app.openhikes.core.model.OfflineFileRole
import app.openhikes.core.testing.TestFixtures
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class OfflineCountryStoreIsolationTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun aUiLaunchWithoutAScenarioCannotReadOrReplaceThePhonesMapsAndCatalog() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val phone = store(LaunchConfig.Production)
        assertThat(phone.directory).isEqualTo(File(context.noBackupFilesDir, OfflineCountryStore.DIRECTORY_NAME))
        val fixture = OfflineCountryManifestParser.parseCatalog(TestFixtures.offlineCountriesSeedJson())
        val original = fixture.copy(countries = fixture.readableCountries.take(1))
        phone.writeCachedManifest(original)
        val library = TappedCountryHarness(phone, dispatcher)
        val area = library.country("DE", OfflineFileRole.BASEMAP)
        library.installOnDisk(area)
        val holdings = phone.readIndex()

        val isolated = store(LaunchConfig(isUiTesting = true))
        val journey = TappedCountryHarness(isolated, dispatcher)
        try {
            journey.server.countries = fixture.countries
            val repository = journey.newRepository()
            repository.start()
            repository.refreshCatalog()
            assertThat(isolated.readCachedManifest()).isEqualTo(fixture)
            val reopened = store(LaunchConfig.Production)
            assertThat(reopened.readCachedManifest()).isEqualTo(original)
            assertThat(reopened.readIndex()).isEqualTo(holdings)
            assertThat(reopened.fileFor(area.files.single()).readBytes()).isEqualTo(library.archive)
            assertThat(isolated.readIndex()).isEqualTo(OfflineStoreList.Holding(emptyList<InstalledCountryRecord>()))
            assertThat(repository.state.value.installed).isEmpty()
        } finally {
            journey.close()
            library.close()
        }
    }

    @Test
    fun aStoreConstructedBeforeTheActivityTakesTheOverrideAtFirstUse() {
        val holder = LaunchConfigHolder(LaunchConfig.Production)
        val early = OfflineStoreProvidesModule.provideOfflineCountryStore(context, holder)
        holder.mergeWith { it.copy(isUiTesting = true) }
        assertThat(early.directory.parentFile).isEqualTo(context.cacheDir)
        assertThat(early.indexFile.parentFile).isEqualTo(early.directory)
        assertThat(early.stagingDirectory.parentFile).isEqualTo(early.directory)
    }

    @Test
    fun aStoreAlreadyInUseDoesNotCacheACatalogFromAnotherLaunchMode() {
        val holder = LaunchConfigHolder(LaunchConfig.Production)
        val active = OfflineStoreProvidesModule.provideOfflineCountryStore(context, holder)
        val fixture = OfflineCountryManifestParser.parseCatalog(TestFixtures.offlineCountriesSeedJson())
        val original = fixture.copy(countries = fixture.readableCountries.take(1))
        active.writeCachedManifest(original)
        holder.mergeWith { it.copy(isUiTesting = true) }
        val write = runCatching { active.writeCachedManifest(fixture) }
        assertThat(write.exceptionOrNull()).isInstanceOf(java.io.IOException::class.java)
        assertThat(store(LaunchConfig.Production).readCachedManifest()).isEqualTo(original)
    }

    @Test
    fun namedAndUnnamedUiLaunchesEachHaveTheirOwnDirectoryInCache() {
        val scenarios = listOf(
            null,
            OfflineCountriesLaunchScenarios.DOWNLOADED,
            OfflineCountriesLaunchScenarios.NO_SIGNAL
        )
        for (scenario in scenarios) {
            val config = LaunchConfig(isUiTesting = true, offlineCountriesScenarioName = scenario)
            val directory = store(config).directory
            assertThat(directory.parentFile).isEqualTo(context.cacheDir)
            assertThat(store(config).directory).isNotEqualTo(directory)
        }
    }

    private fun store(config: LaunchConfig): OfflineCountryStore =
        OfflineStoreProvidesModule.provideOfflineCountryStore(context, LaunchConfigHolder(config))
}
