package app.openhikes.core.data

import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.weather.OpenMeteoResponseDecoder
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.OpenedWeatherWarning
import app.openhikes.core.model.PlaceForecastState
import app.openhikes.core.model.StoredWeatherReading
import app.openhikes.core.model.WeatherAlertSession
import app.openhikes.core.model.WeatherAlertSummary
import app.openhikes.core.model.WeatherAlerts
import app.openhikes.core.model.WeatherBadgeState
import app.openhikes.core.model.WeatherPlaceDescription
import app.openhikes.core.model.WeatherPollingPolicy
import app.openhikes.core.model.WeatherRefreshStatus
import app.openhikes.core.model.WeatherSubject
import app.openhikes.core.testing.FakeWeatherPlaceNameSource
import app.openhikes.core.testing.FakeWeatherReadingSource
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.WeatherTestFixtures
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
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
        override suspend fun notifySevereAlert(
            warning: OpenedWeatherWarning,
            postIfCurrent: suspend (post: () -> Boolean) -> Boolean
        ): Boolean = postIfCurrent {
            posted.add(warning.alert to warning.placeName)
            shouldSucceed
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
    fun askingAboutTheHikerAgainAndAgainSendsOneRequestAMinute() = runTest {
        val clock = TestClock(Instant.ofEpochMilli(WeatherTestFixtures.DEFAULT_NOW_MILLIS))
        val source = FakeWeatherReadingSource { WeatherTestFixtures.snapshot(nowEpochMillis = clock.nowEpochMillis()) }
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

        repeat(5) {
            repo.focusOnHiker(thumsee)
            runCurrent()
            clock.advanceBy(Duration.ofSeconds(10))
        }
        assertThat(repo.badgeState.value.subject).isEqualTo(WeatherSubject.Me(thumsee))
        assertThat(source.requestedCoordinates).containsExactly(budapest, thumsee).inOrder()

        clock.advanceBy(Duration.ofSeconds(10))
        repo.focusOnHiker(thumsee)
        runCurrent()
        assertThat(source.requestedCoordinates).containsExactly(budapest, thumsee, thumsee).inOrder()
    }

    @Test
    fun aPlaceForecastShowsThePlaceWhileARecordingKeepsTheBadgeOnTheHiker() = runTest {
        val clock = TestClock(Instant.ofEpochMilli(WeatherTestFixtures.DEFAULT_NOW_MILLIS))
        val source = FakeWeatherReadingSource { coord ->
            WeatherTestFixtures.snapshot(temperatureCelsius = if (coord == budapest) 24.0 else 15.0)
        }
        val placeNames = FakeWeatherPlaceNameSource { WeatherPlaceDescription(cityName = "Budapest") }
        val repo = DefaultWeatherRepository(
            readingSource = source,
            placeNameSource = placeNames,
            readingStore = InMemoryReadingStore(),
            alertNotifier = RecordingAlertNotifier(),
            launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
            clock = clock,
            appScope = backgroundScope,
            policy = WeatherPollingPolicy.Standard
        )
        repo.pinToHiker(thumsee)
        runCurrent()
        val place = WeatherSubject.Place(budapest, "Budapest")

        val states = repo.placeForecast(place).toList()
        runCurrent()

        assertThat(states.first()).isEqualTo(
            PlaceForecastState(
                badgeState = WeatherBadgeState.Loading(place),
                refreshStatus = WeatherRefreshStatus.REFRESHING
            )
        )
        assertThat(states.last().refreshStatus).isEqualTo(WeatherRefreshStatus.IDLE)
        val reading = states.last().badgeState as WeatherBadgeState.Reading
        assertThat(reading.subject).isEqualTo(place)
        assertThat(reading.snapshot.temperatureCelsius).isWithin(1e-6).of(24.0)
        assertThat(repo.badgeState.value.subject).isInstanceOf(WeatherSubject.Me::class.java)
        assertThat(repo.describePlace(place)?.cityName).isEqualTo("Budapest")

        // Opened again, the place's forecast starts from the reading it already fetched while refreshing.
        assertThat(repo.placeForecast(place).first()).isEqualTo(
            PlaceForecastState(badgeState = reading, refreshStatus = WeatherRefreshStatus.REFRESHING)
        )
    }

    @Test
    fun aPlaceForecastThatCannotBeFetchedReportsThePlaceUnavailable() = runTest {
        val clock = TestClock(Instant.ofEpochMilli(WeatherTestFixtures.DEFAULT_NOW_MILLIS))
        val repo = DefaultWeatherRepository(
            readingSource = FakeWeatherReadingSource { throw IOException("offline") },
            placeNameSource = FakeWeatherPlaceNameSource(),
            readingStore = InMemoryReadingStore(),
            alertNotifier = RecordingAlertNotifier(),
            launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
            clock = clock,
            appScope = backgroundScope,
            policy = WeatherPollingPolicy.Standard
        )
        val place = WeatherSubject.Place(budapest, "Budapest")

        assertThat(repo.placeForecast(place).toList().last()).isEqualTo(
            PlaceForecastState(
                badgeState = WeatherBadgeState.Unavailable(place),
                refreshStatus = WeatherRefreshStatus.FAILED
            )
        )
    }

    @Test
    fun aPlaceForecastWithStaleCachedReadingReportsFailureWithoutHidingCacheAndRefreshesOnRetry() = runTest {
        val clock = TestClock(Instant.ofEpochMilli(WeatherTestFixtures.DEFAULT_NOW_MILLIS))
        var shouldFail = false
        var placeTemperature = 12.0
        val source = FakeWeatherReadingSource { coord ->
            if (coord == budapest && shouldFail) throw IOException("offline")
            val temp = if (coord == budapest) placeTemperature else 15.0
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
        repo.pinToHiker(thumsee)
        runCurrent()
        val place = WeatherSubject.Place(budapest, "Budapest")

        val initialStates = repo.placeForecast(place).toList()
        runCurrent()
        val cachedReading = initialStates.last().badgeState as WeatherBadgeState.Reading
        assertThat(cachedReading.snapshot.temperatureCelsius).isWithin(1e-6).of(12.0)

        // Advance past staleness while offline and reopen the place forecast.
        clock.advanceBy(Duration.ofMinutes(45))
        shouldFail = true
        val failedStates = repo.placeForecast(place).toList()
        runCurrent()

        assertThat(failedStates).containsExactly(
            PlaceForecastState(badgeState = cachedReading, refreshStatus = WeatherRefreshStatus.REFRESHING),
            PlaceForecastState(badgeState = cachedReading, refreshStatus = WeatherRefreshStatus.FAILED)
        ).inOrder()
        assertThat(cachedReading.snapshot.isStale(clock.nowEpochMillis())).isTrue()
        assertThat(repo.badgeState.value.subject).isInstanceOf(WeatherSubject.Me::class.java)

        // Restore connectivity and retry the place forecast.
        shouldFail = false
        placeTemperature = 22.0
        val recoveredStates = repo.placeForecast(place).toList()
        runCurrent()

        assertThat(recoveredStates.first()).isEqualTo(
            PlaceForecastState(badgeState = cachedReading, refreshStatus = WeatherRefreshStatus.REFRESHING)
        )
        val refreshedState = recoveredStates.last()
        assertThat(refreshedState.refreshStatus).isEqualTo(WeatherRefreshStatus.IDLE)
        val refreshedReading = refreshedState.badgeState as WeatherBadgeState.Reading
        assertThat(refreshedReading.snapshot.temperatureCelsius).isWithin(1e-6).of(22.0)
        assertThat(refreshedReading.snapshot.isStale(clock.nowEpochMillis())).isFalse()
    }

    @Test
    fun badgeRefreshStatusTracksFailedCachedRefreshAndClearsOnManualRetry() = runTest {
        val clock = TestClock(Instant.ofEpochMilli(WeatherTestFixtures.DEFAULT_NOW_MILLIS))
        var shouldFail = false
        var temp = 12.0
        val source = FakeWeatherReadingSource {
            if (shouldFail) throw IOException("offline")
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

        repo.focusOnTrail(HikeId("h-1"), "Thumsee Loop", listOf(thumsee))
        runCurrent()
        assertThat(repo.refreshState.value.status).isEqualTo(WeatherRefreshStatus.IDLE)
        assertThat((repo.badgeState.value as WeatherBadgeState.Reading).snapshot.temperatureCelsius)
            .isWithin(1e-6).of(12.0)

        // Refresh fails after freshness expires -> cached reading stays visible and status marks failure.
        shouldFail = true
        clock.advanceBy(Duration.ofSeconds(WeatherPollingPolicy.Standard.freshnessSeconds))
        advanceTimeBy(WeatherPollingPolicy.Standard.freshnessMillis)
        runCurrent()
        assertThat((repo.badgeState.value as WeatherBadgeState.Reading).snapshot.temperatureCelsius)
            .isWithin(1e-6).of(12.0)
        assertThat(repo.refreshState.value.status).isEqualTo(WeatherRefreshStatus.FAILED)

        // Connectivity returns and hiker taps Retry -> recovers and clears failure status.
        shouldFail = false
        temp = 19.0
        repo.refreshNow()
        runCurrent()
        assertThat((repo.badgeState.value as WeatherBadgeState.Reading).snapshot.temperatureCelsius)
            .isWithin(1e-6).of(19.0)
        assertThat(repo.refreshState.value.status).isEqualTo(WeatherRefreshStatus.IDLE)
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
            WeatherPlaceDescription(cityName = "Bad Reichenhall")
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
        assertThat(repo.placedBadge.value.cityName).isEqualTo("Bad Reichenhall")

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

        // Searched place keeps its own name (no town on the badge).
        repo.focusOnPlace(budapest, "Budapest")
        runCurrent()
        repo.resolvePlaceForCurrentSubject()
        assertThat(repo.placedBadge.value.cityName).isNull()
        val walkDaylight = repo.daylightForWalk(hikeId, thumsee)
        assertThat(walkDaylight).isNotNull()
        assertThat(walkDaylight?.timeZoneId).isEqualTo(WeatherTestFixtures.BERLIN_ZONE)
    }

    @Test
    fun daylightForWalkKeepsWalkTimeZoneWhenBadgeFocusesAnotherTimeZone() = runTest {
        val clock = TestClock(Instant.ofEpochMilli(WeatherTestFixtures.DEFAULT_NOW_MILLIS))
        val yosemite = GeoCoordinate(latitude = 37.8651, longitude = -119.5383)
        val source = FakeWeatherReadingSource { coord ->
            val zone = if (coord.longitude < 0.0) "America/Los_Angeles" else WeatherTestFixtures.BERLIN_ZONE
            WeatherTestFixtures.snapshot(
                nowEpochMillis = clock.nowEpochMillis(),
                zoneIdString = zone
            )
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

        val hikeId = HikeId("bavaria-walk")
        repo.focusOnTrail(hikeId, "Thumsee Loop", listOf(thumsee))
        runCurrent()
        repo.focusOnPlace(yosemite, "Yosemite")
        runCurrent()

        assertThat(repo.placedBadge.value.timeZoneId).isEqualTo("America/Los_Angeles")
        val walkDaylight = repo.daylightForWalk(hikeId, thumsee)
        assertThat(walkDaylight?.daylight?.civilDuskEpochMillis).isNotNull()
        assertThat(walkDaylight?.timeZoneId).isEqualTo(WeatherTestFixtures.BERLIN_ZONE)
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

    @Test
    fun persistsDisplayedReadingsInPublicationOrderWithoutOverlappingWrites() = runTest {
        val clock = TestClock(Instant.ofEpochMilli(WeatherTestFixtures.DEFAULT_NOW_MILLIS))
        val firstSaveStarted = CompletableDeferred<Unit>()
        val releaseFirstSave = CompletableDeferred<Unit>()
        var activeSaves = 0
        var maxConcurrentSaves = 0
        val savedPlaces = mutableListOf<String?>()
        val gatedStore = object : WeatherReadingStore {
            var lastStored: StoredWeatherReading? = null
            override suspend fun load(): StoredWeatherReading? = lastStored
            override suspend fun save(reading: StoredWeatherReading) {
                activeSaves += 1
                maxConcurrentSaves = maxOf(maxConcurrentSaves, activeSaves)
                try {
                    if (reading.subject.placeName == "Budapest") {
                        firstSaveStarted.complete(Unit)
                        releaseFirstSave.await()
                    }
                    lastStored = reading
                    savedPlaces.add(reading.subject.placeName)
                } finally {
                    activeSaves -= 1
                }
            }
        }
        val source = FakeWeatherReadingSource { coord ->
            val temp = if (coord == budapest) 24.0 else 15.0
            WeatherTestFixtures.snapshot(nowEpochMillis = clock.nowEpochMillis(), temperatureCelsius = temp)
        }
        val repo = DefaultWeatherRepository(
            readingSource = source,
            placeNameSource = FakeWeatherPlaceNameSource(),
            readingStore = gatedStore,
            alertNotifier = RecordingAlertNotifier(),
            launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
            clock = clock,
            appScope = backgroundScope,
            policy = WeatherPollingPolicy.Standard
        )

        repo.focusOnPlace(budapest, "Budapest")
        runCurrent()
        assertThat(firstSaveStarted.isCompleted).isTrue()

        // Vienna is displayed while Budapest's disk write is still in progress.
        repo.focusOnPlace(vienna, "Vienna")
        runCurrent()
        assertThat((repo.badgeState.value as WeatherBadgeState.Reading).subject.placeName).isEqualTo("Vienna")
        // Vienna must wait behind Budapest instead of overlapping on the shared temp file.
        assertThat(maxConcurrentSaves).isEqualTo(1)
        assertThat(savedPlaces).isEmpty()

        releaseFirstSave.complete(Unit)
        runCurrent()
        assertThat(maxConcurrentSaves).isEqualTo(1)
        assertThat(savedPlaces).containsExactly("Budapest", "Vienna").inOrder()
        assertThat(gatedStore.lastStored?.subject?.placeName).isEqualTo("Vienna")
    }

    @Test
    fun stationaryGpsJitterDoesNotArmSixtySecondMovementRefresh() = runTest {
        val clock = TestClock(Instant.ofEpochMilli(WeatherTestFixtures.DEFAULT_NOW_MILLIS))
        val source = FakeWeatherReadingSource {
            WeatherTestFixtures.snapshot(nowEpochMillis = clock.nowEpochMillis(), temperatureCelsius = 12.0)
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

        repo.defaultToHiker(thumsee)
        runCurrent()
        assertThat(source.requestedCoordinates).hasSize(1)

        // ~11 cm GPS jitter must NOT arm the 60-second movement refresh interval.
        val jitter = app.openhikes.core.model.GeoCoordinate(thumsee.latitude + 0.000001, thumsee.longitude)
        repo.hikerMoved(jitter)
        runCurrent()

        clock.advanceBy(Duration.ofSeconds(65))
        advanceTimeBy(65_000L)
        runCurrent()
        assertThat(source.requestedCoordinates).hasSize(1)

        // Walking ~805 m (>= 500 m threshold) triggers a movement refresh once past the 60-second floor.
        val walked = app.openhikes.core.model.GeoCoordinate(thumsee.latitude + 0.006, thumsee.longitude + 0.006)
        repo.hikerMoved(walked)
        runCurrent()
        assertThat(source.requestedCoordinates).hasSize(2)
    }

    @Test
    fun fileStoreRoundTripsPartialReadingAndUnusableRefreshRetainsAgedCacheOrShowsUnavailable() = runTest {
        val tempDir = Files.createTempDirectory("weather-store-test").toFile()
        try {
            val cacheFile = File(tempDir, FileWeatherReadingStore.FILE_NAME)
            val dispatcher = kotlinx.coroutines.test.UnconfinedTestDispatcher(testScheduler)
            val clock = TestClock(Instant.ofEpochMilli(WeatherTestFixtures.DEFAULT_NOW_MILLIS))
            val launchConfig = LaunchConfigHolder(LaunchConfig.Production)
            val store = FileWeatherReadingStore(cacheFile, launchConfig, dispatcher)
            var payloadJson = """{"current":{"time":1750000000,"temperature_2m":12.4}}"""
            val source = FakeWeatherReadingSource { OpenMeteoResponseDecoder.decode(payloadJson) }
            val makeRepo = {
                DefaultWeatherRepository(
                    readingSource = source,
                    placeNameSource = FakeWeatherPlaceNameSource(),
                    readingStore = store,
                    alertNotifier = RecordingAlertNotifier(),
                    launchConfigHolder = launchConfig,
                    clock = clock,
                    appScope = backgroundScope,
                    policy = WeatherPollingPolicy.Standard
                )
            }
            val writerRepo = makeRepo()
            writerRepo.focusOnPlace(budapest, "Budapest")
            runCurrent()
            val savedReading = writerRepo.badgeState.value as WeatherBadgeState.Reading
            assertThat(savedReading.snapshot.temperatureCelsius).isWithin(1e-6).of(12.4)
            assertThat(savedReading.snapshot.conditionCode).isNull()
            assertThat(savedReading.snapshot.conditions.pressureHpa).isNull()

            clock.advanceBy(Duration.ofMinutes(45))
            payloadJson = """{"current":{"time":1750002700,"temperature_2m":null}}"""
            val restoredRepo = makeRepo()
            restoredRepo.start()
            runCurrent()
            val restored = restoredRepo.badgeState.value as WeatherBadgeState.Reading
            assertThat(restored.snapshot).isEqualTo(savedReading.snapshot)
            assertThat(restored.snapshot.isStale(clock.nowEpochMillis())).isTrue()

            restoredRepo.focusOnPlace(budapest, "Budapest")
            runCurrent()
            val retained = restoredRepo.badgeState.value as WeatherBadgeState.Reading
            assertThat(retained.snapshot).isEqualTo(savedReading.snapshot)
            assertThat(restoredRepo.refreshState.value.status).isEqualTo(WeatherRefreshStatus.FAILED)

            val uncachedPlace = WeatherSubject.Place(vienna, "Vienna")
            val uncachedState = restoredRepo.placeForecast(uncachedPlace).toList().last()
            assertThat(uncachedState).isEqualTo(
                PlaceForecastState(
                    badgeState = WeatherBadgeState.Unavailable(uncachedPlace),
                    refreshStatus = WeatherRefreshStatus.FAILED
                )
            )
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
