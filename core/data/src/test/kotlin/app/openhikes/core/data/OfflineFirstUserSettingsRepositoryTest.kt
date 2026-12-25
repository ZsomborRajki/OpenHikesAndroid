package app.openhikes.core.data

import androidx.datastore.core.DataStoreFactory
import app.cash.turbine.test
import app.openhikes.core.datastore.OpenHikesPreferencesDataSource
import app.openhikes.core.datastore.UserPreferencesSerializer
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.RegionalUnits
import app.openhikes.core.model.TemperatureUnit
import app.openhikes.core.model.UserSettings
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class OfflineFirstUserSettingsRepositoryTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun emitsUpdatedSettingsAcrossMainSafeMutations() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val dataStore = DataStoreFactory.create(
            serializer = UserPreferencesSerializer,
            scope = backgroundScope,
            produceFile = { tempFolder.newFile("repo_prefs.pb") }
        )
        val units = MutableStateFlow(RegionalUnits())
        val repository: UserSettingsRepository = OfflineFirstUserSettingsRepository(
            preferencesDataSource = OpenHikesPreferencesDataSource(dataStore, TestClock()),
            ioDispatcher = dispatcher,
            regionalUnits = RegionalUnitsSource(units),
            darkModeAtLaunch = DarkModeAtLaunch { false }
        )

        repository.userSettings.test {
            assertThat(awaitItem()).isEqualTo(UserSettings())

            units.value = RegionalUnits(DistanceUnit.IMPERIAL, TemperatureUnit.CELSIUS)
            assertThat(awaitItem().distanceUnit).isEqualTo(DistanceUnit.IMPERIAL)

            repository.setShowsHikingRoutes(false)
            val saved = awaitItem()
            assertThat(saved.showsHikingRoutes).isFalse()
            assertThat(saved.distanceUnit).isEqualTo(DistanceUnit.IMPERIAL)

            units.value = RegionalUnits()
            assertThat(awaitItem()).isEqualTo(saved.copy(units = RegionalUnits()))

            repository.setAutoSaveTilesEnabled(true)
            assertThat(awaitItem().autoSaveTilesEnabled).isTrue()

            cancelAndIgnoreRemainingEvents()
        }
    }
}
