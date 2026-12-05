package app.openhikes.core.data

import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.StoredWeatherReading
import app.openhikes.core.model.WeatherAlertSession
import app.openhikes.core.model.WeatherAlertSummary
import app.openhikes.core.model.WeatherAlerts
import app.openhikes.core.model.WeatherBadgeState
import app.openhikes.core.model.WeatherPlaceDescription
import app.openhikes.core.model.WeatherPollingPolicy
import app.openhikes.core.model.WeatherSubject
import app.openhikes.core.testing.FakeWeatherPlaceNameSource
import app.openhikes.core.testing.FakeWeatherReadingSource
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.WeatherTestFixtures
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DefaultWeatherRepositoryTest {
    private val thumsee = WeatherTestFixtures.THUMSEE_COORDINATE
    private val budapest = WeatherTestFixtures.BUDAPEST_COORDINATE
    private val vienna = WeatherTestFixtures.VIENNA_COORDINATE

    private class InMemoryReadingStore(var stored: StoredWeatherReading? = null) : WeatherReadingStore {
        var saveCount = 0
        override suspend fun load(): StoredWeatherReading? = stored
        override suspend fun save(reading: StoredWeatherReading) {
            saveCount += 1
            stored = reading
        }
    }

    private class RecordingAlertNotifier(var shouldSucceed: Boolean = true) : WeatherAlertNotifier {
        val posted = mutableListOf<Pair<WeatherAlertSummary, String?>>()
        override suspend fun notifySevereAlert(alert: WeatherAlertSummary, placeName: String?): Boolean {
            posted.add(alert to placeName)
            return shouldSucceed
        }
    }

    @Test
    fun restoresLastReadingOnStartAndReusesCachedReadingAcrossFocusSwitches() = runTest {
        val clock = TestClock(Instant.ofEpochMilli(WeatherTestFixtures.DEFAULT_NOW_MILLIS))
        val storedSnapshot = WeatherTestFixtures.snapshot(temperatureCelsius = 9.0)
        val store = InMemoryReadingStore(StoredWeatherReading(storedSnapshot, WeatherSubject.Me(thumsee)))
        val source = FakeWeatherReadingSource { coord ->
            val temp = if (coord == budapest) 24.0 else 15.0
            WeatherTestFixtures.snapshot(nowEpochMillis = clock.nowEpochMillis(), temperatureCelsius = temp)
        }
        val repo = DefaultWeatherRepository(
            readingSource = source,
            placeNameSource = FakeWeatherPlaceNameSource(),
            readingStore = store,
            alertNotifier = RecordingAlertNotifier(),
            launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
            clock = clock,
            appScope = backgroundScope,
            policy = WeatherPollingPolicy.Standard
        )

        repo.start()
        runCurrent()
        val restored = repo.badgeState.value as WeatherBadgeState.Reading
        assertThat(restored.snapshot.temperatureCelsius).isWithin(1e-6).of(9.0)

        // Focus a searched city -> fetches fresh reading and saves to store.
        repo.focusOnPlace(budapest, "Budapest")
        runCurrent()
        val cityState = repo.badgeState.value as WeatherBadgeState.Reading
        assertThat(cityState.snapshot.temperatureCelsius).isWithin(1e-6).of(24.0)
        assertThat(store.saveCount).isEqualTo(1)

        // Switch to a trail, then back to Budapest -> Budapest is served immediately from cache.
        repo.focusOnTrail(HikeId("h-1"), "Thumsee Loop", listOf(thumsee))
        runCurrent()
        assertThat((repo.badgeState.value as WeatherBadgeState.Reading).snapshot.temperatureCelsius)
            .isWithin(1e-6).of(15.0)

        val requestsBeforeReturn = source.requestedCoordinates.size
        repo.focusOnPlace(budapest, "Budapest")
        runCurrent()
        assertThat((repo.badgeState.value as WeatherBadgeState.Reading).snapshot.temperatureCelsius)
            .isWithin(1e-6).of(24.0)
        assertThat(source.requestedCoordinates.size).isEqualTo(requestsBeforeReturn)
    }

    @Test
    fun lateResponseForPreviousSubjectCachesWithoutOverwritingActiveBadge() = runTest {
        val clock = TestClock(Instant.ofEpochMilli(WeatherTestFixtures.DEFAULT_NOW_MILLIS))
        val slowGate = CompletableDeferred<Unit>()
        val source = FakeWeatherReadingSource { coord ->
            if (coord == budapest) {
                slowGate.await()
                WeatherTestFixtures.snapshot(temperatureCelsius = 25.0)
            } else {
                WeatherTestFixtures.snapshot(temperatureCelsius = 11.0)
            }
        }
        val repo = DefaultWeatherRepository(
            readingSource = source,
            placeNameSource = FakeWeatherPlaceNameSource(),
            readingStore = InMemoryReadingStore(),
            alertNotifier = RecordingAlertNotifier(),
            launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
            clock = clock,
            appScope = backgroundScope,
            policy = WeatherPollingPolicy.Standard
        )

        repo.focusOnPlace(budapest, "Budapest")
        runCurrent()
        assertThat(repo.badgeState.value).isInstanceOf(WeatherBadgeState.Loading::class.java)

        // Move focus to Vienna while Budapest is still in flight.
        repo.focusOnPlace(vienna, "Vienna")
        runCurrent()
        val viennaReading = repo.badgeState.value as WeatherBadgeState.Reading
        assertThat(viennaReading.subject.placeName).isEqualTo("Vienna")
        assertThat(viennaReading.snapshot.temperatureCelsius).isWithin(1e-6).of(11.0)

        // Slow Budapest response arrives -> must NOT overwrite Vienna on the badge.
        slowGate.complete(Unit)
        runCurrent()
        assertThat((repo.badgeState.value as WeatherBadgeState.Reading).subject.placeName).isEqualTo("Vienna")

        // Returning to Budapest finds its cached reading immediately with no second fetch.
        val fetches = source.requestedCoordinates.size
        repo.focusOnPlace(budapest, "Budapest")
        runCurrent()
        assertThat((repo.badgeState.value as WeatherBadgeState.Reading).snapshot.temperatureCelsius)
            .isWithin(1e-6).of(25.0)
        assertThat(source.requestedCoordinates.size).isEqualTo(fetches)
    }

    @Test
    fun recordingPinDropsStaleSubjectWhenCoordinateAbsentAndRetryRecoversFromUnavailable() = runTest {
        val clock = TestClock(Instant.ofEpochMilli(WeatherTestFixtures.DEFAULT_NOW_MILLIS))
        var shouldFail = true
        val source = FakeWeatherReadingSource {
            if (shouldFail) throw IOException("offline")
            WeatherTestFixtures.snapshot(temperatureCelsius = 16.0)
        }
        val repo = DefaultWeatherRepository(
            readingSource = source,
            placeNameSource = FakeWeatherPlaceNameSource(),
            readingStore = InMemoryReadingStore(),
            alertNotifier = RecordingAlertNotifier(),
            launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
            clock = clock,
            appScope = backgroundScope,
            policy = WeatherPollingPolicy.Standard
        )

        repo.focusOnPlace(budapest, "Budapest")
        runCurrent()
        assertThat(repo.badgeState.value).isInstanceOf(WeatherBadgeState.Unavailable::class.java)

        // User taps Retry -> clears backoff and recovers.
        shouldFail = false
        repo.refreshNow()
        runCurrent()
        assertThat((repo.badgeState.value as WeatherBadgeState.Reading).snapshot.temperatureCelsius)
            .isWithin(1e-6).of(16.0)

        // Recording starts before any GPS fix -> badge drops Budapest to Idle.
        repo.pinToHiker(null)
        runCurrent()
        assertThat(repo.badgeState.value).isEqualTo(WeatherBadgeState.Idle)
    }

    @Test
    fun resolvesCityForTrailPreservesSearchedPlaceNameAndDeduplicatesSevereAlertNotifications() = runTest {
        val clock = TestClock(Instant.ofEpochMilli(WeatherTestFixtures.DEFAULT_NOW_MILLIS))
        val severe = WeatherTestFixtures.severeAlert()
        val source = FakeWeatherReadingSource {
            WeatherTestFixtures.snapshot(
                nowEpochMillis = clock.nowEpochMillis(),
                alerts = WeatherAlerts.Active(listOf(severe))
            )
        }
        val placeNames = FakeWeatherPlaceNameSource {
            WeatherPlaceDescription(cityName = "Bad Reichenhall", timeZoneId = "Europe/Berlin")
        }
        val notifier = RecordingAlertNotifier(shouldSucceed = false)
        val repo = DefaultWeatherRepository(
            readingSource = source,
            placeNameSource = placeNames,
            readingStore = InMemoryReadingStore(),
            alertNotifier = notifier,
            launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
            clock = clock,
            appScope = backgroundScope,
            policy = WeatherPollingPolicy.Standard
        )

        val hikeId = HikeId("h-1")
        repo.focusOnTrail(hikeId, "Thumsee Loop", listOf(thumsee))
        runCurrent()
        // Browsing session must NOT post severe-weather notifications.
        assertThat(notifier.posted).isEmpty()

        // Resolving place sets city name for a trail.
        repo.resolvePlaceForCurrentSubject()
        assertThat(repo.resolvedCityName.value).isEqualTo("Bad Reichenhall")

        // Walking session tries to post alert; failed delivery retracts mark so retry succeeds once enabled.
        repo.updateAlertSession(WeatherAlertSession.Walking(hikeId))
        runCurrent()
        assertThat(notifier.posted).hasSize(1)

        notifier.shouldSucceed = true
        repo.updateAlertSession(WeatherAlertSession.Browsing)
        runCurrent()
        repo.updateAlertSession(WeatherAlertSession.Walking(hikeId))
        runCurrent()
        assertThat(notifier.posted).hasSize(2)

        // Repeated session notifications do NOT duplicate the already-delivered alert.
        repo.updateAlertSession(WeatherAlertSession.Browsing)
        runCurrent()
        repo.updateAlertSession(WeatherAlertSession.Walking(hikeId))
        runCurrent()
        assertThat(notifier.posted).hasSize(2)

        // Searched place keeps its own name (resolvedCityName stays null).
        repo.focusOnPlace(budapest, "Budapest")
        runCurrent()
        repo.resolvePlaceForCurrentSubject()
        assertThat(repo.resolvedCityName.value).isNull()
        assertThat(repo.daylightForWalk(hikeId, thumsee)).isNotNull()
    }

    @Test
    fun expiryTimerRefreshesCurrentSubjectAutomaticallyAfterFreshnessWindow() = runTest {
        val clock = TestClock(Instant.ofEpochMilli(WeatherTestFixtures.DEFAULT_NOW_MILLIS))
        var temp = 12.0
        val source = FakeWeatherReadingSource {
            WeatherTestFixtures.snapshot(nowEpochMillis = clock.nowEpochMillis(), temperatureCelsius = temp)
        }
        val repo = DefaultWeatherRepository(
            readingSource = source,
            placeNameSource = FakeWeatherPlaceNameSource(),
            readingStore = InMemoryReadingStore(),
            alertNotifier = RecordingAlertNotifier(),
            launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
            clock = clock,
            appScope = backgroundScope,
            policy = WeatherPollingPolicy.Standard
        )

        repo.focusOnPlace(budapest, "Budapest")
        runCurrent()
        assertThat((repo.badgeState.value as WeatherBadgeState.Reading).snapshot.temperatureCelsius)
            .isWithin(1e-6).of(12.0)

        temp = 17.0
        clock.advanceBy(Duration.ofSeconds(WeatherPollingPolicy.Standard.freshnessSeconds))
        advanceTimeBy(WeatherPollingPolicy.Standard.freshnessMillis)
        runCurrent()

        assertThat((repo.badgeState.value as WeatherBadgeState.Reading).snapshot.temperatureCelsius)
            .isWithin(1e-6).of(17.0)
        assertThat(source.requestedCoordinates).hasSize(2)
    }
}
