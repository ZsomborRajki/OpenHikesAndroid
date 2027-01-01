package app.openhikes.core.model

import java.time.Instant
import java.time.ZoneId
import kotlin.math.max
import kotlinx.serialization.Serializable

/**
 * Provider credit and license metadata for Open-Meteo weather forecasts (CC BY 4.0).
 */
object WeatherCredit {
    const val WEBSITE_URL = "https://open-meteo.com"
    const val LICENSE_URL = "https://creativecommons.org/licenses/by/4.0/"
    const val ATTRIBUTION_NOTICE = "Weather data by Open-Meteo.com (CC BY 4.0)"
}

/**
 * Wind speed, blowing-from bearing (0° = North, clockwise), and optional gust above sustained speed.
 */
data class WeatherWind(
    val speedMetersPerSecond: Double? = null,
    val directionDegrees: Double? = null,
    val gustMetersPerSecond: Double? = null
) {
    val hasAnyMeasurement: Boolean
        get() = speedMetersPerSecond != null || directionDegrees != null || gustMetersPerSecond != null
}

/**
 * World Health Organization ultraviolet exposure bands with stable serialized storage keys.
 */
enum class WeatherUvCategory(val storageKey: String) {
    LOW("low"),
    MODERATE("moderate"),
    HIGH("high"),
    VERY_HIGH("veryHigh"),
    EXTREME("extreme");

    companion object {
        private const val MODERATE_MIN = 3
        private const val HIGH_MIN = 6
        private const val VERY_HIGH_MIN = 8
        private const val EXTREME_MIN = 11

        fun fromIndex(value: Int): WeatherUvCategory = when {
            value >= EXTREME_MIN -> EXTREME
            value >= VERY_HIGH_MIN -> VERY_HIGH
            value >= HIGH_MIN -> HIGH
            value >= MODERATE_MIN -> MODERATE
            else -> LOW
        }

        fun fromStorageKey(key: String): WeatherUvCategory? = entries.firstOrNull { it.storageKey == key }
    }
}

/**
 * Ultraviolet index reading paired with its WHO band.
 */
data class WeatherUvIndex(val value: Int, val category: WeatherUvCategory = WeatherUvCategory.fromIndex(value))

/**
 * Current meteorological measurements carried inside a [WeatherSnapshot].
 *
 * Nullable fields distinguish unavailable measurements from measured zero; all values use
 * canonical SI/metric units so cached snapshots remain independent of user unit preferences.
 */
data class WeatherConditions(
    val apparentTemperatureCelsius: Double? = null,
    val dewPointCelsius: Double? = null,
    val humidityFraction: Double? = null,
    val cloudCoverFraction: Double? = null,
    val pressureHpa: Double? = null,
    val uvIndex: WeatherUvIndex? = null,
    val visibilityMeters: Double? = null,
    val precipitationMmPerHour: Double? = null,
    val wind: WeatherWind? = null
)

/**
 * Sunrise, sunset, civil dusk, and daily temperature range.
 *
 * Every sun instant is nullable because Arctic/Antarctic summer and winter days legitimately have
 * no sunrise, sunset, or civil twilight end.
 */
data class WeatherDaylight(
    val sunriseEpochMillis: Long? = null,
    val sunsetEpochMillis: Long? = null,
    val civilDuskEpochMillis: Long? = null,
    val highTemperatureCelsius: Double? = null,
    val lowTemperatureCelsius: Double? = null
) {
    val hasDaylightTimes: Boolean
        get() = sunriseEpochMillis != null || sunsetEpochMillis != null || civilDuskEpochMillis != null

    /**
     * Remaining walking light until civil dusk in whole seconds, or `null` before sunrise, after
     * the light has gone or when there is no dusk.
     */
    fun remainingLightSeconds(asOfEpochMillis: Long): Long? {
        val dusk = civilDuskEpochMillis
        if (dusk == null || (sunriseEpochMillis != null && asOfEpochMillis < sunriseEpochMillis)) return null
        val diffMillis = dusk - asOfEpochMillis
        return if (diffMillis > 0L) diffMillis / MILLIS_PER_SECOND else null
    }

    companion object {
        private const val MILLIS_PER_SECOND = 1_000L
    }
}

/**
 * Cached daylight reading for a walked trail paired with that snapshot's own IANA time zone ID,
 * keeping dusk alerts in the trail's local clock even when the weather chip shows another place.
 */
data class WalkDaylight(val daylight: WeatherDaylight, val timeZoneId: String? = null)

/**
 * Retention policy for hourly forecast entries.
 */
object WeatherHourlyPolicy {
    const val HORIZON = 12
    const val HOUR_MILLIS = 3_600_000L
}

/**
 * Single hour in the upcoming forecast strip.
 */
data class WeatherHourSummary(
    val epochMillis: Long,
    val icon: WeatherIcon?,
    val temperatureCelsius: Double,
    val precipitationChance: Double? = null
) {
    fun isInProgress(asOfEpochMillis: Long): Boolean = epochMillis <= asOfEpochMillis

    companion object {
        fun upcoming(strip: List<WeatherHourSummary>, asOfEpochMillis: Long): List<WeatherHourSummary> =
            strip.filter { it.epochMillis + WeatherHourlyPolicy.HOUR_MILLIS > asOfEpochMillis }
    }
}

/**
 * Retention policy for daily forecast entries.
 */
object WeatherDailyPolicy {
    const val HORIZON = 7
}

/**
 * Resolves forecast day spans from consecutive day starts so cross-timezone and DST transitions
 * always match the forecast's local midnight rather than the reader's device timezone.
 */
object WeatherForecastDay {
    fun endEpochMillis(index: Int, starts: List<Long>, zoneId: ZoneId): Long? {
        if (index !in starts.indices) return null
        val nextIndex = index + 1
        return if (nextIndex < starts.size) {
            starts[nextIndex]
        } else {
            Instant.ofEpochMilli(starts[index])
                .atZone(zoneId)
                .plusDays(1L)
                .toInstant()
                .toEpochMilli()
        }
    }

    fun indexContaining(epochMillis: Long, starts: List<Long>, zoneId: ZoneId): Int? {
        val index = starts.indexOfLast { it <= epochMillis }
        val end = if (index >= 0) endEpochMillis(index, starts, zoneId) else null
        return when {
            index < 0 -> null
            end == null || epochMillis < end -> index
            else -> null
        }
    }
}

/**
 * Single day in the 7-day forecast, carrying its own solar times so the Daylight card stays
 * aligned with the day currently in progress even when a cached reading crosses midnight.
 */
data class WeatherDaySummary(
    val epochMillis: Long,
    val icon: WeatherIcon?,
    val highTemperatureCelsius: Double,
    val lowTemperatureCelsius: Double,
    val precipitationChance: Double? = null,
    val sunriseEpochMillis: Long? = null,
    val sunsetEpochMillis: Long? = null,
    val civilDuskEpochMillis: Long? = null
) {
    val daylight: WeatherDaylight
        get() = WeatherDaylight(
            sunriseEpochMillis = sunriseEpochMillis,
            sunsetEpochMillis = sunsetEpochMillis,
            civilDuskEpochMillis = civilDuskEpochMillis,
            highTemperatureCelsius = highTemperatureCelsius,
            lowTemperatureCelsius = lowTemperatureCelsius
        )

    fun isInProgress(asOfEpochMillis: Long): Boolean = epochMillis <= asOfEpochMillis

    companion object {
        fun upcoming(week: List<WeatherDaySummary>, asOfEpochMillis: Long, zoneId: ZoneId): List<WeatherDaySummary> {
            val starts = week.map { it.epochMillis }
            return week.indices
                .filter { index ->
                    val end = WeatherForecastDay.endEpochMillis(index, starts, zoneId)
                    end == null || end > asOfEpochMillis
                }
                .map { week[it] }
        }

        /** The day of [week] under way at [asOfEpochMillis], or `null` when it holds none. */
        fun today(week: List<WeatherDaySummary>, asOfEpochMillis: Long, zoneId: ZoneId): WeatherDaySummary? =
            WeatherForecastDay.indexContaining(asOfEpochMillis, week.map { it.epochMillis }, zoneId)?.let { week[it] }
    }
}

/**
 * Issuing authority severity grade ordered from least ([UNKNOWN]) to worst ([EXTREME]).
 */
enum class WeatherAlertSeverity(val storageKey: String) {
    UNKNOWN("unknown"),
    MINOR("minor"),
    MODERATE("moderate"),
    SEVERE("severe"),
    EXTREME("extreme");

    val rank: Int
        get() = ordinal

    companion object {
        fun fromStorageKey(key: String): WeatherAlertSeverity? = entries.firstOrNull { it.storageKey == key }
    }
}

/**
 * Single meteorological warning carrying a mandatory authority link.
 *
 * [endsAtEpochMillis] is when the issuing authority says the hazard ends, when it says so: a cached
 * reading stops drawing or announcing the warning after that instant (see [WeatherAlerts.standingAt]).
 * [replacesIds] names the earlier issues of the same warning that this one updates, so an update at
 * the same grade is not news but an upgrade is (see [WeatherAlertWatch]). [languageTag] is the BCP 47
 * language the authority wrote [summary] in, when known, so a screen reader can voice it correctly.
 */
@Serializable
data class WeatherAlertSummary(
    val id: String,
    val summary: String,
    val severity: WeatherAlertSeverity,
    val detailsUrl: String,
    val source: String,
    val endsAtEpochMillis: Long? = null,
    val replacesIds: List<String> = emptyList(),
    val languageTag: String? = null
) {
    companion object {
        fun worstFirst(summaries: List<WeatherAlertSummary>): List<WeatherAlertSummary> =
            summaries.sortedByDescending { it.severity.rank }
    }
}

/**
 * Three-way alert state distinguishing "watched with nothing standing" ([Clear]) from
 * "no alerting authority reported for this area" ([Unavailable]).
 */
sealed interface WeatherAlerts {
    data class Active(val alerts: List<WeatherAlertSummary>) : WeatherAlerts {
        init {
            require(alerts.isNotEmpty()) { "Active WeatherAlerts must contain at least one alert" }
        }
    }

    data object Clear : WeatherAlerts

    data object Unavailable : WeatherAlerts

    val summaries: List<WeatherAlertSummary>
        get() = when (this) {
            is Active -> alerts
            Clear, Unavailable -> emptyList()
        }

    /**
     * The alerts still standing at [asOfEpochMillis], for an answer that arrived at
     * [checkedAtEpochMillis], both by this device's clock, which was [clockAheadMillis] fast then. A
     * cached reading keeps the warnings it was fetched with, so ones the authority said have ended
     * since are dropped (see [WeatherAlertOrigin.endOf]).
     *
     * When every warning has ended since, nobody has checked for new ones, so the answer is `null`
     * ("not checked") rather than [Clear].
     */
    fun standingAt(asOfEpochMillis: Long, checkedAtEpochMillis: Long, clockAheadMillis: Long = 0L): WeatherAlerts? =
        when (this) {
            Clear, Unavailable -> this
            is Active -> {
                val standing = alerts.filterNot { alert ->
                    val end = alert.endsAtEpochMillis?.let {
                        WeatherAlertOrigin.endOf(it, asOfEpochMillis, checkedAtEpochMillis, clockAheadMillis)
                    }
                    end != null && end <= asOfEpochMillis
                }
                when {
                    standing.size == alerts.size -> this
                    standing.isEmpty() -> null
                    else -> Active(standing)
                }
            }
        }
}

/**
 * Where and when a [WeatherSnapshot]'s [WeatherSnapshot.alerts] were checked, so warnings carried
 * across a failed check stay tied to the original check instead of inheriting a newer forecast's
 * location or freshness.
 *
 * [checkedAtEpochMillis] is this device's wall clock as the answer arrived, never the provider's
 * time: a check's age, and which warnings have ended since, compare that clock with itself. It is
 * kept across a restart, so it cannot be the monotonic clock.
 *
 * [clockAheadMillis] is how far that clock was ahead of the forecast provider's then, or zero while
 * the two agree (see [WeatherSnapshot.clockAheadMillis]).
 */
@Serializable
data class WeatherAlertOrigin(
    val coordinate: GeoCoordinate,
    val checkedAtEpochMillis: Long,
    val clockAheadMillis: Long = 0L
) {
    /** When the check was made by the clock as it is at [asOfEpochMillis], also if it was put right since. */
    fun madeAt(asOfEpochMillis: Long): Long =
        if (checkedAtEpochMillis > asOfEpochMillis) checkedAtEpochMillis - clockAheadMillis else checkedAtEpochMillis

    /** See the companion's [endOf]. */
    fun endOf(endsAtEpochMillis: Long, asOfEpochMillis: Long): Long =
        endOf(endsAtEpochMillis, asOfEpochMillis, checkedAtEpochMillis, clockAheadMillis)

    /**
     * Orders checks by when they were made, greatest last. One that lies ahead of [asOfEpochMillis]
     * was made before the device's clock was set back, so it is older than any that does not.
     */
    fun recencyAt(asOfEpochMillis: Long): Long = recency(checkedAtEpochMillis, asOfEpochMillis)

    /**
     * Whether a warning check at [coordinate] still covers [target]. A materially different point
     * (at or beyond [WeatherFocus.MOVEMENT_THRESHOLD_METERS]) is not covered even when both share
     * a cache key.
     */
    fun covers(target: GeoCoordinate): Boolean =
        RouteGeometry.distanceMeters(coordinate, target) < WeatherFocus.MOVEMENT_THRESHOLD_METERS

    companion object {
        /** See [recencyAt]. */
        fun recency(checkedAtEpochMillis: Long, asOfEpochMillis: Long): Long =
            if (checkedAtEpochMillis > asOfEpochMillis) Long.MIN_VALUE + checkedAtEpochMillis else checkedAtEpochMillis

        /**
         * When a warning the authority ends at [endsAtEpochMillis] is over by this device's clock: later
         * by as much as the clock was ahead at the check. One listed past its end even so, by an
         * authority slow to drop it or a clock a few minutes fast, stands no longer than its check is
         * fresh, so without a connection it does not look current for hours. After the clock was set
         * back, the authority's own time counts.
         */
        fun endOf(
            endsAtEpochMillis: Long,
            asOfEpochMillis: Long,
            checkedAtEpochMillis: Long,
            clockAheadMillis: Long
        ): Long {
            val end = endsAtEpochMillis + clockAheadMillis
            return when {
                asOfEpochMillis < checkedAtEpochMillis -> endsAtEpochMillis
                end > checkedAtEpochMillis -> end
                else -> checkedAtEpochMillis + WeatherPollingPolicy.Standard.stalenessMillis
            }
        }
    }
}

/**
 * Complete provider-agnostic weather reading driving both the map badge and the forecast sheet.
 *
 * [capturedAtEpochMillis] is the provider's own time for the conditions, which the sheet shows.
 * [receivedAtEpochMillis] is this device's wall clock as the reading arrived: its age is measured
 * from there, so a phone whose clock is wrong does not take a new forecast for an old one.
 */
data class WeatherSnapshot(
    val icon: WeatherIcon?,
    val temperatureCelsius: Double,
    val conditionCode: WeatherConditionCode?,
    val isDaylight: Boolean?,
    val capturedAtEpochMillis: Long,
    val conditions: WeatherConditions,
    val hourly: List<WeatherHourSummary> = emptyList(),
    val days: List<WeatherDaySummary> = emptyList(),
    val daylight: WeatherDaylight? = null,
    val alerts: WeatherAlerts? = null,
    val forecastTimeZoneId: String? = null,
    val alertOrigin: WeatherAlertOrigin? = null,
    val receivedAtEpochMillis: Long? = null
) {
    /** Where this reading's age starts; the provider's time for one kept without its arrival. */
    val agedFromEpochMillis: Long
        get() = receivedAtEpochMillis ?: capturedAtEpochMillis

    /**
     * How far this device's clock was ahead of the provider's as the reading arrived. The provider
     * rounds its time down to the quarter hour, so a smaller difference says nothing and is zero.
     */
    val clockAheadMillis: Long
        get() = (agedFromEpochMillis - capturedAtEpochMillis).takeIf { it > PROVIDER_TIME_SLACK_MILLIS } ?: 0L

    fun ageSeconds(asOfEpochMillis: Long): Long = ageMillis(asOfEpochMillis) / MILLIS_PER_SECOND

    fun millisUntilStale(asOfEpochMillis: Long, policy: WeatherPollingPolicy = WeatherPollingPolicy.Standard): Long =
        max(0L, policy.stalenessMillis - ageMillis(asOfEpochMillis))

    fun isStale(asOfEpochMillis: Long, policy: WeatherPollingPolicy = WeatherPollingPolicy.Standard): Boolean =
        ageMillis(asOfEpochMillis) >= policy.stalenessMillis

    /** An arrival still ahead was stamped before the clock was set back: the provider's time is the better one. */
    private fun ageMillis(asOfEpochMillis: Long): Long {
        val start = agedFromEpochMillis.takeIf { it <= asOfEpochMillis } ?: capturedAtEpochMillis
        return max(0L, asOfEpochMillis - start)
    }

    /**
     * When [alerts] were checked by the clock as it is at [asOfEpochMillis] (see
     * [WeatherAlertOrigin.madeAt]), or `null` when this reading has no warning check result.
     * Readings that do not carry an explicit [alertOrigin] (freshly fetched without carrying over,
     * or loaded from an older persisted payload) use [agedFromEpochMillis].
     */
    fun alertsCheckedAt(asOfEpochMillis: Long): Long? =
        if (alerts == null) null else alertOrigin?.madeAt(asOfEpochMillis) ?: agedFromEpochMillis

    /**
     * Whether the warning check behind [alerts] is stale (or absent) at [asOfEpochMillis].
     * Warnings carried from an earlier check keep that check's age instead of appearing fresh when
     * a new forecast arrives.
     */
    fun areAlertsStale(asOfEpochMillis: Long, policy: WeatherPollingPolicy = WeatherPollingPolicy.Standard): Boolean {
        val checkedAt = alertsCheckedAt(asOfEpochMillis) ?: return true
        return max(0L, asOfEpochMillis - checkedAt) >= policy.stalenessMillis
    }

    /**
     * The warnings this reading holds that still stand at [asOfEpochMillis]: `null` when it was not
     * checked or every warning it held has ended since (see [WeatherAlerts.standingAt]).
     */
    fun standingAlertsAt(asOfEpochMillis: Long): WeatherAlerts? = alerts?.standingAt(
        asOfEpochMillis = asOfEpochMillis,
        checkedAtEpochMillis = alertOrigin?.checkedAtEpochMillis ?: agedFromEpochMillis,
        clockAheadMillis = alertOrigin?.clockAheadMillis ?: 0L
    )

    /**
     * Whether [warning], or an update of it, still stands in this reading at [asOfEpochMillis].
     */
    fun holdsWarning(warning: OpenedWeatherWarning, asOfEpochMillis: Long): Boolean =
        standingIssuesOf(warning, asOfEpochMillis).isNotEmpty()

    /**
     * [warning] and the updates of it that still stand in this reading at [asOfEpochMillis]. An issue
     * that replaced the same one as [warning] did counts too: the authority split that one in two.
     */
    fun standingIssuesOf(warning: OpenedWeatherWarning, asOfEpochMillis: Long): List<WeatherAlertSummary> {
        val issueIds = warning.issueIds
        return standingAlertsAt(asOfEpochMillis)?.summaries.orEmpty()
            .filter { alert -> alert.id == warning.id || alert.replacesIds.any(issueIds::contains) }
    }

    /**
     * This reading with any warning data cleared to "not checked".
     */
    fun withoutAlerts(): WeatherSnapshot =
        if (alerts == null && alertOrigin == null) this else copy(alerts = null, alertOrigin = null)

    /**
     * This reading with [alerts] tied to the [coordinate] and [checkedAtEpochMillis] they came from.
     */
    fun withCheckedAlerts(
        alerts: WeatherAlerts,
        coordinate: GeoCoordinate,
        checkedAtEpochMillis: Long = agedFromEpochMillis
    ): WeatherSnapshot = copy(
        alerts = alerts,
        alertOrigin = WeatherAlertOrigin(
            coordinate = coordinate,
            checkedAtEpochMillis = checkedAtEpochMillis
        )
    )

    /**
     * Resolves warnings for this reading fetched at [coordinate]: a fresh answer here keeps its own
     * check origin, whereas an unchecked reading ([alerts] `null`) keeps still-standing warnings
     * from [previous] only when [previous]'s warning check still covers [coordinate]. Carried
     * warnings retain their original [WeatherAlertOrigin] (location and check time); an earlier
     * all-clear or "not watched" is never repeated as if checked again.
     */
    fun keepingStandingAlertsOf(
        previous: StoredWeatherReading?,
        coordinate: GeoCoordinate,
        asOfEpochMillis: Long
    ): WeatherSnapshot {
        val origin = previous?.effectiveAlertOrigin?.takeIf { it.covers(coordinate) }
        val known = origin?.let { previous.snapshot.standingAlertsAt(asOfEpochMillis) as? WeatherAlerts.Active }
        return when {
            alerts != null && alertOrigin != null -> this
            alerts != null -> copy(
                alertOrigin = WeatherAlertOrigin(
                    coordinate = coordinate,
                    checkedAtEpochMillis = agedFromEpochMillis
                )
            )
            origin != null && known != null -> copy(alerts = known, alertOrigin = origin)
            else -> withoutAlerts()
        }
    }

    companion object {
        private const val MILLIS_PER_SECOND = 1_000L
        private const val PROVIDER_TIME_SLACK_MILLIS = 20L * 60L * 1_000L
    }
}
