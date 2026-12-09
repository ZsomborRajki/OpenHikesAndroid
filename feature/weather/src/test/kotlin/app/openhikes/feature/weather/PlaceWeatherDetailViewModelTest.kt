package app.openhikes.feature.weather

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.UserSettings
import app.openhikes.core.model.WeatherBadgeState
import app.openhikes.core.model.WeatherPlaceDescription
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
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlaceWeatherDetailViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val place = WeatherSubject.Place(WeatherTestFixtures.BUDAPEST_COORDINATE, "Budapest")

    @Test
    fun showsTheGivenPlaceWhateverTheBadgeIsAbout() = runTest {
        val snapshot = WeatherTestFixtures.snapshot()
        val hiker = WeatherSubject.Me(WeatherTestFixtures.THUMSEE_COORDINATE)
        val weatherRepo = FakeWeatherRepository(WeatherBadgeState.Reading(snapshot, hiker)).apply {
            placeForecastAnswer = { WeatherBadgeState.Reading(snapshot, it) }
            placeDescription = WeatherPlaceDescription(cityName = "Budapest V.", timeZoneId = "Europe/Budapest")
        }
        val viewModel = viewModel(weatherRepo)
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiState.collect {}
        }
        runCurrent()

        val state = viewModel.uiState.value
        assertThat(state.badgeState.subject).isEqualTo(place)
        assertThat(state.displayPlaceName).isEqualTo("Budapest V.")
        assertThat(state.eyebrow).isEqualTo("Budapest")
        assertThat(state.forecastTimeZoneId).isEqualTo("Europe/Budapest")
        assertThat(weatherRepo.placeForecastRequests).containsExactly(place)
        // Asking about the place never touches what the badge shows.
        assertThat(weatherRepo.badgeState.value.subject).isEqualTo(hiker)
        assertThat(weatherRepo.resolvePlaceCalls).isEqualTo(0)
        collector.cancel()
    }

    @Test
    fun retryAsksForThePlaceAgain() = runTest {
        var failing = true
        val snapshot = WeatherTestFixtures.snapshot()
        val weatherRepo = FakeWeatherRepository().apply {
            placeForecastAnswer = {
                if (failing) WeatherBadgeState.Unavailable(it) else WeatherBadgeState.Reading(snapshot, it)
            }
        }
        val viewModel = viewModel(weatherRepo)
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiState.collect {}
        }
        runCurrent()
        assertThat(viewModel.uiState.value.badgeState).isEqualTo(WeatherBadgeState.Unavailable(place))

        failing = false
        weatherRepo.placeDescription = WeatherPlaceDescription(
            cityName = "Budapest V.",
            timeZoneId = "Europe/Budapest"
        )
        viewModel.onRetry()
        runCurrent()

        assertThat(viewModel.uiState.value.badgeState).isEqualTo(WeatherBadgeState.Reading(snapshot, place))
        assertThat(viewModel.uiState.value.displayPlaceName).isEqualTo("Budapest V.")
        assertThat(viewModel.uiState.value.forecastTimeZoneId).isEqualTo("Europe/Budapest")
        assertThat(weatherRepo.placeForecastRequests).containsExactly(place, place)
        assertThat(weatherRepo.refreshCalls).isEqualTo(0)
        collector.cancel()
    }

    @Test
    fun fallsBackToSnapshotTimeZoneWhenGeocoderReturnsNullTimeZone() = runTest {
        // 2025-06-15T15:30Z is Monday 00:30 in Tokyo and Sunday 08:30 in Los Angeles.
        val now = Instant.parse("2025-06-15T15:30:00Z")
        val tokyo = WeatherSubject.Place(GeoCoordinate(latitude = 35.6762, longitude = 139.6503), "Tokyo")
        val snapshot = WeatherTestFixtures.snapshot(
            nowEpochMillis = now.toEpochMilli(),
            zoneIdString = "Asia/Tokyo"
        )
        val weatherRepo = FakeWeatherRepository().apply {
            placeForecastAnswer = { WeatherBadgeState.Reading(snapshot, it) }
            // Production Android Geocoder returns a city name with a null time zone.
            placeDescription = WeatherPlaceDescription(cityName = "Shinjuku", timeZoneId = null)
        }
        val viewModel = viewModel(weatherRepo = weatherRepo, subject = tokyo, now = now)
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiState.collect {}
        }
        runCurrent()

        val state = viewModel.uiState.value
        assertThat(state.badgeState.subject).isEqualTo(tokyo)
        assertThat(state.displayPlaceName).isEqualTo("Shinjuku")
        assertThat(state.eyebrow).isEqualTo("Tokyo")
        assertThat(state.forecastTimeZoneId).isEqualTo("Asia/Tokyo")
        collector.cancel()
    }

    @Test
    fun fallsBackToSnapshotTimeZoneWhenGeocoderReturnsNullOrBlankZone() = runTest {
        val now = Instant.parse("2025-06-15T15:30:00Z")
        val tokyo = WeatherSubject.Place(GeoCoordinate(latitude = 35.6762, longitude = 139.6503), "Tokyo")
        val snapshot = WeatherTestFixtures.snapshot(
            nowEpochMillis = now.toEpochMilli(),
            zoneIdString = "Asia/Tokyo"
        )
        val nullDescriptionRepo = FakeWeatherRepository().apply {
            placeForecastAnswer = { WeatherBadgeState.Reading(snapshot, it) }
            placeDescription = null
        }
        val nullViewModel = viewModel(weatherRepo = nullDescriptionRepo, subject = tokyo, now = now)
        val nullCollector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            nullViewModel.uiState.collect {}
        }
        runCurrent()
        assertThat(nullViewModel.uiState.value.forecastTimeZoneId).isEqualTo("Asia/Tokyo")
        nullCollector.cancel()

        val blankZoneRepo = FakeWeatherRepository().apply {
            placeForecastAnswer = { WeatherBadgeState.Reading(snapshot, it) }
            placeDescription = WeatherPlaceDescription(cityName = "Shinjuku", timeZoneId = "   ")
        }
        val blankViewModel = viewModel(weatherRepo = blankZoneRepo, subject = tokyo, now = now)
        val blankCollector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            blankViewModel.uiState.collect {}
        }
        runCurrent()
        assertThat(blankViewModel.uiState.value.forecastTimeZoneId).isEqualTo("Asia/Tokyo")
        blankCollector.cancel()
    }

    private fun viewModel(
        weatherRepo: FakeWeatherRepository,
        subject: WeatherSubject.Place = place,
        now: Instant = Instant.ofEpochMilli(WeatherTestFixtures.DEFAULT_NOW_MILLIS)
    ) = PlaceWeatherDetailViewModel(
        place = subject,
        weatherRepository = weatherRepo,
        userSettingsRepository = FakeUserSettingsRepository(UserSettings()),
        clock = TestClock(now)
    )
}
