package app.openhikes.core.data

import app.openhikes.core.model.WeatherAlertOrigin
import app.openhikes.core.model.WeatherAlerts
import app.openhikes.core.model.WeatherSnapshot
import app.openhikes.core.testing.FakeWeatherAlertSource
import app.openhikes.core.testing.FakeWeatherReadingSource
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.WeatherTestFixtures
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AlertingWeatherReadingSourceTest {
    private val clock = TestClock(WeatherTestFixtures.DEFAULT_NOW_MILLIS)
    private val thumsee = WeatherTestFixtures.THUMSEE_COORDINATE

    @Test
    fun theWarningAnswerReplacesWhateverTheForecastCarried() = runTest {
        val forecast = FakeWeatherReadingSource { WeatherTestFixtures.snapshot(alerts = WeatherAlerts.Unavailable) }
        val warning = WeatherTestFixtures.severeAlert()
        val warnings = FakeWeatherAlertSource { WeatherAlerts.Active(listOf(warning)) }

        val reading = AlertingWeatherReadingSource(forecast, warnings, clock).fetchReading(thumsee)

        assertThat(reading.alerts).isEqualTo(WeatherAlerts.Active(listOf(warning)))
        assertThat(reading.alertOrigin).isEqualTo(WeatherAlertOrigin(thumsee, reading.capturedAtEpochMillis))
        assertThat(forecast.requestedCoordinates).containsExactly(thumsee)
        assertThat(warnings.requestedCoordinates).containsExactly(thumsee)
    }

    @Test
    fun bothAreAskedAtOnceAndAFailedWarningCheckLeavesTheForecastUnchecked() = runTest {
        val forecastGate = CompletableDeferred<Unit>()
        val forecast = FakeWeatherReadingSource {
            forecastGate.await()
            WeatherTestFixtures.snapshot()
        }
        val warnings = FakeWeatherAlertSource()
        warnings.failWith()

        val pending = async { AlertingWeatherReadingSource(forecast, warnings, clock).fetchReading(thumsee) }
        runCurrent()
        // The warning request went out while the forecast was still on its way.
        assertThat(warnings.requestedCoordinates).containsExactly(thumsee)
        forecastGate.complete(Unit)

        val reading = pending.await()
        assertThat(reading.temperatureCelsius).isEqualTo(12.0)
        assertThat(reading.alerts).isNull()
        assertThat(reading.alertOrigin).isNull()
    }

    @Test
    fun theForecastIsHandedOnWithoutWaitingForWarningsStillOut() = runTest {
        val warningGate = CompletableDeferred<WeatherAlerts>()
        val forecast = FakeWeatherReadingSource { WeatherTestFixtures.snapshot(alerts = WeatherAlerts.Unavailable) }
        val warnings = FakeWeatherAlertSource { warningGate.await() }
        val handedOn = mutableListOf<WeatherSnapshot>()

        val pending = async {
            AlertingWeatherReadingSource(forecast, warnings, clock).fetchReading(thumsee) { handedOn += it }
        }
        runCurrent()
        // The forecast is out as soon as it is there, its warnings not checked yet, never "none".
        assertThat(handedOn).hasSize(1)
        assertThat(handedOn.single().temperatureCelsius).isEqualTo(12.0)
        assertThat(handedOn.single().alerts).isNull()
        assertThat(handedOn.single().alertOrigin).isNull()
        assertThat(pending.isCompleted).isFalse()

        val warning = WeatherTestFixtures.severeAlert()
        warningGate.complete(WeatherAlerts.Active(listOf(warning)))
        val completed = pending.await()
        assertThat(completed.alerts).isEqualTo(WeatherAlerts.Active(listOf(warning)))
        assertThat(completed.alertOrigin).isEqualTo(WeatherAlertOrigin(thumsee, completed.capturedAtEpochMillis))
        assertThat(handedOn).hasSize(1)
    }

    @Test
    fun aForecastFailureFailsTheReadingAndCancelsTheWarningRequest() = runTest {
        val forecastGate = CompletableDeferred<Unit>()
        val warningStarted = CompletableDeferred<Unit>()
        val warningGate = CompletableDeferred<WeatherAlerts>()
        var warningCancelled = false
        val forecast = FakeWeatherReadingSource {
            forecastGate.await()
            WeatherTestFixtures.snapshot()
        }
        val warnings = FakeWeatherAlertSource {
            warningStarted.complete(Unit)
            try {
                warningGate.await()
            } catch (cancelled: CancellationException) {
                warningCancelled = true
                throw cancelled
            }
        }

        val pending = async {
            runCatching { AlertingWeatherReadingSource(forecast, warnings, clock).fetchReading(thumsee) }
        }
        warningStarted.await()
        forecastGate.completeExceptionally(IOException("offline"))

        val failure = pending.await().exceptionOrNull()
        assertThat(failure).isInstanceOf(IOException::class.java)
        assertThat(warningCancelled).isTrue()
        assertThat(warningGate.isCompleted).isFalse()
    }

    @Test
    fun callerCancellationCancelsBothRequestsAndPropagatesCancellation() = runTest {
        val forecastStarted = CompletableDeferred<Unit>()
        val warningStarted = CompletableDeferred<Unit>()
        val forecastGate = CompletableDeferred<WeatherSnapshot>()
        val warningGate = CompletableDeferred<WeatherAlerts>()
        var forecastCancelled = false
        var warningCancelled = false
        val forecast = FakeWeatherReadingSource {
            forecastStarted.complete(Unit)
            try {
                forecastGate.await()
            } catch (cancelled: CancellationException) {
                forecastCancelled = true
                throw cancelled
            }
        }
        val warnings = FakeWeatherAlertSource {
            warningStarted.complete(Unit)
            try {
                warningGate.await()
            } catch (cancelled: CancellationException) {
                warningCancelled = true
                throw cancelled
            }
        }

        val pending = async { AlertingWeatherReadingSource(forecast, warnings, clock).fetchReading(thumsee) }
        forecastStarted.await()
        warningStarted.await()
        pending.cancel()

        val failure = runCatching { pending.await() }.exceptionOrNull()
        assertThat(failure).isInstanceOf(CancellationException::class.java)
        assertThat(forecastCancelled).isTrue()
        assertThat(warningCancelled).isTrue()
        assertThat(forecastGate.isCompleted).isFalse()
        assertThat(warningGate.isCompleted).isFalse()
    }
}
