package app.openhikes.feature.weather

import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RegionalUnits
import app.openhikes.core.model.UserSettings
import app.openhikes.core.model.WeatherBadgeState
import app.openhikes.core.model.WeatherRefreshState
import app.openhikes.core.model.WeatherRefreshStatus
import app.openhikes.core.model.WeatherSubject
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.WeatherTestFixtures
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.testing.android.FakeWeatherRepository
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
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
        val weatherRepo = FakeWeatherRepository().apply {
            publish(WeatherBadgeState.Reading(snapshot, subject), timeZoneId = "Europe/Budapest")
        }
        val settingsRepo = FakeUserSettingsRepository(
            UserSettings(units = RegionalUnits(distance = DistanceUnit.IMPERIAL))
        )
        val clock = TestClock(Instant.ofEpochMilli(WeatherTestFixtures.DEFAULT_NOW_MILLIS))

        val viewModel = WeatherDetailViewModel(
            weatherRepository = weatherRepo,
            userSettingsRepository = settingsRepo,
            clock = clock
        )
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiState.collect {}
        }
        runCurrent()

        assertThat(weatherRepo.resolvePlaceCalls).isEqualTo(1)
        assertThat(viewModel.uiState.value.units.distance).isEqualTo(DistanceUnit.IMPERIAL)
        assertThat(viewModel.uiState.value.displayPlaceName).isEqualTo("Budapest")
        assertThat(viewModel.uiState.value.forecastTimeZoneId).isEqualTo("Europe/Budapest")

        viewModel.onRetry()
        assertThat(weatherRepo.refreshCalls).isEqualTo(1)
        collector.cancel()
    }

    @Test
    fun advancesDisplayedClockOfflineForAgeAndRemainingDaylightWithoutNewReadings() = runTest {
        val initialNow = WeatherTestFixtures.DEFAULT_NOW_MILLIS
        val snapshot = WeatherTestFixtures.snapshot(
            nowEpochMillis = initialNow,
            capturedAtEpochMillis = initialNow
        )
        val civilDuskMillis = requireNotNull(snapshot.daylight?.civilDuskEpochMillis)
        val tenMinBeforeDusk = civilDuskMillis - Duration.ofMinutes(10).toMillis()
        val clock = TestClock(Instant.ofEpochMilli(tenMinBeforeDusk))
        val weatherRepo = FakeWeatherRepository(
            WeatherBadgeState.Reading(
                snapshot.copy(capturedAtEpochMillis = tenMinBeforeDusk),
                WeatherSubject.Place(WeatherTestFixtures.BUDAPEST_COORDINATE, "Budapest")
            )
        )
        val viewModel = WeatherDetailViewModel(
            weatherRepository = weatherRepo,
            userSettingsRepository = FakeUserSettingsRepository(),
            clock = clock
        )

        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiState.collect {}
        }
        runCurrent()
        assertThat(viewModel.uiState.value.nowEpochMillis).isEqualTo(tenMinBeforeDusk)
        assertThat(snapshot.daylight?.remainingLightSeconds(viewModel.uiState.value.nowEpochMillis)).isEqualTo(600L)

        // Advance the wall clock 45 minutes offline with no new weather emission.
        val fortyFiveMinutes = Duration.ofMinutes(45)
        clock.advanceBy(fortyFiveMinutes)
        advanceTimeBy(WeatherDetailViewModel.CLOCK_TICK_INTERVAL_MILLIS)
        runCurrent()

        val updatedNow = viewModel.uiState.value.nowEpochMillis
        assertThat(updatedNow).isEqualTo(tenMinBeforeDusk + fortyFiveMinutes.toMillis())
        assertThat(viewModel.uiState.value.snapshot!!.isStale(updatedNow)).isTrue()
        assertThat(snapshot.daylight?.remainingLightSeconds(updatedNow)).isNull()
        collector.cancel()
    }

    @Test
    fun surfacesRefreshFailureWhileCachedTrailReadingRemainsVisibleAndClearsOnRetry() = runTest {
        val now = WeatherTestFixtures.DEFAULT_NOW_MILLIS
        val trail = WeatherSubject.Trail(WeatherTestFixtures.THUMSEE_COORDINATE, HikeId("h-1"), "Thumsee Loop")
        val cachedSnapshot = WeatherTestFixtures.snapshot(
            nowEpochMillis = now,
            capturedAtEpochMillis = now - Duration.ofMinutes(45).toMillis(),
            temperatureCelsius = 11.0
        )
        val freshSnapshot = WeatherTestFixtures.snapshot(
            nowEpochMillis = now,
            capturedAtEpochMillis = now,
            temperatureCelsius = 17.0
        )
        val weatherRepo = FakeWeatherRepository(WeatherBadgeState.Reading(cachedSnapshot, trail)).apply {
            refreshStateFlow.value = WeatherRefreshState(trail.key, WeatherRefreshStatus.FAILED)
        }
        val viewModel = WeatherDetailViewModel(
            weatherRepository = weatherRepo,
            userSettingsRepository = FakeUserSettingsRepository(),
            clock = TestClock(Instant.ofEpochMilli(now))
        )
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiState.collect {}
        }
        runCurrent()

        assertThat(viewModel.uiState.value.snapshot).isEqualTo(cachedSnapshot)
        assertThat(viewModel.uiState.value.refreshStatus).isEqualTo(WeatherRefreshStatus.FAILED)
        assertThat(viewModel.uiState.value.showRefreshNotice).isTrue()

        viewModel.onRetry()
        weatherRepo.refreshStateFlow.value = WeatherRefreshState(trail.key, WeatherRefreshStatus.REFRESHING)
        runCurrent()
        assertThat(weatherRepo.refreshCalls).isEqualTo(1)
        assertThat(viewModel.uiState.value.showRefreshNotice).isTrue()

        weatherRepo.publish(WeatherBadgeState.Reading(freshSnapshot, trail))
        weatherRepo.refreshStateFlow.value = WeatherRefreshState(trail.key, WeatherRefreshStatus.IDLE)
        runCurrent()
        assertThat(viewModel.uiState.value.snapshot).isEqualTo(freshSnapshot)
        assertThat(viewModel.uiState.value.showRefreshNotice).isFalse()
        collector.cancel()
    }

    @Test
    fun refreshFailureOfPreviousSubjectNeverCarriesIntoNewSubject() = runTest {
        val now = WeatherTestFixtures.DEFAULT_NOW_MILLIS
        val trail = WeatherSubject.Trail(WeatherTestFixtures.THUMSEE_COORDINATE, HikeId("h-1"), "Thumsee Loop")
        val me = WeatherSubject.Me(WeatherTestFixtures.THUMSEE_COORDINATE)
        val snapshot = WeatherTestFixtures.snapshot(nowEpochMillis = now)
        val weatherRepo = FakeWeatherRepository(WeatherBadgeState.Reading(snapshot, trail)).apply {
            refreshStateFlow.value = WeatherRefreshState(trail.key, WeatherRefreshStatus.FAILED)
        }
        val viewModel = WeatherDetailViewModel(
            weatherRepository = weatherRepo,
            userSettingsRepository = FakeUserSettingsRepository(),
            clock = TestClock(Instant.ofEpochMilli(now))
        )
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiState.collect {}
        }
        runCurrent()
        assertThat(viewModel.uiState.value.hasRefreshFailure).isTrue()

        // The badge moves to the hiker before the repository republishes its refresh status.
        weatherRepo.publish(WeatherBadgeState.Reading(snapshot, me))
        runCurrent()
        assertThat(viewModel.uiState.value.refreshStatus).isEqualTo(WeatherRefreshStatus.IDLE)
        assertThat(viewModel.uiState.value.hasRefreshFailure).isFalse()

        weatherRepo.refreshStateFlow.value = WeatherRefreshState(me.key, WeatherRefreshStatus.REFRESHING)
        runCurrent()
        assertThat(viewModel.uiState.value.refreshStatus).isEqualTo(WeatherRefreshStatus.REFRESHING)
        assertThat(viewModel.uiState.value.hasRefreshFailure).isFalse()
        assertThat(viewModel.uiState.value.showRefreshNotice).isFalse()
        collector.cancel()
    }

    @Test
    fun looksTheTownUpAgainOnlyWhenTheForecastMovesAndOnlyWhileTheSheetIsShown() = runTest {
        val now = WeatherTestFixtures.DEFAULT_NOW_MILLIS
        val clock = TestClock(Instant.ofEpochMilli(now))
        val trail = WeatherSubject.Trail(WeatherTestFixtures.THUMSEE_COORDINATE, HikeId("h-1"), "Thumsee Loop")
        val first = WeatherTestFixtures.snapshot(nowEpochMillis = now, temperatureCelsius = 12.0)
        val weatherRepo = FakeWeatherRepository().apply {
            publish(WeatherBadgeState.Reading(first, trail), cityName = "Bad Reichenhall")
        }
        val viewModel = WeatherDetailViewModel(
            weatherRepository = weatherRepo,
            userSettingsRepository = FakeUserSettingsRepository(),
            clock = clock
        )
        // Nothing is looked up before the sheet is collected.
        runCurrent()
        assertThat(weatherRepo.resolvePlaceCalls).isEqualTo(0)
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiState.collect {}
        }
        runCurrent()
        assertThat(weatherRepo.resolvePlaceCalls).isEqualTo(1)
        assertThat(viewModel.uiState.value.displayPlaceName).isEqualTo("Bad Reichenhall")
        assertThat(viewModel.uiState.value.eyebrow).isEqualTo("Thumsee Loop")

        // The badge follows the hiker and the clock ticks; the reading has not moved.
        val walkedOn = trail.copy(coordinate = GeoCoordinate(latitude = 47.744, longitude = 13.019))
        weatherRepo.publish(
            WeatherBadgeState.Reading(first, walkedOn),
            cityName = "Bad Reichenhall",
            readingSource = trail
        )
        clock.advanceBy(Duration.ofMinutes(1))
        advanceTimeBy(WeatherDetailViewModel.CLOCK_TICK_INTERVAL_MILLIS * 2)
        runCurrent()
        assertThat(weatherRepo.resolvePlaceCalls).isEqualTo(1)

        // A reading fetched where the hiker now is lands: the old town is gone with the old
        // reading, the trail's title stands in, and the new place is asked about once.
        val moved = WeatherTestFixtures.snapshot(nowEpochMillis = clock.nowEpochMillis(), temperatureCelsius = 4.0)
        weatherRepo.publish(WeatherBadgeState.Reading(moved, walkedOn))
        runCurrent()
        assertThat(weatherRepo.resolvePlaceCalls).isEqualTo(2)
        assertThat(viewModel.uiState.value.snapshot).isEqualTo(moved)
        assertThat(viewModel.uiState.value.displayPlaceName).isEqualTo("Thumsee Loop")
        assertThat(viewModel.uiState.value.eyebrow).isNull()

        weatherRepo.publish(WeatherBadgeState.Reading(moved, walkedOn), cityName = "Piding")
        runCurrent()
        assertThat(viewModel.uiState.value.displayPlaceName).isEqualTo("Piding")
        assertThat(weatherRepo.resolvePlaceCalls).isEqualTo(2)

        // Closed: a forecast that moves now is nobody's question.
        collector.cancel()
        advanceTimeBy(WeatherDetailViewModel.STOP_TIMEOUT_MILLIS + 1)
        runCurrent()
        val further = walkedOn.copy(coordinate = GeoCoordinate(latitude = 47.8, longitude = 13.019))
        weatherRepo.publish(WeatherBadgeState.Reading(moved, further))
        runCurrent()
        assertThat(weatherRepo.resolvePlaceCalls).isEqualTo(2)
    }
}
