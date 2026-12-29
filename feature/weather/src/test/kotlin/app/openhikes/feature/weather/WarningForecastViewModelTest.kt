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
import java.time.Duration
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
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

    private val staleWarning = warning.copy(
        origin = warning.origin.copy(checkedAtEpochMillis = now - Duration.ofHours(2).toMillis())
    )

    private fun viewModel(clock: TestClock, warning: OpenedWeatherWarning = this.warning) = PlaceWeatherDetailViewModel(
        place = WeatherSubject.Place(warning.origin.coordinate, name = ""),
        warning = warning,
        weatherRepository = repository,
        userSettingsRepository = FakeUserSettingsRepository(UserSettings()),
        clock = clock,
        savedState = savedState
    )

    private fun TestScope.stateAt(nowEpochMillis: Long = now): WeatherDetailUiState {
        val viewModel = viewModel(TestClock(nowEpochMillis))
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
    fun aStaleCheckShowsItsAgeWhileLoadingAndOfflineUntilTheWarningEnds() = runTest {
        val clock = TestClock(now)
        val state = viewModel(clock, staleWarning).uiState
        assertThat(state.value.badgeState).isInstanceOf(WeatherBadgeState.Loading::class.java)
        assertThat(state.value.warningWithoutForecast).isEqualTo(staleWarning)
        assertThat(state.value.staleWarningCheckAgeSeconds).isEqualTo(7_200L)

        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { state.collect {} }
        runCurrent()
        assertThat(state.value.refreshStatus).isEqualTo(WeatherRefreshStatus.FAILED)
        assertThat(state.value.warningWithoutForecast).isEqualTo(staleWarning)
        assertThat(state.value.staleWarningCheckAgeSeconds).isEqualTo(7_200L)

        clock.advanceBy(Duration.ofHours(1))
        advanceTimeBy(WeatherDetailViewModel.CLOCK_TICK_INTERVAL_MILLIS)
        runCurrent()
        assertThat(state.value.warningWithoutForecast).isNull()
        assertThat(state.value.staleWarningCheckAgeSeconds).isNull()
    }

    @Test
    fun retryingOfflineAndGettingAFreshCheckDropsTheAgeButKeepsTheWarning() = runTest {
        val viewModel = viewModel(TestClock(now), staleWarning)
        val state = viewModel.uiState
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { state.collect {} }
        runCurrent()
        assertThat(state.value.warningWithoutForecast).isEqualTo(staleWarning)
        assertThat(state.value.staleWarningCheckAgeSeconds).isEqualTo(7_200L)

        val alerts = WeatherAlerts.Active(listOf(storm))
        answer(alerts)
        viewModel.onRetry()
        runCurrent()
        assertThat(state.value.snapshot?.standingAlertsAt(now)).isEqualTo(alerts)
        assertThat(state.value.warningWithoutForecast).isNull()
        assertThat(state.value.staleWarningCheckAgeSeconds).isNull()
    }

    @Test
    fun withoutAForecastTheWarningIsShownUntilItEnds() = runTest {
        val state = stateAt()
        assertThat(state.warningWithoutForecast).isEqualTo(warning)
        assertThat(state.staleWarningCheckAgeSeconds).isNull()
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
