package app.openhikes.core.data

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeListSort
import app.openhikes.core.model.RouteColoring
import app.openhikes.core.model.SharedRecordingSnapshot
import app.openhikes.core.model.SharedTrailSnapshot
import app.openhikes.core.model.SharedWeatherReading
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.UserSettings
import app.openhikes.core.model.WalkShareLayout
import app.openhikes.core.model.WeatherBadgeState
import app.openhikes.core.model.WeatherConditionCode
import app.openhikes.core.model.WeatherConditions
import app.openhikes.core.model.WeatherIcon
import app.openhikes.core.model.WeatherSnapshot
import app.openhikes.core.model.WeatherSubject
import app.openhikes.core.model.WeatherUvIndex
import app.openhikes.core.model.WeatherWind
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import org.junit.Test

class WidgetWeatherPublisherTest {
    private val baseEpoch = 1_750_000_000_000L

    private fun weatherSnapshot(tempCelsius: Double, capturedAt: Long = baseEpoch): WeatherSnapshot = WeatherSnapshot(
        icon = WeatherIcon.CLEAR_DAY,
        temperatureCelsius = tempCelsius,
        conditionCode = WeatherConditionCode.CLEAR_SKY,
        isDaylight = true,
        capturedAtEpochMillis = capturedAt,
        conditions = WeatherConditions(
            apparentTemperatureCelsius = tempCelsius,
            dewPointCelsius = 4.0,
            humidityFraction = 0.5,
            cloudCoverFraction = 0.1,
            pressureHpa = 1015.0,
            uvIndex = WeatherUvIndex(3),
            visibilityMeters = 10_000.0,
            precipitationMmPerHour = 0.0,
            wind = WeatherWind(speedMetersPerSecond = 2.0, directionDegrees = 90.0)
        )
    )

    @Test
    fun onlyASettingsReadFailureFallsBackToCelsius() = runTest {
        val store = LocalWidgetStore()
        val dispatcher = LocalWidgetDispatcher(store)
        val clock = TestClock(Instant.ofEpochMilli(baseEpoch))
        val reading = WeatherBadgeState.Reading(weatherSnapshot(9.0), WeatherSubject.Me(GeoCoordinate(47.0, 12.0)))
        fun failing(error: Exception): WidgetWeatherPublisher {
            val settings = object : UserSettingsRepository by LocalUserSettingsRepo() {
                override val userSettings = flow<UserSettings> { throw error }
            }
            return WidgetWeatherPublisher(store, dispatcher, settings, clock)
        }

        val cancelled = CancellationException("stopped")
        assertThat(runCatching { failing(cancelled).publish(reading) }.exceptionOrNull()).isSameInstanceAs(cancelled)
        assertThat(store.loadWeather()).isNull()
        assertThat(failing(IOException()).publish(reading)).isTrue()
        assertThat(store.loadWeather()?.temperatureCelsius).isEqualTo(9.0)
    }

    @Test
    fun writesEveryReadingButRequestsRedrawOnlyWhenRenderedTemperatureOrSubjectChanges() = runTest {
        val store = LocalWidgetStore()
        val dispatcher = LocalWidgetDispatcher(store)
        val settings = LocalUserSettingsRepo(UserSettings())
        val clock = TestClock(Instant.ofEpochMilli(baseEpoch))
        val publisher = WidgetWeatherPublisher(store, dispatcher, settings, clock)

        val trailSubject = WeatherSubject.Trail(GeoCoordinate(47.63, 12.86), HikeId("h1"), "Thumsee")
        val firstRedrew = publisher.publish(WeatherBadgeState.Reading(weatherSnapshot(12.1), trailSubject))
        assertThat(firstRedrew).isTrue()
        assertThat(dispatcher.trailUpdates).isEqualTo(1)
        assertThat(dispatcher.scheduledExpiry).isEqualTo(baseEpoch + SharedWeatherReading.MAXIMUM_AGE_MILLIS)

        // Sub-degree change rounding to the same 12 °C writes disk but skips widget redraw.
        val secondRedrew = publisher.publish(
            WeatherBadgeState.Reading(weatherSnapshot(12.4, capturedAt = baseEpoch + 60_000L), trailSubject)
        )
        assertThat(secondRedrew).isFalse()
        assertThat(dispatcher.trailUpdates).isEqualTo(1)
        assertThat(store.loadWeather()?.temperatureCelsius).isEqualTo(12.4)

        // Same temperature for a different subject changes which placed widget draws it -> redraws.
        val placeSubject = WeatherSubject.Place(GeoCoordinate(48.13, 11.58), "Munich")
        val thirdRedrew = publisher.publish(WeatherBadgeState.Reading(weatherSnapshot(12.4), placeSubject))
        assertThat(thirdRedrew).isTrue()
        assertThat(dispatcher.trailUpdates).isEqualTo(2)
    }

    @Test
    fun loadingHoldsExistingCornerWhileUnavailableClearsAndCancelsExpiry() = runTest {
        val store = LocalWidgetStore()
        val dispatcher = LocalWidgetDispatcher(store)
        val settings = LocalUserSettingsRepo()
        val clock = TestClock(Instant.ofEpochMilli(baseEpoch))
        val publisher = WidgetWeatherPublisher(store, dispatcher, settings, clock)

        val hiker = WeatherSubject.Me(GeoCoordinate(47.63, 12.86))
        publisher.publish(WeatherBadgeState.Reading(weatherSnapshot(15.0), hiker))
        assertThat(dispatcher.trailUpdates).isEqualTo(1)

        val loadingRedrew = publisher.publish(WeatherBadgeState.Loading(hiker))
        assertThat(loadingRedrew).isFalse()
        assertThat(store.loadWeather()?.temperatureCelsius).isEqualTo(15.0)
        assertThat(dispatcher.trailUpdates).isEqualTo(1)

        val unavailableRedrew = publisher.publish(WeatherBadgeState.Unavailable(hiker))
        assertThat(unavailableRedrew).isTrue()
        assertThat(store.loadWeather()).isNull()
        assertThat(dispatcher.scheduledExpiry).isNull()
        assertThat(dispatcher.trailUpdates).isEqualTo(2)
    }

    @Test
    fun freshReadingMatchingAnExpiredReadingsTemperatureTriggersRedraw() = runTest {
        val store = LocalWidgetStore()
        val dispatcher = LocalWidgetDispatcher(store)
        val settings = LocalUserSettingsRepo()
        val clock = TestClock(Instant.ofEpochMilli(baseEpoch))
        val publisher = WidgetWeatherPublisher(store, dispatcher, settings, clock)

        val hiker = WeatherSubject.Me(GeoCoordinate(47.63, 12.86))
        publisher.publish(WeatherBadgeState.Reading(weatherSnapshot(15.0, capturedAt = baseEpoch), hiker))
        assertThat(dispatcher.trailUpdates).isEqualTo(1)

        // Advance past 3-hour expiry: corner is now empty, so a fresh 15 °C reading must redraw.
        clock.advanceBy(Duration.ofHours(4))
        val refreshedAt = clock.nowEpochMillis()
        val redrew = publisher.publish(
            WeatherBadgeState.Reading(weatherSnapshot(15.0, capturedAt = refreshedAt), hiker)
        )
        assertThat(redrew).isTrue()
        assertThat(dispatcher.trailUpdates).isEqualTo(2)
    }

    @Test
    fun failedDiskWriteSpendsNoRedraw() = runTest {
        val store = LocalWidgetStore(failWeatherWrites = true)
        val dispatcher = LocalWidgetDispatcher(store)
        val settings = LocalUserSettingsRepo()
        val clock = TestClock(Instant.ofEpochMilli(baseEpoch))
        val publisher = WidgetWeatherPublisher(store, dispatcher, settings, clock)

        val hiker = WeatherSubject.Me(GeoCoordinate(47.63, 12.86))
        val redrew = publisher.publish(WeatherBadgeState.Reading(weatherSnapshot(18.0), hiker))
        assertThat(redrew).isFalse()
        assertThat(dispatcher.trailUpdates).isEqualTo(0)
    }

    private class LocalWidgetStore(private val failWeatherWrites: Boolean = false) : WidgetSnapshotStore {
        private val versionFlow = MutableStateFlow(0L)
        override val snapshotVersion: StateFlow<Long> = versionFlow
        private var weather: SharedWeatherReading? = null
        override suspend fun loadSelectedTrail(): SharedTrailSnapshot? = null
        override suspend fun saveSelectedTrail(snapshot: SharedTrailSnapshot) = Unit
        override suspend fun clearSelectedTrail(expectedHikeId: HikeId?) = false
        override suspend fun loadPinnedTrail(hikeId: HikeId): SharedTrailSnapshot? = null
        override suspend fun savePinnedTrail(snapshot: SharedTrailSnapshot): Result<Unit> = Result.success(Unit)
        override suspend fun removePinnedTrail(hikeId: HikeId) = Unit
        override suspend fun listPinnedHikeIds(): Set<HikeId> = emptySet()
        override suspend fun prunePinnedTrails(validHikeIds: Set<HikeId>) = Unit
        override suspend fun loadRecording(): SharedRecordingSnapshot? = null
        override suspend fun saveRecording(snapshot: SharedRecordingSnapshot) = Unit
        override suspend fun clearRecording(sessionId: String?): Boolean = false
        override suspend fun loadWeather(): SharedWeatherReading? = weather
        override suspend fun saveWeather(reading: SharedWeatherReading) {
            if (!failWeatherWrites) weather = reading
        }
        override suspend fun clearWeather() {
            if (!failWeatherWrites) weather = null
        }
    }

    private class LocalWidgetDispatcher(private val store: WidgetSnapshotStore) : WidgetUpdateDispatcher {
        var trailUpdates = 0
        var scheduledExpiry: Long? = null
        override fun requestTrailWidgetUpdate() {
            trailUpdates += 1
        }
        override suspend fun requestTrailWidgetUpdateUnlessRecording(): Boolean {
            if (store.loadRecording() != null) return false
            trailUpdates += 1
            return true
        }
        override fun requestQuickSettingsTileUpdate() = Unit
        override fun requestRecordingClockRedraw() = Unit
        override suspend fun isTrailWidgetPlaced(): Boolean = true
        override fun scheduleWeatherExpiryRefresh(expiresAtEpochMillis: Long) {
            scheduledExpiry = expiresAtEpochMillis
        }
        override fun cancelWeatherExpiryRefresh() {
            scheduledExpiry = null
        }
    }

    @Suppress("TooManyFunctions")
    private class LocalUserSettingsRepo(initial: UserSettings = UserSettings()) : UserSettingsRepository {
        private val flow = MutableStateFlow(initial)
        override val userSettings: Flow<UserSettings> = flow
        override suspend fun setAutoPauseEnabled(enabled: Boolean) = Unit
        override suspend fun setHikeRemindersEnabled(enabled: Boolean) = Unit
        override suspend fun setLiveUpdatesEnabled(enabled: Boolean) = Unit
        override suspend fun setKeepScreenAwake(enabled: Boolean) = Unit
        override suspend fun setAutoSaveTilesEnabled(enabled: Boolean) = Unit
        override suspend fun setSavePhotosToLibrary(enabled: Boolean) = Unit
        override suspend fun setSavesHikesToHealthConnect(enabled: Boolean) = Unit

        override suspend fun setBackgroundTrailTrackingEnabled(enabled: Boolean) = Unit

        override suspend fun setCommonsPhotosEnabled(enabled: Boolean) = Unit
        override suspend fun setOfflineCountriesExtraDetail(enabled: Boolean) = Unit
        override suspend fun setOfflineCountriesElevationData(enabled: Boolean) = Unit
        override suspend fun setMapStyleId(styleId: String) = Unit
        override suspend fun useOpenHikesMap() = Unit
        override suspend fun setShowsHikingRoutes(enabled: Boolean) = Unit
        override suspend fun setJunctionWarningsEnabled(enabled: Boolean) = Unit
        override suspend fun setShowsPlacePins(enabled: Boolean) = Unit
        override suspend fun setPlaceSymbolVisible(symbol: TrailPlaceSymbol, visible: Boolean) = Unit
        override suspend fun setTrailPhotosShown(shown: Boolean) = Unit

        override suspend fun setMotionAccessAsked(asked: Boolean) = Unit
        override suspend fun setMotionDisclosureAccepted(version: Int) = Unit
        override suspend fun setNotificationsDeclined(declined: Boolean) = Unit
        override suspend fun setHikeListSort(sort: HikeListSort) = Unit
        override suspend fun setRouteColoring(coloring: RouteColoring) = Unit
        override suspend fun setWalkShareLayout(layout: WalkShareLayout) = Unit
    }
}
