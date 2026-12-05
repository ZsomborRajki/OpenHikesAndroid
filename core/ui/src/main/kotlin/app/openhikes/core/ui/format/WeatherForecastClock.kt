package app.openhikes.core.ui.format

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.util.Locale

/**
 * Formats forecast hours, daylight clock times, and weekday labels in the forecast's local
 * [ZoneId] while keeping the reader's [Locale] and 12/24-hour conventions.
 */
data class WeatherForecastClock(
    val forecastZoneId: ZoneId? = null,
    val locale: Locale = Locale.getDefault(),
    val readerZoneId: ZoneId = ZoneId.systemDefault()
) {
    val zoneId: ZoneId
        get() = forecastZoneId ?: readerZoneId

    fun formatHour(epochMillis: Long): String {
        val zoned = Instant.ofEpochMilli(epochMillis).atZone(zoneId)
        val skeleton = if (uses24HourClock(locale)) "H" else "h a"
        return DateTimeFormatter.ofPattern(skeleton, locale).format(zoned)
    }

    fun formatTime(epochMillis: Long): String = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)
        .withLocale(locale)
        .withZone(zoneId)
        .format(Instant.ofEpochMilli(epochMillis))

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

        private fun uses24HourClock(locale: Locale): Boolean {
            val sample = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)
                .withLocale(locale)
                .format(Instant.EPOCH.atZone(ZoneId.of("UTC")).withHour(SAMPLE_AFTERNOON_HOUR))
            return sample.contains("15")
        }

        private const val SAMPLE_AFTERNOON_HOUR = 15
    }
}
