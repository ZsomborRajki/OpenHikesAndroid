package app.openhikes.core.data

import androidx.datastore.core.DataStoreFactory
import app.cash.turbine.test
import app.openhikes.core.datastore.OpenHikesPreferencesDataSource
import app.openhikes.core.datastore.UserPreferencesSerializer
import app.openhikes.core.model.DeviceMoment
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.RegionalUnits
import app.openhikes.core.model.TemperatureUnit
import app.openhikes.core.model.UserSettings
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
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
            preferencesDataSource = OpenHikesPreferencesDataSource(dataStore),
            ioDispatcher = dispatcher,
            regionalUnits = RegionalUnitsSource(units),
            darkModeAtLaunch = DarkModeAtLaunch { false },
            clock = TestClock()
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

    /** Kept through the end of the process: the last location checked is still the phone's last known one. */
    @Test
    fun turningBackgroundTrailTrackingOffKeepsWhen() = runTest {
        val clock = TestClock()
        val repository: UserSettingsRepository = OfflineFirstUserSettingsRepository(
            preferencesDataSource = OpenHikesPreferencesDataSource(
                DataStoreFactory.create(
                    serializer = UserPreferencesSerializer,
                    scope = backgroundScope,
                    produceFile = { tempFolder.newFile("tracking_prefs.pb") }
                )
            ),
            ioDispatcher = UnconfinedTestDispatcher(testScheduler),
            regionalUnits = RegionalUnitsSource(flowOf(RegionalUnits())),
            darkModeAtLaunch = DarkModeAtLaunch { false },
            clock = clock
        )

        // Off already: nothing was checked.
        repository.setBackgroundTrailTrackingEnabled(false)
        assertThat(repository.userSettings.first().backgroundTrailTrackingOffAt).isNull()

        repository.setBackgroundTrailTrackingEnabled(true)
        clock.advanceBy(Duration.ofHours(2))
        val turnedOff = DeviceMoment(clock.monotonicMillis(), clock.bootCount())
        repository.setBackgroundTrailTrackingEnabled(false)
        assertThat(repository.userSettings.first().backgroundTrailTrackingOffAt).isEqualTo(turnedOff)

        // Turned off again while off: the moment that counts is the first.
        clock.advanceBy(Duration.ofHours(1))
        repository.setBackgroundTrailTrackingEnabled(false)
        assertThat(repository.userSettings.first().backgroundTrailTrackingOffAt).isEqualTo(turnedOff)

        repository.setBackgroundTrailTrackingEnabled(true)
        assertThat(repository.userSettings.first().backgroundTrailTrackingOffAt).isNull()
    }
}
