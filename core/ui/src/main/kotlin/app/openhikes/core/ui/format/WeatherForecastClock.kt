package app.openhikes.core.ui.format

import java.time.Instant
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale

/**
 * Formats forecast hours, daylight clock times, and weekday labels in the forecast's local
 * [ZoneId] while keeping the reader's [Locale] and 12/24-hour preference.
 */
data class WeatherForecastClock(
    val forecastZoneId: ZoneId? = null,
    val locale: Locale = Locale.getDefault(),
    val readerZoneId: ZoneId = ZoneId.systemDefault(),
    val is24Hour: Boolean? = null
) {
    val zoneId: ZoneId
        get() = forecastZoneId ?: readerZoneId

    fun formatHour(epochMillis: Long): String =
        ClockFormat.formatHour(epochMillis, locale = locale, zoneId = zoneId, is24Hour = is24Hour)

    fun formatTime(epochMillis: Long): String =
        ClockFormat.formatTimeOfDay(epochMillis, locale = locale, zoneId = zoneId, is24Hour = is24Hour)

    fun formatWeekday(epochMillis: Long, isToday: Boolean, todayLabel: String = "Today"): String {
        if (isToday) return todayLabel
        val zoned = Instant.ofEpochMilli(epochMillis).atZone(zoneId)
        return zoned.dayOfWeek.getDisplayName(TextStyle.SHORT, locale)
    }

    fun formatSpokenWeekday(epochMillis: Long, isToday: Boolean, todayLabel: String = "Today"): String {
        if (isToday) return todayLabel
        val zoned = Instant.ofEpochMilli(epochMillis).atZone(zoneId)
        return zoned.dayOfWeek.getDisplayName(TextStyle.FULL, locale)
    }

    companion object {
        fun resolveZoneId(id: String?, fallback: ZoneId = ZoneId.systemDefault()): ZoneId {
            if (id.isNullOrBlank()) return fallback
            return runCatching { ZoneId.of(id) }.getOrDefault(fallback)
        }
    }
}
