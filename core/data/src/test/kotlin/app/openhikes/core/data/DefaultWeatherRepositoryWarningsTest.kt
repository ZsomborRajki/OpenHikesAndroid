package app.openhikes.core.data

import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.weather.WeatherReadingCodec
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.OpenedWeatherWarning
import app.openhikes.core.model.PlaceForecastState
import app.openhikes.core.model.StoredWeatherReading
import app.openhikes.core.model.WeatherAlertOrigin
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
import java.io.IOException
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * Official warnings through the production join ([AlertingWeatherReadingSource]) into the
 * repository, with fake forecast and warning transports standing in for Open-Meteo and NWS.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@Suppress("TooManyFunctions")
class DefaultWeatherRepositoryWarningsTest {
    private val thumsee = WeatherTestFixtures.THUMSEE_COORDINATE
    private val budapest = WeatherTestFixtures.BUDAPEST_COORDINATE
    private val boulder = GeoCoordinate(40.015, -105.27)
    private val denver = GeoCoordinate(39.74, -104.99) // ~38,806 m from boulder
    private val alongTrail = GeoCoordinate(40.06, -105.27) // ~5 km north of boulder (within 25 km trail radius)
    private val relocatedTrail = GeoCoordinate(40.12, -105.27) // ~6.7 km north of alongTrail
    private val jitterNearBoulder = GeoCoordinate(40.0151, -105.27) // ~11 m from boulder (< 500 m)
    private val hopFromBoulder = GeoCoordinate(40.0186, -105.27) // ~400 m north of boulder
    private val secondHopFromBoulder = GeoCoordinate(40.0222, -105.27) // ~400 m on, ~800 m from boulder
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
            warning: OpenedWeatherWarning,
            postIfCurrent: suspend (post: () -> Boolean) -> Boolean
        ): Boolean = postIfCurrent {
            attempts.add(warning.alert)
            if (permitted) delivered.add(warning.alert)
            permitted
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

    private fun DefaultWeatherRepository.assertUncheckedBadge(subject: WeatherSubject, temperatureCelsius: Double) {
        val badge = badgeState.value as WeatherBadgeState.Reading
        assertThat(badge.subject).isEqualTo(subject)
        assertThat(badge.snapshot.temperatureCelsius).isEqualTo(temperatureCelsius)
        assertThat(badge.snapshot.alerts).isNull()
        assertThat(badge.snapshot.alertOrigin).isNull()
    }

    private fun assertUncheckedStored(subject: WeatherSubject, temperatureCelsius: Double) {
        assertThat(store.stored?.subject).isEqualTo(subject)
        assertThat(store.stored?.snapshot?.temperatureCelsius).isEqualTo(temperatureCelsius)
        assertThat(store.stored?.snapshot?.alerts).isNull()
        assertThat(store.stored?.snapshot?.alertOrigin).isNull()
    }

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

    @Test
    fun coldStartAtNewLocationNeverInheritsPersistsOrNotifiesPreviousLocationsWarning() = runTest {
        val now = clock.nowEpochMillis()
        val twoHoursAgo = now - Duration.ofHours(2).toMillis()
        val alertAtA = storm(id = "storm-a", endsAtEpochMillis = now + Duration.ofHours(1).toMillis())
        val storedAtA = StoredWeatherReading(
            snapshot = WeatherTestFixtures.snapshot(
                nowEpochMillis = twoHoursAgo,
                temperatureCelsius = 1.0,
                alerts = WeatherAlerts.Active(listOf(alertAtA))
            ),
            subject = WeatherSubject.Me(boulder)
        )
        store.stored = storedAtA

        val forecastGate = CompletableDeferred<Unit>()
        val warningsGate = CompletableDeferred<WeatherAlerts>()
        forecast.provider = {
            forecastGate.await()
            WeatherTestFixtures.snapshot(
                nowEpochMillis = clock.nowEpochMillis(),
                temperatureCelsius = 20.0,
                alerts = WeatherAlerts.Unavailable
            )
        }
        warnings.provider = { warningsGate.await() }

        val repo = repository(backgroundScope)
        repo.pinToHiker(denver)
        repo.updateAlertSession(WeatherAlertSession.Recording)
        runCurrent()

        // 1. Cached badge before the new forecast lands: unchecked for B, store still A, notifier silent.
        repo.assertUncheckedBadge(WeatherSubject.Me(denver), 1.0)
        assertThat(store.stored).isEqualTo(storedAtA)
        assertThat(notifier.attempts).isEmpty()
        assertThat(notifier.delivered).isEmpty()

        // 2. Early forecast at B arrives while warnings are still out: B stays unchecked everywhere.
        forecastGate.complete(Unit)
        runCurrent()
        repo.assertUncheckedBadge(WeatherSubject.Me(denver), 20.0)
        assertUncheckedStored(WeatherSubject.Me(denver), 20.0)
        assertThat(notifier.attempts).isEmpty()
        assertThat(notifier.delivered).isEmpty()

        // 3. Final answer when the warning check at B fails: still unchecked, never A's alert.
        warningsGate.completeExceptionally(IOException("warning service unavailable"))
        runCurrent()
        repo.assertUncheckedBadge(WeatherSubject.Me(denver), 20.0)
        assertUncheckedStored(WeatherSubject.Me(denver), 20.0)
        assertThat(notifier.attempts).isEmpty()
        assertThat(notifier.delivered).isEmpty()
    }

    @Test
    fun coldStartAtNewLocationWithPendingCheckFollowedByClearStaysSilentThroughout() = runTest {
        val now = clock.nowEpochMillis()
        val twoHoursAgo = now - Duration.ofHours(2).toMillis()
        val alertAtA = storm(id = "storm-a", endsAtEpochMillis = now + Duration.ofHours(1).toMillis())
        store.stored = StoredWeatherReading(
            snapshot = WeatherTestFixtures.snapshot(
                nowEpochMillis = twoHoursAgo,
                temperatureCelsius = 1.0,
                alerts = WeatherAlerts.Active(listOf(alertAtA))
            ),
            subject = WeatherSubject.Me(boulder)
        )

        val warningsGate = CompletableDeferred<WeatherAlerts>()
        forecast.provider = {
            WeatherTestFixtures.snapshot(
                nowEpochMillis = clock.nowEpochMillis(),
                temperatureCelsius = 20.0,
                alerts = WeatherAlerts.Unavailable
            )
        }
        warnings.provider = { warningsGate.await() }

        val repo = repository(backgroundScope)
        // Session starts before focus pins to B (as when recording restores on launch).
        repo.updateAlertSession(WeatherAlertSession.Recording)
        runCurrent()
        assertThat(notifier.attempts).isEmpty()

        repo.pinToHiker(denver)
        runCurrent()

        // While B's warning check is pending, badge and stored reading report unchecked and notifier stays quiet.
        val pendingBadge = repo.badgeState.value as WeatherBadgeState.Reading
        assertThat(pendingBadge.subject).isEqualTo(WeatherSubject.Me(denver))
        assertThat(pendingBadge.snapshot.temperatureCelsius).isEqualTo(20.0)
        assertThat(pendingBadge.snapshot.alerts).isNull()
        assertThat(pendingBadge.snapshot.alertOrigin).isNull()
        assertThat(store.stored?.subject).isEqualTo(WeatherSubject.Me(denver))
        assertThat(store.stored?.snapshot?.alerts).isNull()
        assertThat(notifier.attempts).isEmpty()
        assertThat(notifier.delivered).isEmpty()

        // Explicit all-clear at B updates badge and stored reading with B's origin and never interrupts.
        warningsGate.complete(WeatherAlerts.Clear)
        runCurrent()
        val expectedOrigin = WeatherAlertOrigin(denver, now)
        val clearBadge = repo.badgeState.value as WeatherBadgeState.Reading
        assertThat(clearBadge.snapshot.alerts).isEqualTo(WeatherAlerts.Clear)
        assertThat(clearBadge.snapshot.alertOrigin).isEqualTo(expectedOrigin)
        assertThat(store.stored?.subject).isEqualTo(WeatherSubject.Me(denver))
        assertThat(store.stored?.snapshot?.alerts).isEqualTo(WeatherAlerts.Clear)
        assertThat(store.stored?.snapshot?.alertOrigin).isEqualTo(expectedOrigin)
        assertThat(notifier.attempts).isEmpty()
        assertThat(notifier.delivered).isEmpty()
    }

    @Test
    fun movedTrailAnchorClearsPreviousWarningAndRespectsGpsJitterAndThrottling() = runTest {
        val alertAtA = storm(
            id = "storm-a",
            endsAtEpochMillis = clock.nowEpochMillis() + Duration.ofHours(6).toMillis()
        )
        forecast.provider = { coordinate ->
            val temp = when (coordinate) {
                boulder -> 12.0
                alongTrail -> 20.0
                else -> 16.0
            }
            WeatherTestFixtures.snapshot(
                nowEpochMillis = clock.nowEpochMillis(),
                temperatureCelsius = temp,
                alerts = WeatherAlerts.Unavailable
            )
        }
        warnings.answer(WeatherAlerts.Active(listOf(alertAtA)))

        val repo = repository(backgroundScope)
        repo.updateAlertSession(WeatherAlertSession.Walking(walkedHike))
        repo.focusOnTrail(walkedHike, "Flatirons", listOf(boulder))
        runCurrent()
        assertThat(repo.shownAlerts()).isEqualTo(WeatherAlerts.Active(listOf(alertAtA)))
        assertThat(store.stored?.subject).isEqualTo(WeatherSubject.Trail(boulder, walkedHike, "Flatirons"))
        assertThat(notifier.delivered.map { it.id }).containsExactly("storm-a")

        // Stationary GPS jitter (< 500 m) starts no request and leaves A's warning untouched.
        repo.hikerMoved(jitterNearBoulder)
        runCurrent()
        assertThat(forecast.requestedCoordinates).containsExactly(boulder)
        assertThat(repo.shownAlerts()).isEqualTo(WeatherAlerts.Active(listOf(alertAtA)))
        assertThat(notifier.delivered).hasSize(1)

        // Moving 5 km along the trail within the 60-second floor throttles the request and clears A's alert on badge.
        clock.advanceBy(Duration.ofSeconds(10))
        advanceTimeBy(10_000L)
        warnings.failWith()
        repo.hikerMoved(alongTrail)
        runCurrent()
        assertThat(forecast.requestedCoordinates).containsExactly(boulder)
        repo.assertUncheckedBadge(WeatherSubject.Trail(alongTrail, walkedHike, "Flatirons"), 12.0)
        assertThat(store.stored?.subject).isEqualTo(WeatherSubject.Trail(boulder, walkedHike, "Flatirons"))
        assertThat(notifier.delivered).hasSize(1)

        // Once the 60-second movement floor passes, the owed refresh lands at alongTrail with a failed warning check.
        clock.advanceBy(Duration.ofSeconds(55))
        advanceTimeBy(55_000L)
        runCurrent()
        assertThat(forecast.requestedCoordinates).containsExactly(boulder, alongTrail).inOrder()
        repo.assertUncheckedBadge(WeatherSubject.Trail(alongTrail, walkedHike, "Flatirons"), 20.0)
        assertUncheckedStored(WeatherSubject.Trail(alongTrail, walkedHike, "Flatirons"), 20.0)
        assertThat(notifier.delivered).hasSize(1)

        // Re-focusing the same trail key at a relocated midpoint fetches after 60s and honors Unavailable/Active.
        clock.advanceBy(Duration.ofSeconds(65))
        advanceTimeBy(65_000L)
        warnings.answer(WeatherAlerts.Unavailable)
        repo.focusOnTrail(walkedHike, "Flatirons", listOf(relocatedTrail))
        runCurrent()
        assertThat(forecast.requestedCoordinates).containsExactly(boulder, alongTrail, relocatedTrail).inOrder()
        assertThat(repo.shownAlerts()).isEqualTo(WeatherAlerts.Unavailable)
        assertThat(store.stored?.subject).isEqualTo(WeatherSubject.Trail(relocatedTrail, walkedHike, "Flatirons"))
        assertThat(store.stored?.snapshot?.alerts).isEqualTo(WeatherAlerts.Unavailable)
        assertThat(notifier.delivered).hasSize(1)
    }

    @Test
    fun sameLocationControlKeepsStandingWarningOnFailedCheckWithoutRefreshingItsCheckAge() = runTest {
        val now = clock.nowEpochMillis()
        val twoHoursAgo = now - Duration.ofHours(2).toMillis()
        val alertEndsAt = now + Duration.ofHours(1).toMillis()
        val alertAtA = storm(id = "storm-a", endsAtEpochMillis = alertEndsAt)
        store.stored = StoredWeatherReading(
            snapshot = WeatherTestFixtures.snapshot(
                nowEpochMillis = twoHoursAgo,
                temperatureCelsius = 1.0,
                alerts = WeatherAlerts.Active(listOf(alertAtA))
            ),
            subject = WeatherSubject.Me(boulder)
        )
        forecast.provider = {
            WeatherTestFixtures.snapshot(
                nowEpochMillis = clock.nowEpochMillis(),
                temperatureCelsius = 20.0,
                alerts = WeatherAlerts.Unavailable
            )
        }
        warnings.failWith()

        val repo = repository(backgroundScope)
        repo.pinToHiker(boulder)
        repo.updateAlertSession(WeatherAlertSession.Recording)
        runCurrent()

        // Same location A with a failed warning check retains the still-standing warning on badge and store,
        // keeping its 2-hour-old check origin so the fresh forecast never launders it into a stale notification.
        val expectedStaleOrigin = WeatherAlertOrigin(boulder, twoHoursAgo)
        val badgeAfterFailedCheck = repo.badgeState.value as WeatherBadgeState.Reading
        assertThat(badgeAfterFailedCheck.subject).isEqualTo(WeatherSubject.Me(boulder))
        assertThat(badgeAfterFailedCheck.snapshot.temperatureCelsius).isEqualTo(20.0)
        assertThat(badgeAfterFailedCheck.snapshot.alerts).isEqualTo(WeatherAlerts.Active(listOf(alertAtA)))
        assertThat(badgeAfterFailedCheck.snapshot.alertOrigin).isEqualTo(expectedStaleOrigin)
        assertThat(store.stored?.subject).isEqualTo(WeatherSubject.Me(boulder))
        assertThat(store.stored?.snapshot?.alerts).isEqualTo(WeatherAlerts.Active(listOf(alertAtA)))
        assertThat(store.stored?.snapshot?.alertOrigin).isEqualTo(expectedStaleOrigin)
        assertThat(notifier.attempts).isEmpty()
        assertThat(notifier.delivered).isEmpty()

        // A fresh warning check at A updates the origin and notifies once; a later failed check stays deduplicated.
        warnings.answer(WeatherAlerts.Active(listOf(alertAtA)))
        poll(repo)
        val freshCheckedAt = clock.nowEpochMillis()
        assertThat(repo.shownAlerts()).isEqualTo(WeatherAlerts.Active(listOf(alertAtA)))
        assertThat(repo.shownSnapshot()?.alertOrigin).isEqualTo(WeatherAlertOrigin(boulder, freshCheckedAt))
        assertThat(store.stored?.snapshot?.alertOrigin).isEqualTo(WeatherAlertOrigin(boulder, freshCheckedAt))
        assertThat(notifier.delivered.map { it.id }).containsExactly("storm-a")

        warnings.failWith()
        poll(repo)
        assertThat(repo.shownAlerts()).isEqualTo(WeatherAlerts.Active(listOf(alertAtA)))
        assertThat(repo.shownSnapshot()?.alertOrigin).isEqualTo(WeatherAlertOrigin(boulder, freshCheckedAt))
        assertThat(store.stored?.snapshot?.alerts).isEqualTo(WeatherAlerts.Active(listOf(alertAtA)))
        assertThat(notifier.delivered).hasSize(1)

        // Once the warning's end time passes, a failed check drops it everywhere.
        clock.advanceBy(Duration.ofHours(2))
        poll(repo)
        assertThat(repo.shownAlerts()).isNull()
        assertThat(repo.shownSnapshot()?.alertOrigin).isNull()
        assertThat(store.stored?.snapshot?.alerts).isNull()
        assertThat(notifier.delivered).hasSize(1)
    }

    @Test
    fun aWarningCarriedToAnotherPointByAnEarlierVersionIsReadAsNotChecked() = runTest {
        // Earlier versions stored a fresh forecast at B together with A's standing warning, carried
        // over by cache key alone and with no record of where it was checked.
        val now = clock.nowEpochMillis()
        val alertAtA = storm(id = "storm-a", endsAtEpochMillis = now + Duration.ofHours(1).toMillis())
        val written = StoredWeatherReading(
            snapshot = WeatherTestFixtures.snapshot(
                nowEpochMillis = now - Duration.ofMinutes(5).toMillis(),
                temperatureCelsius = 20.0,
                alerts = WeatherAlerts.Active(listOf(alertAtA))
            ),
            subject = WeatherSubject.Me(denver)
        )
        val legacyPayload = WeatherReadingCodec.encode(written).replace(Regex(""","alertOrigin":\{[^}]*\}"""), "")
        assertThat(legacyPayload).doesNotContain("alertOrigin")
        store.stored = WeatherReadingCodec.decode(legacyPayload)
        assertThat(store.stored?.snapshot?.temperatureCelsius).isEqualTo(20.0)

        val warningsGate = CompletableDeferred<WeatherAlerts>()
        forecast.provider = {
            WeatherTestFixtures.snapshot(
                nowEpochMillis = clock.nowEpochMillis(),
                temperatureCelsius = 21.0,
                alerts = WeatherAlerts.Unavailable
            )
        }
        warnings.provider = { warningsGate.await() }

        val repo = repository(backgroundScope)
        repo.updateAlertSession(WeatherAlertSession.Recording)
        repo.pinToHiker(denver)
        runCurrent()

        repo.assertUncheckedBadge(WeatherSubject.Me(denver), 21.0)
        assertUncheckedStored(WeatherSubject.Me(denver), 21.0)
        assertThat(notifier.attempts).isEmpty()

        warningsGate.completeExceptionally(IOException("warning service unavailable"))
        runCurrent()
        repo.assertUncheckedBadge(WeatherSubject.Me(denver), 21.0)
        assertUncheckedStored(WeatherSubject.Me(denver), 21.0)
        assertThat(notifier.attempts).isEmpty()
    }

    @Test
    fun shortHopsPastTheCheckedAreaDropItsWarningAndOweAThrottledRefresh() = runTest {
        val alertAtA = storm(
            id = "storm-a",
            endsAtEpochMillis = clock.nowEpochMillis() + Duration.ofHours(6).toMillis()
        )
        warnings.answer(WeatherAlerts.Active(listOf(alertAtA)))
        val checkedAtA = clock.nowEpochMillis()

        val repo = repository(backgroundScope)
        repo.updateAlertSession(WeatherAlertSession.Recording)
        repo.pinToHiker(boulder)
        runCurrent()
        assertThat(repo.shownAlerts()).isEqualTo(WeatherAlerts.Active(listOf(alertAtA)))
        assertThat(notifier.delivered.map { it.id }).containsExactly("storm-a")

        // Re-anchored 400 m away with a failed check: A's check still covers B, so its warning stands.
        clock.advanceBy(Duration.ofMinutes(2))
        warnings.failWith()
        repo.focusOnHiker(hopFromBoulder)
        runCurrent()
        assertThat(forecast.requestedCoordinates).containsExactly(boulder, hopFromBoulder).inOrder()
        assertThat(repo.shownAlerts()).isEqualTo(WeatherAlerts.Active(listOf(alertAtA)))
        assertThat(repo.shownSnapshot()?.alertOrigin).isEqualTo(WeatherAlertOrigin(boulder, checkedAtA))
        assertThat(store.stored?.subject).isEqualTo(WeatherSubject.Me(hopFromBoulder))
        assertThat(store.stored?.snapshot?.alertOrigin).isEqualTo(WeatherAlertOrigin(boulder, checkedAtA))

        // Another 400 m on is under the movement threshold from B but 800 m from where A was checked:
        // the warning no longer reads as checked there, and no request goes out inside the floor.
        clock.advanceBy(Duration.ofSeconds(10))
        advanceTimeBy(10_000L)
        repo.hikerMoved(secondHopFromBoulder)
        runCurrent()
        assertThat(forecast.requestedCoordinates).containsExactly(boulder, hopFromBoulder).inOrder()
        repo.assertUncheckedBadge(WeatherSubject.Me(secondHopFromBoulder), 12.0)
        assertThat(notifier.delivered).hasSize(1)

        // Later fixes nearby neither re-anchor nor request again.
        repo.hikerMoved(GeoCoordinate(40.0223, -105.27))
        runCurrent()
        assertThat(forecast.requestedCoordinates).hasSize(2)

        // Once the floor passes, the owed refresh lands at C; its failed check stays unchecked.
        clock.advanceBy(Duration.ofSeconds(55))
        advanceTimeBy(55_000L)
        runCurrent()
        assertThat(forecast.requestedCoordinates)
            .containsExactly(boulder, hopFromBoulder, secondHopFromBoulder).inOrder()
        repo.assertUncheckedBadge(WeatherSubject.Me(secondHopFromBoulder), 12.0)
        assertUncheckedStored(WeatherSubject.Me(secondHopFromBoulder), 12.0)
        assertThat(notifier.delivered).hasSize(1)
    }
}
