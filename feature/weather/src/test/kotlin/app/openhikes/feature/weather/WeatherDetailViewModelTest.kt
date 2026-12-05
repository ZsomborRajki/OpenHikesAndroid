package app.openhikes.feature.weather

import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.UserSettings
import app.openhikes.core.model.WeatherBadgeState
import app.openhikes.core.model.WeatherSubject
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.WeatherTestFixtures
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.testing.android.FakeWeatherRepository
import com.google.common.truth.Truth.assertThat
import java.time.Instant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WeatherDetailViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun collectsWeatherAndUnitsResolvesPlaceOnInitAndForwardsRetry() = runTest {
        val snapshot = WeatherTestFixtures.snapshot()
        val subject = WeatherSubject.Place(WeatherTestFixtures.BUDAPEST_COORDINATE, "Budapest")
        val weatherRepo = FakeWeatherRepository(WeatherBadgeState.Reading(snapshot, subject)).apply {
            forecastTimeZoneIdFlow.value = "Europe/Budapest"
        }
        val settingsRepo = FakeUserSettingsRepository(UserSettings(distanceUnit = DistanceUnit.IMPERIAL))
        val clock = TestClock(Instant.ofEpochMilli(WeatherTestFixtures.DEFAULT_NOW_MILLIS))

        val viewModel = WeatherDetailViewModel(
            weatherRepository = weatherRepo,
            userSettingsRepository = settingsRepo,
            clock = clock
        )
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiState.collect {}
        }
        advanceUntilIdle()

        assertThat(weatherRepo.resolvePlaceCalls).isEqualTo(1)
        assertThat(viewModel.uiState.value.distanceUnit).isEqualTo(DistanceUnit.IMPERIAL)
        assertThat(viewModel.uiState.value.displayPlaceName).isEqualTo("Budapest")
        assertThat(viewModel.uiState.value.forecastTimeZoneId).isEqualTo("Europe/Budapest")

        viewModel.onRetry()
        assertThat(weatherRepo.refreshCalls).isEqualTo(1)
        collector.cancel()
    }
}
