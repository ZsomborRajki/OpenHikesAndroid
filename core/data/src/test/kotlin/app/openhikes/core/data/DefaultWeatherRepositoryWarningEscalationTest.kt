package app.openhikes.core.data

import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.weather.NwsAlertsDecoder
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.OpenedWeatherWarning
import app.openhikes.core.model.StoredWeatherReading
import app.openhikes.core.model.WeatherAlertSession
import app.openhikes.core.model.WeatherAlertSummary
import app.openhikes.core.model.WeatherAlerts
import app.openhikes.core.model.WeatherPollingPolicy
import app.openhikes.core.testing.FakeWeatherAlertSource
import app.openhikes.core.testing.FakeWeatherPlaceNameSource
import app.openhikes.core.testing.FakeWeatherReadingSource
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.WeatherTestFixtures
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * End-to-end NWS warning escalation chains through [NwsAlertsDecoder], [DefaultWeatherRepository],
 * and a fake [WeatherAlertNotifier].
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DefaultWeatherRepositoryWarningEscalationTest {
    private val boulder = GeoCoordinate(40.015, -105.27)
    private val walkedHike = HikeId("walked")
    private val clock = TestClock(Instant.ofEpochMilli(WeatherTestFixtures.DEFAULT_NOW_MILLIS))

    private val forecast = FakeWeatherReadingSource {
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

    private fun TestScope.poll(repo: DefaultWeatherRepository) {
        clock.advanceBy(Duration.ofMinutes(2))
        repo.refreshNow()
        runCurrent()
    }

    @Test
    fun nwsUpgradeAfterSameGradeOrDowngradeInterruptsOnceAndRepeatsStayQuiet() = runTest {
        val sequences = listOf(
            "same-grade-then-upgrade" to listOf("Severe", "Severe", "Extreme"),
            "downgrade-to-severe-then-upgrade" to listOf("Extreme", "Severe", "Extreme"),
            "downgrade-to-moderate-then-upgrade" to listOf("Severe", "Moderate", "Severe")
        )
        for ((prefix, severities) in sequences) {
            notifier.attempts.clear()
            notifier.delivered.clear()
            store.stored = null
            val repo = repository(backgroundScope)
            repo.updateAlertSession(WeatherAlertSession.Walking(walkedHike))

            val newlyDelivered = mutableListOf<Int>()
            var lastDecoded: WeatherAlerts = WeatherAlerts.Clear
            severities.forEachIndexed { index, severity ->
                val id = "$prefix-$index"
                val refs = if (index == 0) emptyList() else listOf("$prefix-${index - 1}")
                lastDecoded = NwsAlertsDecoder.decode(nwsWarningBody(id, severity, refs), boulder)
                warnings.answer(lastDecoded)
                val before = notifier.delivered.size
                if (index == 0) {
                    repo.focusOnTrail(walkedHike, "Flatirons", listOf(boulder))
                    runCurrent()
                } else {
                    poll(repo)
                }
                newlyDelivered += notifier.delivered.size - before
            }
            assertThat(newlyDelivered).containsExactly(1, 0, 1).inOrder()
            assertThat(notifier.delivered.map { it.id }).containsExactly("$prefix-0", "$prefix-2").inOrder()

            // Repeating the final NWS response stays quiet.
            warnings.answer(lastDecoded)
            poll(repo)
            assertThat(notifier.delivered).hasSize(2)
        }
    }

    @Test
    fun nwsReescalatedUpgradeRefusedDeliveryRetriesAndThenStaysQuiet() = runTest {
        val repo = repository(backgroundScope)
        repo.updateAlertSession(WeatherAlertSession.Walking(walkedHike))

        warnings.answer(NwsAlertsDecoder.decode(nwsWarningBody("storm-1", "Severe"), boulder))
        repo.focusOnTrail(walkedHike, "Flatirons", listOf(boulder))
        runCurrent()
        assertThat(notifier.delivered.map { it.id }).containsExactly("storm-1")

        warnings.answer(NwsAlertsDecoder.decode(nwsWarningBody("storm-2", "Moderate", listOf("storm-1")), boulder))
        poll(repo)
        assertThat(notifier.delivered).hasSize(1)

        // Authority lists the full reference chain; delivery is refused on the first attempt.
        val reescalated = NwsAlertsDecoder.decode(
            nwsWarningBody("storm-3", "Severe", listOf("storm-1", "storm-2")),
            boulder
        )
        notifier.permitted = false
        warnings.answer(reescalated)
        poll(repo)
        assertThat(notifier.attempts.map { it.id }).containsExactly("storm-1", "storm-3").inOrder()
        assertThat(notifier.delivered.map { it.id }).containsExactly("storm-1")

        // Next poll retries once delivery is permitted, then a repeat stays quiet.
        notifier.permitted = true
        poll(repo)
        assertThat(notifier.delivered.map { it.id }).containsExactly("storm-1", "storm-3").inOrder()

        poll(repo)
        assertThat(notifier.delivered).hasSize(2)
    }

    @Test
    fun nwsSevereAfterARefusedUpgradeAndAModerateUpdateInterruptsOnce() = runTest {
        val repo = repository(backgroundScope)
        repo.updateAlertSession(WeatherAlertSession.Walking(walkedHike))

        warnings.answer(NwsAlertsDecoder.decode(nwsWarningBody("gale-a", "Severe"), boulder))
        repo.focusOnTrail(walkedHike, "Flatirons", listOf(boulder))
        runCurrent()

        notifier.permitted = false
        warnings.answer(NwsAlertsDecoder.decode(nwsWarningBody("gale-b", "Extreme", listOf("gale-a")), boulder))
        poll(repo)

        warnings.answer(NwsAlertsDecoder.decode(nwsWarningBody("gale-c", "Moderate", listOf("gale-b")), boulder))
        poll(repo)
        notifier.permitted = true

        val latest = NwsAlertsDecoder.decode(
            nwsWarningBody("gale-d", "Severe", listOf("gale-a", "gale-b", "gale-c")),
            boulder
        )
        warnings.answer(latest)
        poll(repo)
        poll(repo)
        assertThat(notifier.attempts.map { it.id }).contains("gale-b")
        assertThat(notifier.delivered.map { it.id }).containsExactly("gale-a", "gale-d").inOrder()
    }

    @Test
    fun nwsSevereAfterMinorThenModerateUpdatesInterruptsOnce() = runTest {
        val repo = repository(backgroundScope)
        repo.updateAlertSession(WeatherAlertSession.Walking(walkedHike))

        warnings.answer(NwsAlertsDecoder.decode(nwsWarningBody("hail-a", "Severe"), boulder))
        repo.focusOnTrail(walkedHike, "Flatirons", listOf(boulder))
        runCurrent()
        warnings.answer(NwsAlertsDecoder.decode(nwsWarningBody("hail-b", "Minor", listOf("hail-a")), boulder))
        poll(repo)
        warnings.answer(NwsAlertsDecoder.decode(nwsWarningBody("hail-c", "Moderate", listOf("hail-b")), boulder))
        poll(repo)
        warnings.answer(
            NwsAlertsDecoder.decode(nwsWarningBody("hail-d", "Severe", listOf("hail-a", "hail-c")), boulder)
        )
        poll(repo)
        poll(repo)
        assertThat(notifier.delivered.map { it.id }).containsExactly("hail-a", "hail-d").inOrder()
    }

    private fun nwsWarningBody(id: String, severity: String, references: List<String> = emptyList()): String {
        val refsJson = references.joinToString(",") { ref -> """{"identifier":"$ref"}""" }
        val messageType = if (references.isEmpty()) "Alert" else "Update"
        return """
            {
              "type": "FeatureCollection",
              "features": [
                {
                  "properties": {
                    "id": "$id",
                    "status": "Actual",
                    "messageType": "$messageType",
                    "severity": "$severity",
                    "event": "Winter Storm Warning",
                    "senderName": "NWS Boulder CO",
                    "references": [$refsJson]
                  }
                }
              ]
            }
        """.trimIndent()
    }
}
