package app.openhikes.feature.weather

import androidx.lifecycle.SavedStateHandle
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.PlaceForecastState
import app.openhikes.core.model.UserSettings
import app.openhikes.core.model.WeatherBadgeState
import app.openhikes.core.model.WeatherPlaceDescription
import app.openhikes.core.model.WeatherRefreshStatus
import app.openhikes.core.model.WeatherSnapshot
import app.openhikes.core.model.WeatherSubject
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.WeatherTestFixtures
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.testing.android.FakeWeatherRepository
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flow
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
            placeForecastAnswer = { PlaceForecastState(WeatherBadgeState.Reading(snapshot, it)) }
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
        assertThat(state.showRefreshNotice).isFalse()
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
                if (failing) {
                    PlaceForecastState(WeatherBadgeState.Unavailable(it), WeatherRefreshStatus.FAILED)
                } else {
                    PlaceForecastState(WeatherBadgeState.Reading(snapshot, it), WeatherRefreshStatus.IDLE)
                }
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
    fun failedRefreshKeepsStaleCachedReadingVisibleAndRetryReplacesItWithFreshForecast() = runTest {
        val now = WeatherTestFixtures.DEFAULT_NOW_MILLIS
        val staleSnapshot = snapshotAt(now, ageMinutes = 45L, temperatureCelsius = 12.0)
        val freshSnapshot = snapshotAt(now, ageMinutes = 0L, temperatureCelsius = 22.0)
        val retryGate = CompletableDeferred<Unit>()
        val weatherRepo = stagedRetryRepository(staleSnapshot, freshSnapshot, retryGate)
        val viewModel = viewModel(weatherRepo)
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiState.collect {}
        }
        runCurrent()

        val failedState = viewModel.uiState.value
        assertThat(failedState.snapshot).isEqualTo(staleSnapshot)
        assertThat(failedState.isReadingStale).isTrue()
        assertThat(failedState.refreshStatus).isEqualTo(WeatherRefreshStatus.FAILED)
        assertThat(failedState.hasRefreshFailure).isTrue()
        assertThat(failedState.showRefreshNotice).isTrue()

        weatherRepo.placeDescription = WeatherPlaceDescription(
            cityName = "Budapest V.",
            timeZoneId = "Europe/Budapest"
        )
        viewModel.onRetry()
        runCurrent()
        assertThat(viewModel.uiState.value.snapshot).isEqualTo(staleSnapshot)
        assertThat(viewModel.uiState.value.refreshStatus).isEqualTo(WeatherRefreshStatus.REFRESHING)
        assertThat(viewModel.uiState.value.showRefreshNotice).isTrue()

        retryGate.complete(Unit)
        runCurrent()
        val recoveredState = viewModel.uiState.value
        assertThat(recoveredState.snapshot).isEqualTo(freshSnapshot)
        assertThat(recoveredState.isReadingStale).isFalse()
        assertThat(recoveredState.refreshStatus).isEqualTo(WeatherRefreshStatus.IDLE)
        assertThat(recoveredState.hasRefreshFailure).isFalse()
        assertThat(recoveredState.showRefreshNotice).isFalse()
        assertThat(recoveredState.displayPlaceName).isEqualTo("Budapest V.")
        assertThat(weatherRepo.placeForecastRequests).containsExactly(place, place)
        collector.cancel()
    }

    private fun snapshotAt(now: Long, ageMinutes: Long, temperatureCelsius: Double) = WeatherTestFixtures.snapshot(
        nowEpochMillis = now,
        capturedAtEpochMillis = now - Duration.ofMinutes(ageMinutes).toMillis(),
        temperatureCelsius = temperatureCelsius
    )

    private fun stagedRetryRepository(
        staleSnapshot: WeatherSnapshot,
        freshSnapshot: WeatherSnapshot,
        retryGate: CompletableDeferred<Unit>
    ): FakeWeatherRepository {
        var attempt = 0
        return FakeWeatherRepository().apply {
            placeForecastFlow = { requested ->
                attempt += 1
                flow {
                    val cachedState = WeatherBadgeState.Reading(staleSnapshot, requested)
                    emit(PlaceForecastState(cachedState, WeatherRefreshStatus.REFRESHING))
                    if (attempt == 1) {
                        emit(PlaceForecastState(cachedState, WeatherRefreshStatus.FAILED))
                    } else {
                        retryGate.await()
                        emit(
                            PlaceForecastState(
                                badgeState = WeatherBadgeState.Reading(freshSnapshot, requested),
                                refreshStatus = WeatherRefreshStatus.IDLE
                            )
                        )
                    }
                }
            }
        }
    }

    @Test
    fun retryPreservesPreviouslyShownReadingEvenIfStreamEmitsLoadingFirst() = runTest {
        val now = WeatherTestFixtures.DEFAULT_NOW_MILLIS
        val cachedSnapshot = WeatherTestFixtures.snapshot(
            nowEpochMillis = now,
            capturedAtEpochMillis = now - Duration.ofMinutes(5).toMillis(),
            temperatureCelsius = 14.0
        )
        val freshSnapshot = WeatherTestFixtures.snapshot(
            nowEpochMillis = now,
            capturedAtEpochMillis = now,
            temperatureCelsius = 19.0
        )
        val retryGate = CompletableDeferred<Unit>()
        var attempt = 0
        val weatherRepo = FakeWeatherRepository().apply {
            placeForecastFlow = { requested ->
                attempt += 1
                flow {
                    if (attempt == 1) {
                        emit(
                            PlaceForecastState(
                                badgeState = WeatherBadgeState.Reading(cachedSnapshot, requested),
                                refreshStatus = WeatherRefreshStatus.FAILED
                            )
                        )
                    } else {
                        emit(
                            PlaceForecastState(
                                badgeState = WeatherBadgeState.Loading(requested),
                                refreshStatus = WeatherRefreshStatus.REFRESHING
                            )
                        )
                        retryGate.await()
                        emit(
                            PlaceForecastState(
                                badgeState = WeatherBadgeState.Reading(freshSnapshot, requested),
                                refreshStatus = WeatherRefreshStatus.IDLE
                            )
                        )
                    }
                }
            }
        }
        val viewModel = viewModel(weatherRepo)
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiState.collect {}
        }
        runCurrent()
        assertThat(viewModel.uiState.value.showRefreshNotice).isTrue()

        viewModel.onRetry()
        runCurrent()
        assertThat(viewModel.uiState.value.snapshot).isEqualTo(cachedSnapshot)
        assertThat(viewModel.uiState.value.refreshStatus).isEqualTo(WeatherRefreshStatus.REFRESHING)
        assertThat(viewModel.uiState.value.showRefreshNotice).isTrue()

        retryGate.complete(Unit)
        runCurrent()
        assertThat(viewModel.uiState.value.snapshot).isEqualTo(freshSnapshot)
        assertThat(viewModel.uiState.value.showRefreshNotice).isFalse()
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
            placeForecastAnswer = { PlaceForecastState(WeatherBadgeState.Reading(snapshot, it)) }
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
            placeForecastAnswer = { PlaceForecastState(WeatherBadgeState.Reading(snapshot, it)) }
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
            placeForecastAnswer = { PlaceForecastState(WeatherBadgeState.Reading(snapshot, it)) }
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
        savedState = SavedStateHandle(),
        place = subject,
        weatherRepository = weatherRepo,
        userSettingsRepository = FakeUserSettingsRepository(UserSettings()),
        clock = TestClock(now)
    )
}
