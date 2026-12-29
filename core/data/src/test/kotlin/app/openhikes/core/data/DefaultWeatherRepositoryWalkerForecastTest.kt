package app.openhikes.core.data

import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.WeatherAlertOrigin
import app.openhikes.core.model.WeatherAlertSession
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * The warnings of a followed walk while the badge is about a place the hiker looked up: they stay
 * with the hiker, through a forecast of their own that keeps to the limits the privacy policy states.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DefaultWeatherRepositoryWalkerForecastTest {
    private val trailhead = WeatherTestFixtures.THUMSEE_COORDINATE
    private val budapest = GeoCoordinate(47.4979, 19.0402)
    private val walkedHike = HikeId("walked")
    private val clock = TestClock(Instant.ofEpochMilli(WeatherTestFixtures.DEFAULT_NOW_MILLIS))
    private val forecast = FakeWeatherReadingSource {
        WeatherTestFixtures.snapshot(nowEpochMillis = clock.nowEpochMillis(), alerts = WeatherAlerts.Unavailable)
    }
    private val warnings = FakeWeatherAlertSource()
    private val notifier = FakeWeatherAlertNotifier()

    @Test
    fun aWarningWhereTheHikerIsComesWhileThePlaceTheyLookedUpStaysInFront() = runTest {
        val repo = walkingRepository()
        repo.focusOnPlace(budapest, "Budapest")
        runCurrent()
        warnings.provider = { at -> if (at == north(3_000.0)) storm() else WeatherAlerts.Clear }
        assertThat(notifier.postedAlerts).isEmpty()

        for (meters in listOf(1_000.0, 2_000.0, 3_000.0)) {
            pass(minutes = 8)
            repo.hikerMoved(north(meters))
            runCurrent()
        }

        // About the hiker, so never under the name of the place in front.
        assertThat(notifier.postedAlerts.map { (alert, place) -> alert.id to place })
            .containsExactly("storm" to null)
        assertThat(repo.badgeState.value.subject).isEqualTo(WeatherSubject.Place(budapest, "Budapest"))
        // A tap leads to where and when it was raised, not to the place in front.
        val raised = checkNotNull(notifier.showing)
        assertThat(raised.origin)
            .isEqualTo(WeatherAlertOrigin(north(3_000.0), checkedAtEpochMillis = clock.nowEpochMillis()))
        assertThat(repo.openWarning(raised)).isEqualTo(raised)
        val opened = repo.placeForecast(WeatherSubject.Place(raised.origin.coordinate, "")).first()
        assertThat(opened.badgeState.snapshot?.holdsWarning(raised, clock.nowEpochMillis())).isTrue()
    }

    /** One warning is kept, and either forecast may bring an all-clear: only one for its own place counts. */
    @Test
    fun anAllClearElsewhereLeavesTheHikersWarningUp() = runTest {
        warnings.provider = { at -> if (at == trailhead) storm() else WeatherAlerts.Clear }
        val repo = walkingRepository()
        val raised = checkNotNull(notifier.showing)

        repo.focusOnPlace(budapest, "Budapest")
        pass(minutes = 1)
        // The walk's own forecast rechecks the warning at the trailhead before the hiker moves.
        val rechecked = raised.copy(origin = raised.origin.copy(checkedAtEpochMillis = clock.nowEpochMillis()))
        assertThat(notifier.showing).isEqualTo(rechecked)
        pass(minutes = 1)
        repo.hikerMoved(north(3_000.0))
        runCurrent()
        assertThat(warnings.requestedCoordinates).containsAtLeast(budapest, north(3_000.0))
        assertThat(notifier.showing).isEqualTo(rechecked)

        warnings.answer(WeatherAlerts.Clear)
        pass(minutes = 2)
        repo.hikerMoved(trailhead)
        runCurrent()
        assertThat(notifier.showing).isNull()
    }

    @Test
    fun aWarningAcrossTheWalkInterruptsOnceWhateverTheHikerLooksAt() = runTest {
        warnings.provider = { at -> if (at == budapest) WeatherAlerts.Clear else storm() }
        val repo = walkingRepository()
        assertThat(notifier.postedAlerts).hasSize(1)

        repo.focusOnPlace(budapest, "Budapest")
        runCurrent()
        assertThat(asksNear(trailhead)).isEqualTo(2)
        repo.focusOnHiker(trailhead)
        runCurrent()

        assertThat(notifier.postedAlerts).hasSize(1)
    }

    @Test
    fun theHikersOwnForecastKeepsToTheLimitsOfAnyOther() = runTest {
        val repo = walkingRepository()
        repo.focusOnPlace(budapest, "Budapest")
        runCurrent()
        forecast.requestedCoordinates.clear()

        // An hour of standing still: each forecast every 15 minutes.
        repeat(60) {
            pass(minutes = 1)
            repo.hikerMoved(north(it % 2 * 20.0))
        }
        runCurrent()
        assertThat(asksNear(trailhead)).isEqualTo(4)
        assertThat(forecast.requestedCoordinates.count { it == budapest }).isEqualTo(4)

        // Half a kilometer every ten seconds: once a minute at most.
        forecast.requestedCoordinates.clear()
        repeat(60) {
            clock.advanceBy(Duration.ofSeconds(10))
            advanceTimeBy(10_000)
            repo.hikerMoved(north(1_000.0 + it * 500.0))
            runCurrent()
        }
        assertThat(forecast.requestedCoordinates.count { it != budapest }).isAtMost(11)
    }

    @Test
    fun theHikerHasOneForecastWhereTheBadgeIsAlreadyAboutThemOrNoWalkIsUnderWay() = runTest {
        val repo = walkingRepository()
        repo.focusOnTrail(HikeId("other"), "Next valley", listOf(north(4_000.0)))
        repo.hikerMoved(trailhead)
        repo.focusOnPlace(north(100.0), "Trailhead inn")
        runCurrent()
        val asked = forecast.requestedCoordinates.toList()
        assertThat(asked).containsExactly(trailhead, north(4_000.0), north(100.0)).inOrder()

        repo.updateAlertSession(WeatherAlertSession.Browsing)
        repo.focusOnPlace(budapest, "Budapest")
        repo.hikerMoved(north(9_000.0))
        pass(minutes = 16)
        assertThat(forecast.requestedCoordinates.drop(asked.size)).containsExactly(budapest, budapest)
    }

    @Test
    fun noRequestLeavesWhileTheHikesPositionStaysOnThePhone() = runTest {
        val hike = SwitchableHike(WeatherAlertSession.Browsing)
        val repo = repository(backgroundScope)
        repo.checkWith(hike)
        repo.defaultToHiker(trailhead)
        runCurrent()
        assertThat(forecast.requestedCoordinates).hasSize(1)

        // The refresh that was due anyway waits as well, and the reading shown stays.
        hike.mayAsk = false
        pass(minutes = 40)
        repo.refreshNow()
        runCurrent()
        assertThat(forecast.requestedCoordinates).hasSize(1)
        assertThat(repo.badgeState.value.snapshot).isNotNull()

        hike.mayAsk = true
        repo.resumeRequests()
        runCurrent()
        assertThat(forecast.requestedCoordinates).hasSize(2)
        pass(minutes = 16)
        assertThat(forecast.requestedCoordinates).hasSize(3)
    }

    @Test
    fun aWarningStillOnItsWayAsTheHikeEndsIsNotPosted() = runTest {
        warnings.provider = { storm() }
        val hike = SwitchableHike(WeatherAlertSession.Recording)
        val repo = repository(backgroundScope)
        repo.checkWith(hike)
        repo.updateAlertSession(WeatherAlertSession.Recording)
        repo.pinToHiker(trailhead)
        // Stopped as the warning is on its way: the weather has not been told yet.
        notifier.beforePosting = { hike.session = WeatherAlertSession.Browsing }
        runCurrent()
        assertThat(notifier.postedAlerts).isEmpty()

        // The next hike is warned of what still stands.
        notifier.beforePosting = {}
        repo.updateAlertSession(WeatherAlertSession.Browsing)
        hike.session = WeatherAlertSession.Recording
        repo.updateAlertSession(WeatherAlertSession.Recording)
        runCurrent()
        assertThat(notifier.postedAlerts).hasSize(1)
    }

    private class SwitchableHike(override var session: WeatherAlertSession) : HikeWeatherCheck {
        override var mayAsk = true
    }

    /** Following [walkedHike], open on screen, with the hiker at its trailhead. */
    private fun TestScope.walkingRepository(): DefaultWeatherRepository {
        val repo = repository(backgroundScope)
        repo.updateAlertSession(WeatherAlertSession.Walking(walkedHike))
        repo.focusOnTrail(walkedHike, "Thumsee Loop", listOf(trailhead))
        repo.hikerMoved(trailhead)
        runCurrent()
        return repo
    }

    private fun repository(scope: CoroutineScope) = DefaultWeatherRepository(
        readingSource = AlertingWeatherReadingSource(forecastSource = forecast, alertSource = warnings),
        placeNameSource = FakeWeatherPlaceNameSource(),
        readingStore = FakeWeatherReadingStore(),
        alertNotifier = notifier,
        launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
        clock = clock,
        appScope = scope,
        policy = WeatherPollingPolicy.Standard
    )

    private fun storm() = WeatherAlerts.Active(listOf(WeatherTestFixtures.severeAlert(id = "storm")))

    private fun TestScope.pass(minutes: Int) = repeat(minutes) {
        clock.advanceBy(Duration.ofMinutes(1))
        advanceTimeBy(60_000)
        runCurrent()
    }

    private fun asksNear(place: GeoCoordinate) = forecast.requestedCoordinates.count {
        it.longitude == place.longitude && it.latitude - place.latitude < 0.004
    }

    private fun north(meters: Double) =
        GeoCoordinate(trailhead.latitude + meters / METERS_PER_DEGREE, trailhead.longitude)

    private companion object {
        const val METERS_PER_DEGREE = 111_195.0
    }
}
