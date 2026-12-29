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

    val grade: WeatherIssueGrade
        get() = WeatherIssueGrade(id, severity)

    /** This issue and the earlier ones it replaces. */
    val issueIds: Set<String>
        get() = alert.replacesIds.toSet() + id

    /**
     * When it is over as far as the device knows without another check: at the end the authority
     * gave, or a day after the check when there is no end after it, for want of one or because the
     * clock was wrong then.
     */
    val endEpochMillis: Long
        get() = alert.endsAtEpochMillis?.takeIf { it > origin.checkedAtEpochMillis }
            ?: (origin.checkedAtEpochMillis + UNDATED_WARNING_MILLIS)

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
     * newest of [readings] with a say in it, and otherwise until [endEpochMillis].
     */
    fun standsAt(asOfEpochMillis: Long, readings: Collection<StoredWeatherReading> = emptyList()): Boolean = readings
        .filter { isListedBy(it, asOfEpochMillis) != null }
        .maxByOrNull { it.effectiveAlertOrigin?.checkedAtEpochMillis ?: Long.MIN_VALUE }
        ?.let { isListedBy(it, asOfEpochMillis) }
        ?: (asOfEpochMillis < endEpochMillis)

    /**
     * This warning as the check behind [reading] lists it at [asOfEpochMillis]: the issue that
     * updates it, or the same one with another end, as of that check. Of several it is the worst, and
     * then the one that lasts longest. It is still about the place this one was raised for, wherever
     * within its reach that check was made. A successful check advances the time even for an unchanged issue.
     *
     * An authority may name only the issue before in each update, so a warning that is followed over
     * several has to become the newest one to be found in the next.
     */
    fun updatedBy(reading: StoredWeatherReading, asOfEpochMillis: Long): OpenedWeatherWarning {
        val check = reading.effectiveAlertOrigin
        if (check == null || isListedBy(reading, asOfEpochMillis) != true) return this
        return updatedBy(reading.snapshot.standingIssuesOf(this, asOfEpochMillis), check.checkedAtEpochMillis)
    }

    /** Picks the longest lasting of the worst standing branches eligible to carry this warning. */
    fun updatedBy(branches: List<WeatherAlertSummary>, checkedAtEpochMillis: Long): OpenedWeatherWarning {
        val asOfCheck = origin.copy(checkedAtEpochMillis = checkedAtEpochMillis)
        val current = branches
            .map { copy(alert = it, origin = asOfCheck) }
            .maxWith(compareBy({ it.severity.rank }, { it.endEpochMillis }))
        val isUnchanged = current.id == id &&
            current.severity == severity &&
            current.alert.endsAtEpochMillis == alert.endsAtEpochMillis
        return if (isUnchanged) copy(origin = asOfCheck) else current
    }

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
}

private const val UNDATED_WARNING_MILLIS = 24 * 60 * 60 * 1_000L

/**
 * The last severe-weather warning a notification was posted for, kept until it is over so that a
 * process started later can take the notification down once the warning is withdrawn or has ended,
 * and does not announce again a warning the hiker has opened ([isRead]).
 */
@Serializable
data class PostedWeatherWarning(
    val warning: OpenedWeatherWarning,
    val isRead: Boolean = false,
    /** Read revisions and milder parts of a split, in first-observed order for [WeatherAlertWatch]. */
    val history: List<WeatherIssueGrade> = emptyList()
) {
    fun matchesTap(tap: OpenedWeatherWarning): Boolean =
        (tap.id in warning.issueIds || history.any { it.id == tap.id && it.severity == warning.severity }) &&
            warning.severity.rank <= tap.severity.rank &&
            warning.origin.covers(tap.origin.coordinate)
}

/** All a watch needs from an earlier issue of the standing warning. */
@Serializable
data class WeatherIssueGrade(val id: String, val severity: WeatherAlertSeverity)
