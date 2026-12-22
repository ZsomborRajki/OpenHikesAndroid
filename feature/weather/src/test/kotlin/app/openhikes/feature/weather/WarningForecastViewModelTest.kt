package app.openhikes.feature.weather

import androidx.lifecycle.SavedStateHandle
import app.openhikes.core.model.OpenedWeatherWarning
import app.openhikes.core.model.PlaceForecastState
import app.openhikes.core.model.UserSettings
import app.openhikes.core.model.WeatherAlertOrigin
import app.openhikes.core.model.WeatherAlerts
import app.openhikes.core.model.WeatherBadgeState
import app.openhikes.core.model.WeatherRefreshStatus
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
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

/** The forecast sheet a tapped severe-weather notification opens, with the warning it carries. */
@OptIn(ExperimentalCoroutinesApi::class)
class WarningForecastViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val now = WeatherTestFixtures.DEFAULT_NOW_MILLIS
    private val storm = WeatherTestFixtures.severeAlert("storm-1", endsAtEpochMillis = now + 3_600_000L)
    private val warning = OpenedWeatherWarning(
        alert = storm,
        origin = WeatherAlertOrigin(WeatherTestFixtures.THUMSEE_COORDINATE, now - 600_000L)
    )
    private val repository = FakeWeatherRepository()
    private val savedState = SavedStateHandle()

    private fun TestScope.stateAt(nowEpochMillis: Long = now): WeatherDetailUiState {
        val viewModel = PlaceWeatherDetailViewModel(
            place = WeatherSubject.Place(warning.origin.coordinate, name = ""),
            warning = warning,
            weatherRepository = repository,
            userSettingsRepository = FakeUserSettingsRepository(UserSettings()),
            clock = TestClock(Instant.ofEpochMilli(nowEpochMillis)),
            savedState = savedState
        )
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }
        runCurrent()
        return viewModel.uiState.value.also { collector.cancel() }
    }

    private fun answer(alerts: WeatherAlerts?) {
        repository.placeForecastAnswer = {
            PlaceForecastState(WeatherBadgeState.Reading(WeatherTestFixtures.snapshot(alerts = alerts), it))
        }
    }

    @Test
    fun withoutAForecastTheWarningIsShownUntilItEnds() = runTest {
        val state = stateAt()
        assertThat(state.warningWithoutForecast).isEqualTo(storm)
        assertThat(state.refreshStatus).isEqualTo(WeatherRefreshStatus.FAILED)
        // Its notification named no place, and none is looked up for it.
        assertThat(state.displayPlaceName).isNull()

        assertThat(stateAt(now + 3_600_000L).warningWithoutForecast).isNull()
    }

    @Test
    fun aForecastWhoseWarningsCouldNotBeCheckedShowsItAsWell() = runTest {
        answer(alerts = null)

        val state = stateAt()

        assertThat(state.snapshot?.standingAlertsAt(now)).isEqualTo(WeatherAlerts.Active(listOf(storm)))
        assertThat(state.warningWithoutForecast).isNull()
    }

    @Test
    fun aWarningWithdrawnSinceIsGoneAndStaysGoneForASheetRestoredOffline() = runTest {
        answer(WeatherAlerts.Clear)
        assertThat(stateAt().snapshot?.alerts).isEqualTo(WeatherAlerts.Clear)

        answer(alerts = null)
        assertThat(stateAt().snapshot?.alerts).isNull()
    }
}
