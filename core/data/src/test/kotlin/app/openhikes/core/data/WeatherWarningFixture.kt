package app.openhikes.core.data

import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.OpenedWeatherWarning
import app.openhikes.core.model.WeatherAlertOrigin
import app.openhikes.core.model.WeatherAlertSession
import app.openhikes.core.model.WeatherAlertSeverity
import app.openhikes.core.model.WeatherAlertSummary
import app.openhikes.core.model.WeatherAlerts
import app.openhikes.core.model.WeatherPollingPolicy
import app.openhikes.core.testing.FakeWeatherAlertSource
import app.openhikes.core.testing.FakeWeatherPlaceNameSource
import app.openhikes.core.testing.FakeWeatherReadingSource
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.WeatherTestFixtures
import app.openhikes.core.testing.android.FakeWeatherAlertNotifier
import app.openhikes.core.testing.android.FakeWeatherReadingStore
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent

@OptIn(ExperimentalCoroutinesApi::class)
internal open class WeatherWarningFixture {
    protected val trailhead = WeatherTestFixtures.THUMSEE_COORDINATE
    protected val budapest = GeoCoordinate(47.4979, 19.0402)
    protected val walkedHike = HikeId("walked")
    protected val clock = TestClock(Instant.ofEpochMilli(WeatherTestFixtures.DEFAULT_NOW_MILLIS))
    protected val forecast = FakeWeatherReadingSource {
        WeatherTestFixtures.snapshot(nowEpochMillis = clock.nowEpochMillis(), alerts = WeatherAlerts.Unavailable)
    }
    protected val warnings = FakeWeatherAlertSource()
    protected val notifier = FakeWeatherAlertNotifier()
    protected val store = FakeWeatherReadingStore()
    protected val tapped = OpenedWeatherWarning(
        alert = WeatherTestFixtures.severeAlert("storm-1"),
        origin = WeatherAlertOrigin(trailhead, clock.nowEpochMillis()),
        placeName = "Flatirons"
    )

    protected fun repository(scope: CoroutineScope, alertNotifier: WeatherAlertNotifier = notifier) =
        DefaultWeatherRepository(
            readingSource = AlertingWeatherReadingSource(forecastSource = forecast, alertSource = warnings),
            placeNameSource = FakeWeatherPlaceNameSource(),
            readingStore = store,
            alertNotifier = alertNotifier,
            launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
            clock = clock,
            appScope = scope,
            policy = WeatherPollingPolicy.Standard
        )

    protected fun warnOf(vararg alerts: WeatherAlertSummary) = warnings.answer(WeatherAlerts.Active(alerts.toList()))

    protected fun TestScope.walkUnder(repo: DefaultWeatherRepository) {
        repo.updateAlertSession(WeatherAlertSession.Walking(walkedHike))
        repo.focusOnTrail(walkedHike, "Flatirons", listOf(trailhead))
        runCurrent()
    }

    protected fun advisory(id: String, replacing: String) = WeatherTestFixtures.severeAlert(
        id = id,
        severity = WeatherAlertSeverity.MODERATE,
        replacesIds = listOf(replacing)
    )

    protected fun millisIn(time: Duration): Long = clock.nowEpochMillis() + time.toMillis()

    /** The next check of the place [repo] shows, listing [alerts]. */
    protected fun TestScope.checkAgain(repo: DefaultWeatherRepository, vararg alerts: WeatherAlertSummary) {
        warnOf(*alerts)
        clock.advanceBy(Duration.ofMinutes(2))
        repo.refreshNow()
        runCurrent()
    }
}
