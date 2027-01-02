package app.openhikes.feature.offlinemaps

import android.os.Looper
import androidx.lifecycle.ViewModelStore
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.offline.OfflineCountryManifestParser
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.OfflineCountriesState
import app.openhikes.core.model.OfflineListPhase
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.testing.android.FakeFirstRunTipsRepository
import app.openhikes.core.testing.android.FakeLocationFeed
import app.openhikes.core.testing.android.FakeOfflineCountryRepository
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.TestScope
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/**
 * A tap made on another screen's map before the page opened. It runs on Android's own main thread,
 * where the page claims the map before it looks at the tap, as on a phone.
 */
@RunWith(RobolectricTestRunner::class)
class OfflineMapsEarlierTapTest {
    private val mapClaimCoordinator = MapClaimCoordinator()
    private val viewModelStore = ViewModelStore()

    @After
    fun tearDown() = viewModelStore.clear()

    @Test
    fun itSelectsNothingAndATapOnThePagesOwnMapDoes() {
        mapClaimCoordinator.dispatchMapTap(COLORADO)
        openPage()
        assertThat(mapClaimCoordinator.activeClaim.value?.countryOutlines).isNotEmpty()
        assertThat(selectedCountries()).isEmpty()

        mapClaimCoordinator.dispatchMapTap(COLORADO)
        shadowOf(Looper.getMainLooper()).idle()
        assertThat(selectedCountries()).containsExactly("US-CO")
    }

    private fun selectedCountries(): List<String> =
        mapClaimCoordinator.activeClaim.value?.countryOutlines.orEmpty().filter { it.isSelected }.map { it.countryId }

    private fun openPage() {
        val offered = OfflineCountryManifestParser.parseCatalog(TestFixtures.offlineCountriesSeedJson())
            .readableCountries
        val viewModel = OfflineMapsViewModel(
            overMap = true,
            offlineCountryRepository = FakeOfflineCountryRepository(
                OfflineCountriesState(isPrepared = true, listPhase = OfflineListPhase.LOADED, offered = offered)
            ),
            userSettingsRepository = FakeUserSettingsRepository(),
            firstRunTipsRepository = FakeFirstRunTipsRepository(),
            mapClaimCoordinator = mapClaimCoordinator,
            locationFeed = FakeLocationFeed(),
            launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
            defaultDispatcher = Dispatchers.Main,
            applicationScope = TestScope()
        )
        viewModelStore.put("offline", viewModel)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private companion object {
        val COLORADO = GeoCoordinate(latitude = 39.0, longitude = -105.5)
    }
}
