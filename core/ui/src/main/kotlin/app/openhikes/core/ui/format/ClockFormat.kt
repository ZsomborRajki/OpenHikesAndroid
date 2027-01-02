package app.openhikes.core.ui.format

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.format.DateFormat
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleStartEffect
import app.openhikes.core.model.WordsLocale
import java.time.Instant
import java.time.ZoneId
import java.time.chrono.IsoChronology
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.format.DecimalStyle
import java.time.format.FormatStyle
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Whether this Android [Context] currently formats clock times on a 24-hour clock, honoring
 * Android's *Use 24-hour format* system setting before falling back to the locale's default.
 */
fun Context.is24HourClock(): Boolean = DateFormat.is24HourFormat(this)

/**
 * Observes [Context.is24HourClock] for Compose screens and refreshes when the screen returns to
 * the foreground or when the system clock format or locale changes, without requiring a process
 * restart.
 */
@Composable
fun rememberIs24HourClock(): Boolean {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val is24Hour = remember(context, configuration) {
        mutableStateOf(context.is24HourClock())
    }
    // Keyed to the state it writes, so a configuration change never leaves callbacks on a stale one.
    LifecycleStartEffect(context, is24Hour) {
        val refresh = { is24Hour.value = context.is24HourClock() }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                refresh()
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_LOCALE_CHANGED)
        }
        context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                refresh()
            }
        }
        runCatching {
            context.contentResolver.registerContentObserver(
                Settings.System.getUriFor(Settings.System.TIME_12_24),
                false,
                observer
            )
        }
        refresh()
        onStopOrDispose {
            context.unregisterReceiver(receiver)
            runCatching { context.contentResolver.unregisterContentObserver(observer) }
        }
    }
    return is24Hour.value
}

/**
 * Reports [rememberIs24HourClock] to [onChange] on first composition and whenever it changes, for
 * ViewModels that build clock-time labels outside composition (map pin announcements).
 */
@Composable
fun ClockPreferenceEffect(onChange: (Boolean) -> Unit) {
    val is24Hour = rememberIs24HourClock()
    val latestOnChange by rememberUpdatedState(onChange)
    LaunchedEffect(is24Hour) { latestOnChange(is24Hour) }
}

/**
 * Formats actual clock times using locale-aware patterns from [DateFormat.getBestDateTimePattern]
 * and an explicit 12/24-hour preference when resolved at the Android boundary.
 *
 * When [is24Hour] is `null`, the ICU `j` skeleton selects the locale's own default clock without
 * ever formatting a sample time and inspecting its digits.
 */
object ClockFormat {
    private const val MAX_CACHED_PATTERNS = 64
    private const val SKELETON_HOUR_24 = "H"
    private const val SKELETON_HOUR_12 = "h"
    private const val SKELETON_HOUR_LOCALE = "j"
    private const val SKELETON_TIME_24 = "Hm"
    private const val SKELETON_TIME_12 = "hm"
    private const val SKELETON_TIME_LOCALE = "jm"
    private const val SKELETON_DATE_TIME_24 = "yMMMdHm"
    private const val SKELETON_DATE_TIME_12 = "yMMMdhm"
    private const val SKELETON_DATE_TIME_LOCALE = "yMMMdjm"

    private data class PatternKey(val locale: Locale, val words: Locale, val skeleton: String)

    private val formatters = ConcurrentHashMap<PatternKey, DateTimeFormatter>()

    fun formatHour(
        epochMillis: Long,
        locale: Locale = Locale.getDefault(),
        zoneId: ZoneId = ZoneId.systemDefault(),
        is24Hour: Boolean? = null
    ): String {
        val skeleton = when (is24Hour) {
            true -> SKELETON_HOUR_24
            false -> SKELETON_HOUR_12
            null -> SKELETON_HOUR_LOCALE
        }
        return format(epochMillis, locale, zoneId, skeleton)
    }

    fun formatTimeOfDay(
        epochMillis: Long,
        locale: Locale = Locale.getDefault(),
        zoneId: ZoneId = ZoneId.systemDefault(),
        is24Hour: Boolean? = null
    ): String {
        val skeleton = when (is24Hour) {
            true -> SKELETON_TIME_24
            false -> SKELETON_TIME_12
            null -> SKELETON_TIME_LOCALE
        }
        return format(epochMillis, locale, zoneId, skeleton)
    }

    fun formatDateTime(
        epochMillis: Long,
        locale: Locale = Locale.getDefault(),
        zoneId: ZoneId = ZoneId.systemDefault(),
        is24Hour: Boolean? = null
    ): String {
        val skeleton = when (is24Hour) {
            true -> SKELETON_DATE_TIME_24
            false -> SKELETON_DATE_TIME_12
            null -> SKELETON_DATE_TIME_LOCALE
        }
        return format(epochMillis, locale, zoneId, skeleton)
    }

    private fun format(epochMillis: Long, locale: Locale, zoneId: ZoneId, skeleton: String): String {
        val words = WordsLocale.of(locale)
        val key = PatternKey(locale, words, skeleton)
        val formatter = formatters[key] ?: run {
            if (formatters.size >= MAX_CACHED_PATTERNS) formatters.clear()
            formatters.computeIfAbsent(key) { buildFormatter(locale, words, skeleton) }
        }
        return formatter.withZone(zoneId).format(Instant.ofEpochMilli(epochMillis))
    }

    private fun buildFormatter(locale: Locale, words: Locale, skeleton: String): DateTimeFormatter {
        val pattern = try {
            // A pattern holds words of its own: Finnish `klo` before the time, Korean `년` after the year.
            DateFormat.getBestDateTimePattern(words, skeleton)
        } catch (_: RuntimeException) {
            // Plain JVM unit tests run against stubbed android.jar without Robolectric.
            null
        }
        val formatter = if (pattern != null) {
            DateTimeFormatter.ofPattern(pattern, words)
        } else {
            jvmFallbackFormatter(words, skeleton)
        }
        return formatter.withDecimalStyle(DecimalStyle.of(locale))
    }

    private fun jvmFallbackFormatter(locale: Locale, skeleton: String): DateTimeFormatter = when (skeleton) {
        SKELETON_HOUR_24 -> DateTimeFormatter.ofPattern("HH", locale)
        SKELETON_HOUR_12 -> DateTimeFormatter.ofPattern("h a", locale)
        SKELETON_HOUR_LOCALE -> {
            val localizedTime = DateTimeFormatterBuilder.getLocalizedDateTimePattern(
                null,
                FormatStyle.SHORT,
                IsoChronology.INSTANCE,
                locale
            )
            val hourPattern = if (localizedTime.contains('H') || localizedTime.contains('k')) "HH" else "h a"
            DateTimeFormatter.ofPattern(hourPattern, locale)
        }
        SKELETON_TIME_24 -> DateTimeFormatter.ofPattern("HH:mm", locale)
        SKELETON_TIME_12 -> DateTimeFormatter.ofPattern("h:mm a", locale)
        SKELETON_TIME_LOCALE -> DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale)
        SKELETON_DATE_TIME_24 -> {
            val datePattern = DateTimeFormatterBuilder.getLocalizedDateTimePattern(
                FormatStyle.MEDIUM,
                null,
                IsoChronology.INSTANCE,
                locale
            )
            DateTimeFormatter.ofPattern("$datePattern, HH:mm", locale)
        }
        SKELETON_DATE_TIME_12 -> {
            val datePattern = DateTimeFormatterBuilder.getLocalizedDateTimePattern(
                FormatStyle.MEDIUM,
                null,
                IsoChronology.INSTANCE,
                locale
            )
            DateTimeFormatter.ofPattern("$datePattern, h:mm a", locale)
        }
        else -> DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).withLocale(locale)
    }
}
