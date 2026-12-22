package app.openhikes.core.data

import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.OpenedWeatherWarning
import app.openhikes.core.model.WeatherAlertSession
import app.openhikes.core.model.WeatherAlertSeverity
import app.openhikes.core.model.WeatherAlertSummary
import app.openhikes.core.model.WeatherAlerts
import app.openhikes.core.model.WeatherPollingPolicy
import app.openhikes.core.model.WeatherSubject
import app.openhikes.core.testing.FakeWeatherAlertSource
import app.openhikes.core.testing.FakeWeatherPlaceNameSource
import app.openhikes.core.testing.FakeWeatherReadingSource
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.WeatherTestFixtures
import app.openhikes.core.testing.android.FakeWeatherAlertNotifier
import app.openhikes.core.testing.android.FakeWeatherReadingStore
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** Which forecast a tap on a severe-weather notification leads to, and what it asks the network. */
@OptIn(ExperimentalCoroutinesApi::class)
class DefaultWeatherRepositoryOpenWarningTest {
    private val trailhead = WeatherTestFixtures.THUMSEE_COORDINATE
    private val budapest = GeoCoordinate(47.4979, 19.0402)
    private val walkedHike = HikeId("walked")
    private val clock = TestClock(Instant.ofEpochMilli(WeatherTestFixtures.DEFAULT_NOW_MILLIS))
    private val forecast = FakeWeatherReadingSource {
        WeatherTestFixtures.snapshot(nowEpochMillis = clock.nowEpochMillis(), alerts = WeatherAlerts.Unavailable)
    }
    private val warnings = FakeWeatherAlertSource()
    private val notifier = FakeWeatherAlertNotifier()
    private val store = FakeWeatherReadingStore()
    private val tapped = OpenedWeatherWarning("storm-1", WeatherAlertSeverity.SEVERE)

    private fun repository(scope: CoroutineScope) = DefaultWeatherRepository(
        readingSource = AlertingWeatherReadingSource(forecastSource = forecast, alertSource = warnings),
        placeNameSource = FakeWeatherPlaceNameSource(),
        readingStore = store,
        alertNotifier = notifier,
        launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
        clock = clock,
        appScope = scope,
        policy = WeatherPollingPolicy.Standard
    )

    private fun warnOf(vararg alerts: WeatherAlertSummary) = warnings.answer(WeatherAlerts.Active(alerts.toList()))

    private fun TestScope.walkUnder(repo: DefaultWeatherRepository) {
        repo.updateAlertSession(WeatherAlertSession.Walking(walkedHike))
        repo.focusOnTrail(walkedHike, "Flatirons", listOf(trailhead))
        runCurrent()
    }

    private fun DefaultWeatherRepository.shownWarningIds(): List<String> =
        badgeState.value.snapshot?.alerts?.summaries.orEmpty().map { it.id }

    @Test
    fun theForecastInFrontIsKeptAndNothingIsRequested() = runTest {
        val repo = repository(backgroundScope)
        warnOf(WeatherTestFixtures.severeAlert("storm-1"), WeatherTestFixtures.severeAlert("flood-1"))
        walkUnder(repo)

        assertThat(repo.openWarning(tapped)).isTrue()
        // The hike it was raised on has ended since.
        repo.updateAlertSession(WeatherAlertSession.Browsing)
        assertThat(repo.openWarning(tapped.copy(id = "flood-1"))).isTrue()

        assertThat(repo.shownWarningIds()).containsExactly("storm-1", "flood-1")
        assertThat(forecast.requestedCoordinates).containsExactly(trailhead)
    }

    @Test
    fun theForecastOfTheTrailWarnedAboutComesBackFromAnotherPlace() = runTest {
        val repo = repository(backgroundScope)
        warnOf(WeatherTestFixtures.severeAlert("storm-1"))
        walkUnder(repo)
        warnings.answer(WeatherAlerts.Clear)
        repo.focusOnPlace(budapest, "Budapest")
        runCurrent()
        assertThat(repo.shownWarningIds()).isEmpty()

        assertThat(repo.openWarning(tapped)).isTrue()

        assertThat(repo.badgeState.value.subject?.key).isEqualTo("trail:walked")
        assertThat(repo.shownWarningIds()).containsExactly("storm-1")
        // Still fresh, so the tap itself asks for nothing.
        assertThat(forecast.requestedCoordinates).containsExactly(trailhead, budapest).inOrder()
    }

    @Test
    fun anUpdatedWarningIsFoundAndAnEndedOrWithdrawnOneIsNot() = runTest {
        val repo = repository(backgroundScope)
        warnOf(WeatherTestFixtures.severeAlert("storm-1"))
        walkUnder(repo)
        val end = clock.nowEpochMillis() + Duration.ofHours(1).toMillis()
        warnOf(WeatherTestFixtures.severeAlert("storm-2", endsAtEpochMillis = end, replacesIds = listOf("storm-1")))
        clock.advanceBy(Duration.ofMinutes(2))
        repo.refreshNow()
        runCurrent()
        assertThat(repo.openWarning(tapped)).isTrue()
        assertThat(repo.openWarning(tapped.copy(id = "storm-0"))).isFalse()

        clock.advanceBy(Duration.ofHours(2))
        val before = repo.badgeState.value
        assertThat(repo.openWarning(tapped)).isFalse()
        assertThat(repo.badgeState.value).isEqualTo(before)
    }

    @Test
    fun aWarningOpenedAfterTheProcessEndedIsShownFromTheStoredForecastAndNotAnnouncedAgain() = runTest {
        warnOf(WeatherTestFixtures.severeAlert("storm-1"))
        walkUnder(repository(backgroundScope))
        assertThat(notifier.postedAlerts).hasSize(1)

        // Launched by the tap with no connection. The hiker's position is known only a moment later,
        // and the walk is restored after that.
        val online = forecast.provider
        forecast.failWith()
        clock.advanceBy(Duration.ofHours(1))
        val restarted = repository(backgroundScope)
        assertThat(restarted.openWarning(tapped)).isTrue()
        restarted.defaultToHiker(budapest)
        restarted.updateAlertSession(WeatherAlertSession.Walking(walkedHike))
        runCurrent()
        assertThat(restarted.badgeState.value.subject?.key).isEqualTo("trail:walked")
        assertThat(restarted.shownWarningIds()).containsExactly("storm-1")

        // Back online, neither the trail nor the hiker's own forecast raises it a second time.
        forecast.provider = online
        clock.advanceBy(Duration.ofMinutes(2))
        restarted.refreshNow()
        runCurrent()
        clock.advanceBy(Duration.ofMinutes(2))
        restarted.pinToHiker(trailhead)
        runCurrent()
        assertThat(restarted.badgeState.value.subject).isEqualTo(WeatherSubject.Me(trailhead))
        assertThat(restarted.shownWarningIds()).containsExactly("storm-1")
        assertThat(notifier.postedAlerts).hasSize(1)
    }

    @Test
    fun aRecordingKeepsTheForecastOnTheHikerWhateverWasTapped() = runTest {
        val repo = repository(backgroundScope)
        warnOf(WeatherTestFixtures.severeAlert("storm-1"))
        walkUnder(repo)
        warnings.answer(WeatherAlerts.Clear)
        repo.pinToHiker(budapest)
        runCurrent()

        assertThat(repo.openWarning(tapped)).isFalse()
        assertThat(repo.badgeState.value.subject).isEqualTo(WeatherSubject.Me(budapest))
    }

    @Test
    fun aWarningCheckedFurtherBackStillOpensTheHikersForecast() = runTest {
        val repo = repository(backgroundScope)
        repo.updateAlertSession(WeatherAlertSession.Recording)
        warnOf(WeatherTestFixtures.severeAlert("storm-1"))
        repo.pinToHiker(trailhead)
        runCurrent()

        // Walked on without a connection: the sheet says it could not check here, not that it is over.
        forecast.failWith()
        clock.advanceBy(Duration.ofMinutes(20))
        repo.hikerMoved(trailhead.copy(latitude = trailhead.latitude + 0.01))
        runCurrent()
        assertThat(repo.badgeState.value.snapshot?.alerts).isNull()

        assertThat(repo.openWarning(tapped)).isTrue()
        assertThat(repo.badgeState.value.snapshot).isNotNull()
    }
}
