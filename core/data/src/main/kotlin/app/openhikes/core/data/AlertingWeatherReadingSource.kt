package app.openhikes.core.data

import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.WeatherAlertOrigin
import app.openhikes.core.model.WeatherAlertSource
import app.openhikes.core.model.WeatherAlerts
import app.openhikes.core.model.WeatherReadingSource
import app.openhikes.core.model.WeatherSnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

/**
 * Joins a forecast with the official warnings standing over the same coordinate, asking both at once.
 *
 * The forecast decides whether there is a reading at all: when it fails, the warning request is
 * cancelled and the failure propagates. A warning request that fails leaves the forecast usable with
 * [WeatherSnapshot.alerts] `null`, meaning "not checked", so the sheet never words a missed check as
 * [WeatherAlerts.Clear] or [WeatherAlerts.Unavailable] (the repository keeps warnings it already
 * knows about; see `DefaultWeatherRepository`).
 *
 * The forecast never waits for the warnings: when they are still out once it lands, it is handed on
 * at once with [WeatherSnapshot.alerts] `null` (not checked yet), and the whole reading follows when
 * the warning service answers or gives up.
 *
 * Both are stamped with [clock]'s wall time as they arrive, which their age is measured by: the
 * forecast's own time is the provider's, rounded down to the quarter hour.
 */
internal class AlertingWeatherReadingSource(
    private val forecastSource: WeatherReadingSource,
    private val alertSource: WeatherAlertSource,
    private val clock: OpenHikesClock
) : WeatherReadingSource {
    override suspend fun fetchReading(coordinate: GeoCoordinate): WeatherSnapshot = fetchReading(coordinate) {}

    override suspend fun fetchReading(
        coordinate: GeoCoordinate,
        onForecast: suspend (WeatherSnapshot) -> Unit
    ): WeatherSnapshot = coroutineScope {
        val alerts = async { checkAlerts(coordinate) }
        // A forecast failure leaves this scope and cancels the warning request with it.
        val forecast = forecastSource.fetchReading(coordinate).copy(receivedAtEpochMillis = clock.nowEpochMillis())
        if (!alerts.isCompleted) onForecast(forecast.withoutAlerts())
        forecast.checkedBy(alerts.await())
    }

    override suspend fun recheckWarnings(reading: WeatherSnapshot, coordinate: GeoCoordinate): WeatherSnapshot =
        reading.checkedBy(checkAlerts(coordinate))

    private fun WeatherSnapshot.checkedBy(check: CheckedAlerts?): WeatherSnapshot = if (check == null) {
        withoutAlerts()
    } else {
        val origin = WeatherAlertOrigin(check.coordinate, check.arrivedAtEpochMillis, clockAheadMillis)
        copy(alerts = check.alerts, alertOrigin = origin)
    }

    private class CheckedAlerts(
        val alerts: WeatherAlerts,
        val coordinate: GeoCoordinate,
        val arrivedAtEpochMillis: Long
    )

    private suspend fun checkAlerts(coordinate: GeoCoordinate): CheckedAlerts? = try {
        CheckedAlerts(alertSource.fetchAlerts(coordinate), coordinate, clock.nowEpochMillis())
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (@Suppress("TooGenericExceptionCaught") _: Throwable) {
        null
    }
}
