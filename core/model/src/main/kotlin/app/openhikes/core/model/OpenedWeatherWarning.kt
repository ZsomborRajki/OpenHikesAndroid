package app.openhikes.core.model

import kotlinx.serialization.Serializable

/**
 * A severe-weather warning as its notification carries it: what the authority said ([alert]), where
 * and when that was checked ([origin]), and what the notification called the place, if anything.
 *
 * It is all a tap needs to show the warning, so the warning is found whatever the app remembers:
 * after Android ended the process, without a connection, and once the hiker or the forecast has
 * moved on to another place.
 */
@Serializable
data class OpenedWeatherWarning(
    val alert: WeatherAlertSummary,
    val origin: WeatherAlertOrigin,
    val placeName: String? = null
) {
    val id: String
        get() = alert.id

    val severity: WeatherAlertSeverity
        get() = alert.severity

    /**
     * Whether the warning check behind [reading] lists this warning, or an update of it, as standing
     * at [asOfEpochMillis]. `null` when that check has no say in it: it was made before this one,
     * covers another place, or found no authority to ask.
     */
    fun isListedBy(reading: StoredWeatherReading, asOfEpochMillis: Long): Boolean? {
        val check = reading.effectiveAlertOrigin
        val hasSay = check != null &&
            check.checkedAtEpochMillis >= origin.checkedAtEpochMillis &&
            check.covers(origin.coordinate) &&
            reading.snapshot.alerts != WeatherAlerts.Unavailable
        return if (hasSay) reading.snapshot.holdsWarning(this, asOfEpochMillis) else null
    }

    /**
     * Whether this warning still stands at [asOfEpochMillis] as far as the device knows: by the
     * newest of [readings] with a say in it, and otherwise until the end the authority gave. With no
     * end after the check, for want of one or because the clock was wrong then, it counts for a day.
     */
    fun standsAt(asOfEpochMillis: Long, readings: Collection<StoredWeatherReading> = emptyList()): Boolean = readings
        .filter { isListedBy(it, asOfEpochMillis) != null }
        .maxByOrNull { it.effectiveAlertOrigin?.checkedAtEpochMillis ?: Long.MIN_VALUE }
        ?.let { isListedBy(it, asOfEpochMillis) }
        ?: (asOfEpochMillis < ownEndEpochMillis)

    /**
     * [reading]'s snapshot with this warning among its warnings: as it is where its own check has a
     * say, and otherwise with this warning tied to the check it came from.
     */
    fun shownIn(reading: StoredWeatherReading, asOfEpochMillis: Long): WeatherSnapshot =
        if (isListedBy(reading, asOfEpochMillis) != null) {
            reading.snapshot
        } else {
            reading.snapshot.copy(alerts = WeatherAlerts.Active(listOf(alert)), alertOrigin = origin)
        }

    private val ownEndEpochMillis: Long
        get() = alert.endsAtEpochMillis?.takeIf { it > origin.checkedAtEpochMillis }
            ?: (origin.checkedAtEpochMillis + UNDATED_WARNING_MILLIS)
}

private const val UNDATED_WARNING_MILLIS = 24 * 60 * 60 * 1_000L

/**
 * The last severe-weather warning a notification was posted for, kept until it is over so that a
 * process started later can take the notification down once the warning is withdrawn, and does not
 * announce again a warning the hiker has opened ([isRead]).
 */
@Serializable
data class PostedWeatherWarning(val warning: OpenedWeatherWarning, val isRead: Boolean = false)
