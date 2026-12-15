package app.openhikes.feature.weather

import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.HikeId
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
        runCurrent()

        assertThat(weatherRepo.resolvePlaceCalls).isEqualTo(1)
        assertThat(viewModel.uiState.value.distanceUnit).isEqualTo(DistanceUnit.IMPERIAL)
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

        weatherRepo.badgeStateFlow.value = WeatherBadgeState.Reading(freshSnapshot, trail)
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
        weatherRepo.badgeStateFlow.value = WeatherBadgeState.Reading(snapshot, me)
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
}
