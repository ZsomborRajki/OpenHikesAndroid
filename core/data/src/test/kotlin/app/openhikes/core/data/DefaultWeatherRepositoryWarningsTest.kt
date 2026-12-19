package app.openhikes.core.data

import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.PlaceForecastState
import app.openhikes.core.model.StoredWeatherReading
import app.openhikes.core.model.WeatherAlertSession
import app.openhikes.core.model.WeatherAlertSeverity
import app.openhikes.core.model.WeatherAlertSummary
import app.openhikes.core.model.WeatherAlerts
import app.openhikes.core.model.WeatherBadgeState
import app.openhikes.core.model.WeatherPollingPolicy
import app.openhikes.core.model.WeatherRefreshStatus
import app.openhikes.core.model.WeatherSnapshot
import app.openhikes.core.model.WeatherSubject
import app.openhikes.core.testing.FakeWeatherAlertSource
import app.openhikes.core.testing.FakeWeatherPlaceNameSource
import app.openhikes.core.testing.FakeWeatherReadingSource
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.WeatherTestFixtures
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * Official warnings through the production join ([AlertingWeatherReadingSource]) into the
 * repository, with fake forecast and warning transports standing in for Open-Meteo and NWS.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DefaultWeatherRepositoryWarningsTest {
    private val thumsee = WeatherTestFixtures.THUMSEE_COORDINATE
    private val budapest = WeatherTestFixtures.BUDAPEST_COORDINATE
    private val clock = TestClock(Instant.ofEpochMilli(WeatherTestFixtures.DEFAULT_NOW_MILLIS))
    private val walkedHike = HikeId("walked")
    private val otherHike = HikeId("other")

    private val forecast = FakeWeatherReadingSource {
        // The forecast provider has no warnings of its own; the join fills them in.
        WeatherTestFixtures.snapshot(nowEpochMillis = clock.nowEpochMillis(), alerts = WeatherAlerts.Unavailable)
    }
    private val warnings = FakeWeatherAlertSource()
    private val notifier = RecordingAlertNotifier()
    private val store = InMemoryReadingStore()

    private class InMemoryReadingStore(var stored: StoredWeatherReading? = null) : WeatherReadingStore {
        override suspend fun load(): StoredWeatherReading? = stored
        override suspend fun save(reading: StoredWeatherReading) {
            stored = reading
        }
    }

    private class RecordingAlertNotifier(var permitted: Boolean = true) : WeatherAlertNotifier {
        val attempts = mutableListOf<WeatherAlertSummary>()
        val delivered = mutableListOf<WeatherAlertSummary>()
        override suspend fun notifySevereAlert(
            alert: WeatherAlertSummary,
            placeName: String?,
            stillCurrent: suspend () -> Boolean
        ): Boolean {
            if (!stillCurrent()) return false
            attempts.add(alert)
            if (permitted) delivered.add(alert)
            return permitted
        }
    }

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

    private fun storm(
        id: String = "storm-1",
        severity: WeatherAlertSeverity = WeatherAlertSeverity.SEVERE,
        endsAtEpochMillis: Long? = null,
        replacesIds: List<String> = emptyList()
    ) = WeatherTestFixtures.severeAlert(
        id = id,
        severity = severity,
        source = "NWS Boulder CO",
        endsAtEpochMillis = endsAtEpochMillis,
        replacesIds = replacesIds
    )

    /** One more poll a couple of minutes later, past the one-minute request floor. */
    private fun TestScope.poll(repo: DefaultWeatherRepository) {
        clock.advanceBy(Duration.ofMinutes(2))
        repo.refreshNow()
        runCurrent()
    }

    private fun DefaultWeatherRepository.shownSnapshot(): WeatherSnapshot? =
        (badgeState.value as? WeatherBadgeState.Reading)?.snapshot

    private fun DefaultWeatherRepository.shownAlerts(): WeatherAlerts? = shownSnapshot()?.alerts

    @Test
    fun clearAndUnsupportedPlacesStayDistinctAndNeverInterrupt() = runTest {
        val repo = repository(backgroundScope)
        repo.updateAlertSession(WeatherAlertSession.Walking(walkedHike))
        repo.focusOnTrail(walkedHike, "Flatirons", listOf(thumsee))
        runCurrent()
        assertThat(repo.shownAlerts()).isEqualTo(WeatherAlerts.Clear)

        warnings.answer(WeatherAlerts.Unavailable)
        poll(repo)
        assertThat(repo.shownAlerts()).isEqualTo(WeatherAlerts.Unavailable)
        assertThat(notifier.attempts).isEmpty()
        assertThat(warnings.requestedCoordinates).containsExactly(thumsee, thumsee)
    }

    @Test
    fun aFailedWarningCheckLeavesTheForecastAndKeepsWarningsStillStanding() = runTest {
        val repo = repository(backgroundScope)
        repo.focusOnTrail(walkedHike, "Flatirons", listOf(thumsee))
        warnings.failWith()
        runCurrent()

        // Forecast shown; warnings unchecked rather than claimed clear or unwatched.
        val first = repo.badgeState.value as WeatherBadgeState.Reading
        assertThat(first.snapshot.temperatureCelsius).isEqualTo(12.0)
        assertThat(first.snapshot.alerts).isNull()

        val standing = storm(endsAtEpochMillis = clock.nowEpochMillis() + Duration.ofHours(6).toMillis())
        warnings.answer(WeatherAlerts.Active(listOf(standing)))
        poll(repo)
        warnings.failWith()
        poll(repo)
        assertThat(repo.shownAlerts()).isEqualTo(WeatherAlerts.Active(listOf(standing)))
        assertThat(store.stored?.snapshot?.alerts).isEqualTo(WeatherAlerts.Active(listOf(standing)))

        // Once the authority's end has passed, a failed check no longer carries it.
        clock.advanceBy(Duration.ofHours(7))
        poll(repo)
        assertThat(repo.shownAlerts()).isNull()
    }

    @Test
    fun theForecastIsShownWhileAWarningServiceIsSlowAndItsWarningsFollow() = runTest {
        val slowAnswer = CompletableDeferred<WeatherAlerts>()
        warnings.provider = { slowAnswer.await() }
        val repo = repository(backgroundScope)
        repo.updateAlertSession(WeatherAlertSession.Walking(walkedHike))
        repo.focusOnTrail(walkedHike, "Flatirons", listOf(thumsee))
        runCurrent()

        // Shown at once, not held back for the warning service; and "not checked" rather than "none".
        val first = repo.badgeState.value as WeatherBadgeState.Reading
        assertThat(first.snapshot.temperatureCelsius).isEqualTo(12.0)
        assertThat(first.snapshot.alerts).isNull()
        assertThat(repo.refreshState.value.statusFor(first.subject.key)).isEqualTo(WeatherRefreshStatus.IDLE)
        assertThat(notifier.attempts).isEmpty()

        slowAnswer.complete(WeatherAlerts.Active(listOf(storm())))
        runCurrent()
        assertThat(repo.shownAlerts()).isEqualTo(WeatherAlerts.Active(listOf(storm())))
        assertThat(repo.shownSnapshot()?.capturedAtEpochMillis).isEqualTo(first.snapshot.capturedAtEpochMillis)
        assertThat(store.stored?.snapshot?.alerts).isEqualTo(WeatherAlerts.Active(listOf(storm())))
        assertThat(notifier.delivered.map { it.id }).containsExactly("storm-1")
        assertThat(forecast.requestedCoordinates).containsExactly(thumsee)
    }

    @Test
    fun warningsForAReadingAlreadyReplacedAreDropped() = runTest {
        val slowAnswer = CompletableDeferred<WeatherAlerts>()
        warnings.provider = { slowAnswer.await() }
        val repo = repository(backgroundScope)
        repo.focusOnTrail(walkedHike, "Flatirons", listOf(thumsee))
        runCurrent()

        // A newer reading lands, with its own clear check, before the first one's warnings answer.
        warnings.answer(WeatherAlerts.Clear)
        poll(repo)
        assertThat(repo.shownAlerts()).isEqualTo(WeatherAlerts.Clear)
        slowAnswer.complete(WeatherAlerts.Active(listOf(storm())))
        runCurrent()
        assertThat(repo.shownAlerts()).isEqualTo(WeatherAlerts.Clear)
    }

    @Test
    fun aPlaceSheetShowsItsForecastBeforeItsWarningsAndHandsACollectorFailureBack() = runTest {
        val slowAnswer = CompletableDeferred<WeatherAlerts>()
        warnings.provider = { slowAnswer.await() }
        val repo = repository(backgroundScope)
        val place = WeatherSubject.Place(budapest, "Budapest")
        val states = mutableListOf<PlaceForecastState>()
        val collecting = backgroundScope.launch { repo.placeForecast(place).collect { states += it } }
        runCurrent()
        assertThat(states.map { it.badgeState.snapshot?.alerts to it.refreshStatus }).containsExactly(
            null to WeatherRefreshStatus.REFRESHING,
            null to WeatherRefreshStatus.IDLE
        ).inOrder()
        slowAnswer.complete(WeatherAlerts.Clear)
        runCurrent()
        assertThat(states.last().badgeState.snapshot?.alerts).isEqualTo(WeatherAlerts.Clear)
        collecting.cancel()

        // A collector that fails on the early forecast gets its own failure back, not a failed
        // refresh emitted on top of it.
        warnings.provider = { CompletableDeferred<WeatherAlerts>().await() }
        val failure = IllegalStateException("collector failed")
        val thrown = runCatching {
            repo.placeForecast(place).collect { state ->
                if (state.refreshStatus == WeatherRefreshStatus.IDLE) throw failure
            }
        }.exceptionOrNull()
        assertThat(thrown).isInstanceOf(IllegalStateException::class.java)
        assertThat(thrown).hasMessageThat().isEqualTo(failure.message)
    }

    @Test
    fun aForecastFailureKeepsTheCachedReadingWhateverTheWarningSourceSays() = runTest {
        val repo = repository(backgroundScope)
        repo.focusOnTrail(walkedHike, "Flatirons", listOf(thumsee))
        runCurrent()
        forecast.failWith()
        warnings.answer(WeatherAlerts.Active(listOf(storm())))
        poll(repo)

        assertThat(repo.shownAlerts()).isEqualTo(WeatherAlerts.Clear)
    }

    @Test
    fun aStandingWarningInterruptsOnceAcrossRepeatedPollsAndAgainOnlyWhenUpgraded() = runTest {
        val repo = repository(backgroundScope)
        warnings.answer(WeatherAlerts.Active(listOf(storm())))
        repo.updateAlertSession(WeatherAlertSession.Walking(walkedHike))
        repo.focusOnTrail(walkedHike, "Flatirons", listOf(thumsee))
        runCurrent()
        assertThat(notifier.delivered.map { it.id }).containsExactly("storm-1")

        poll(repo)
        poll(repo)
        assertThat(notifier.delivered).hasSize(1)

        // Updated at the same grade under a new identifier: still the same news.
        warnings.answer(WeatherAlerts.Active(listOf(storm(id = "storm-2", replacesIds = listOf("storm-1")))))
        poll(repo)
        assertThat(notifier.delivered).hasSize(1)

        // Upgraded to extreme: worth interrupting again.
        warnings.answer(
            WeatherAlerts.Active(
                listOf(storm(id = "storm-3", severity = WeatherAlertSeverity.EXTREME, replacesIds = listOf("storm-2")))
            )
        )
        poll(repo)
        assertThat(notifier.delivered.map { it.id }).containsExactly("storm-1", "storm-3").inOrder()
    }

    @Test
    fun anEndedWarningInACachedReadingIsNeitherShownAsStandingNorAnnounced() = runTest {
        val endsAt = clock.nowEpochMillis() + Duration.ofMinutes(10).toMillis()
        warnings.answer(WeatherAlerts.Active(listOf(storm(endsAtEpochMillis = endsAt))))
        val repo = repository(backgroundScope)
        repo.focusOnTrail(walkedHike, "Flatirons", listOf(thumsee))
        runCurrent()

        // The walk starts after the authority's end time, before the reading is refreshed.
        clock.advanceBy(Duration.ofMinutes(11))
        repo.updateAlertSession(WeatherAlertSession.Walking(walkedHike))
        runCurrent()

        assertThat(notifier.attempts).isEmpty()
        // Nobody has checked since the warning ended, so it is neither standing nor an all-clear.
        assertThat(repo.shownSnapshot()?.standingAlertsAt(clock.nowEpochMillis())).isNull()
    }

    @Test
    fun onlyTheWalkedHikeOrTheHikerInterruptsNotATrailOrPlaceBeingBrowsed() = runTest {
        warnings.provider = { coordinate ->
            WeatherAlerts.Active(listOf(if (coordinate == budapest) storm(id = "storm-east") else storm()))
        }
        val repo = repository(backgroundScope)
        repo.updateAlertSession(WeatherAlertSession.Walking(walkedHike))

        repo.focusOnTrail(otherHike, "Another trail", listOf(budapest))
        runCurrent()
        repo.focusOnPlace(budapest, "Budapest")
        runCurrent()
        assertThat(notifier.attempts).isEmpty()

        // Switching back to the hike being walked announces what stands over it.
        repo.focusOnTrail(walkedHike, "Flatirons", listOf(thumsee))
        runCurrent()
        assertThat(notifier.delivered.map { it.id }).containsExactly("storm-1")

        // Stopping the walk and starting one on the other hike treats that hike as new ground.
        repo.updateAlertSession(WeatherAlertSession.Walking(otherHike))
        repo.focusOnTrail(otherHike, "Another trail", listOf(budapest))
        runCurrent()
        assertThat(notifier.delivered.map { it.id }).containsExactly("storm-1", "storm-east").inOrder()
        assertThat(
            (repo.badgeState.value.subject as WeatherSubject.Trail).hikeId
        ).isEqualTo(otherHike)
    }

    @Test
    fun deniedNotificationsAreRetriedOnTheNextPollUntilDelivered() = runTest {
        notifier.permitted = false
        warnings.answer(WeatherAlerts.Active(listOf(storm())))
        val repo = repository(backgroundScope)
        repo.updateAlertSession(WeatherAlertSession.Walking(walkedHike))
        repo.focusOnTrail(walkedHike, "Flatirons", listOf(thumsee))
        runCurrent()
        assertThat(notifier.attempts).hasSize(1)
        assertThat(notifier.delivered).isEmpty()

        // Still denied: the next poll tries again rather than treating the warning as said.
        poll(repo)
        val deniedAttempts = notifier.attempts.size
        assertThat(deniedAttempts).isGreaterThan(1)
        assertThat(notifier.delivered).isEmpty()

        notifier.permitted = true
        poll(repo)
        assertThat(notifier.delivered.map { it.id }).containsExactly("storm-1")

        // Delivered once: later polls stay quiet.
        val attemptsAfterDelivery = notifier.attempts.size
        poll(repo)
        poll(repo)
        assertThat(notifier.attempts).hasSize(attemptsAfterDelivery)
        assertThat(notifier.delivered).hasSize(1)
    }
}
