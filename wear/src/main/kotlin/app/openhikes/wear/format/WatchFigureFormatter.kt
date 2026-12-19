package app.openhikes.wear.format

import android.content.res.Configuration
import android.content.res.Resources
import android.icu.number.LocalizedNumberFormatter
import android.icu.number.NumberFormatter
import android.icu.number.NumberFormatter.UnitWidth
import android.icu.number.Precision
import android.icu.text.ListFormatter
import android.icu.util.MeasureUnit
import android.text.format.DateFormat
import androidx.annotation.StringRes
import app.openhikes.core.model.ClockPattern
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.JunctionCue
import app.openhikes.core.model.JunctionManeuver
import app.openhikes.core.model.MapNameLanguage
import app.openhikes.core.model.WatchCommandRefusal
import app.openhikes.core.model.WatchJunctionAhead
import app.openhikes.core.model.WatchPhoneRecording
import app.openhikes.wear.R
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.NumberFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.max

/**
 * The locale these resources draw their words in, which the figures among them must follow: the
 * app's own language when the hiker chose one for it, as the system puts it first in every
 * configuration of the app, the activity's and the tile service's alike.
 */
val Resources.figureLocale: Locale
    get() = configuration.figureLocale

/**
 * The first of the configuration's locales, or the process's default when the list is empty (a
 * bare `Configuration()` has none), which is where the resources then take their words from.
 */
val Configuration.figureLocale: Locale
    get() = if (locales.isEmpty) Locale.getDefault() else locales[0]

/**
 * The locale a spoken figure takes its unit's name from, so that the name is in the language of
 * the words around it: the configuration's first locale, which is the one the resources took their
 * words from (from a list of several, Android puts first the one it chose by the languages the APK
 * carries, which are the ones the watch ships), when it is in a language the watch's strings are
 * translated into ([MapNameLanguage.APP_LANGUAGES]), and otherwise English in its region, as the
 * words then are, and as the phone's spoken figures do. A Japanese watch reads the app in English,
 * and says `5.2 kilometers`, not `5.2 キロメートル`; one set to Japanese, then German, reads both
 * in German.
 */
val Configuration.spokenLocale: Locale
    get() {
        val first = figureLocale
        return first.takeIf { it.language in MapNameLanguage.APP_LANGUAGES }
            ?: runCatching { Locale.Builder().setLanguage(ENGLISH).setRegion(first.country).build() }
                .getOrDefault(Locale.ENGLISH)
    }

private const val ENGLISH = "en"

/**
 * Locale-aware words and figures for the watch, in the unit the hiker chose on the phone. Follows
 * the phone's own rounding: meters below a kilometer, feet below a tenth of a mile, one decimal
 * above.
 *
 * Every figure follows the locale of the configuration it is drawn for (the [figureLocale] of the
 * screen's or the tile's resources), never the JVM's default: the words come from that
 * configuration, and a figure formatted any other way sits in a sentence of another language
 * (`5.2 km` in French).
 *
 * A figure TalkBack reads ([spokenDistance], [spokenMinutes]) is the same figure in the words the
 * phone's widgets speak it in: ICU's full unit names, with the plural the number takes, joined as
 * the language joins two units (`1 hour 5 minutes`, `1 Stunde, 5 Minuten`), never a resource's
 * abbreviation, which a screen reader spells out or misreads.
 */
@Suppress("TooManyFunctions") // One formatter for every figure the watch shows.
object WatchFigureFormatter {
    private const val METERS_PER_KILOMETER = 1000.0
    private const val METERS_PER_MILE = 1609.344
    private const val FEET_PER_METER = 3.280839895
    private const val SHORT_DISTANCE_FEET_THRESHOLD = 528.0
    private const val SECONDS_PER_MINUTE = 60
    private const val SECONDS_PER_HOUR = 3600

    fun distance(
        resources: Resources,
        meters: Double,
        unit: DistanceUnit,
        locale: Locale = resources.figureLocale
    ): String {
        val (value, length) = length(meters, unit)
        return resources.getString(length.symbol, number(value, length.decimals, locale))
    }

    /**
     * [distance] as TalkBack reads it: the same figure, the very value [distance] draws, with its
     * unit's full name in the language of the resources' words (`5.4 kilometers`, `750 meters`,
     * `3.2 miles`).
     */
    fun spokenDistance(resources: Resources, meters: Double, unit: DistanceUnit): String {
        val (value, length) = length(meters, unit)
        return spoken(resources.configuration.spokenLocale)
            .unit(length.unit)
            .precision(if (length.decimals == 0) Precision.integer() else Precision.fixedFraction(length.decimals))
            .format(value)
            .toString()
    }

    /**
     * [meters] in the unit [distance] shows them in, rounded once, here, to the decimals it shows:
     * the drawn and the spoken figure both print this value as it is, so neither number engine
     * rounds it (`java.text` and ICU round a half-way value apart off a device: 1,050 m was drawn
     * `1.1 km` and spoken `1.0 kilometers`). Half-way values go to the even neighbor of their
     * shortest decimal, as a device's own engines round them (`1.05` is `1.0`, `1.15` is `1.2`).
     */
    private fun length(meters: Double, unit: DistanceUnit): Pair<BigDecimal, Length> {
        val safeMeters = max(0.0, meters)
        val (value, length) = when (unit) {
            DistanceUnit.METRIC -> if (safeMeters >= METERS_PER_KILOMETER) {
                safeMeters / METERS_PER_KILOMETER to Length.KILOMETERS
            } else {
                safeMeters to Length.METERS
            }
            DistanceUnit.IMPERIAL -> {
                val feet = safeMeters * FEET_PER_METER
                if (feet < SHORT_DISTANCE_FEET_THRESHOLD) {
                    feet to Length.FEET
                } else {
                    safeMeters / METERS_PER_MILE to Length.MILES
                }
            }
        }
        return rounded(value, length.decimals) to length
    }

    /** [value] at [decimals] places, from its shortest decimal, half-way to the even neighbor. */
    private fun rounded(value: Double, decimals: Int): BigDecimal =
        BigDecimal.valueOf(value).setScale(decimals, RoundingMode.HALF_EVEN)

    private enum class Length(@StringRes val symbol: Int, val unit: MeasureUnit, val decimals: Int) {
        METERS(R.string.distance_meters, MeasureUnit.METER, 0),
        KILOMETERS(R.string.distance_kilometers, MeasureUnit.KILOMETER, 1),
        FEET(R.string.distance_feet, MeasureUnit.FOOT, 0),
        MILES(R.string.distance_miles, MeasureUnit.MILE, 1)
    }

    /** ICU's numbers in [locale], each with its unit's full name. */
    private fun spoken(locale: Locale): LocalizedNumberFormatter =
        NumberFormatter.withLocale(locale).unitWidth(UnitWidth.FULL_NAME)

    /** A stopwatch reading: `12:03`, or `1:02:03` past the hour. */
    fun clock(elapsedSeconds: Double, locale: Locale): String {
        val total = max(0.0, elapsedSeconds).toLong()
        val hours = total / SECONDS_PER_HOUR
        val minutes = (total % SECONDS_PER_HOUR) / SECONDS_PER_MINUTE
        val seconds = total % SECONDS_PER_MINUTE
        return if (hours > 0) {
            String.format(locale, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(locale, "%d:%02d", minutes, seconds)
        }
    }

    /**
     * When something happened: its time of day in [zone], with its date as well when that was not
     * the day [nowEpochMillis] falls on.
     */
    fun timeOfDay(
        epochMillis: Long,
        nowEpochMillis: Long,
        zone: ZoneId,
        locale: Locale,
        is24Hour: Boolean? = null
    ): String {
        val at = Instant.ofEpochMilli(epochMillis).atZone(zone)
        val today = Instant.ofEpochMilli(nowEpochMillis).atZone(zone).toLocalDate()
        val hourSkeleton = when (is24Hour) {
            true -> "Hm"
            false -> "hm"
            null -> "jm"
        }
        val skeleton = if (at.toLocalDate() == today) hourSkeleton else "yyMMdd$hourSkeleton"
        val pattern = ClockPattern.keepDayPeriodTogether(DateFormat.getBestDateTimePattern(locale, skeleton))
        return DateTimeFormatter.ofPattern(pattern, locale).format(at)
    }

    /** A reading that stays true for a minute, for surfaces that cannot tick every second. */
    fun minutes(resources: Resources, elapsedSeconds: Double): String {
        val (hours, minutes) = hoursAndMinutes(elapsedSeconds)
        return if (hours > 0) {
            resources.getString(R.string.elapsed_hours_minutes, hours.toInt(), minutes.toInt())
        } else {
            resources.getString(R.string.elapsed_minutes, minutes.toInt())
        }
    }

    /**
     * [minutes] as TalkBack reads it: the same whole minutes, spelled out as the phone's widgets
     * speak a walk's time (`1 hour 5 minutes`, `1 hour`, `12 minutes`).
     */
    fun spokenMinutes(resources: Resources, elapsedSeconds: Double): String {
        val locale = resources.configuration.spokenLocale
        val (hours, minutes) = hoursAndMinutes(elapsedSeconds)
        val counted = spoken(locale).precision(Precision.integer())
        val hoursText = counted.unit(MeasureUnit.HOUR).format(hours).toString()
        val minutesText = counted.unit(MeasureUnit.MINUTE).format(minutes).toString()
        return when {
            hours > 0 && minutes > 0 ->
                ListFormatter.getInstance(locale, ListFormatter.Type.UNITS, ListFormatter.Width.NARROW)
                    .format(hoursText, minutesText)
            hours > 0 -> hoursText
            else -> minutesText
        }
    }

    /** The whole hours in [elapsedSeconds], and the whole minutes after them: never a minute not yet over. */
    private fun hoursAndMinutes(elapsedSeconds: Double): Pair<Long, Long> {
        val total = max(0.0, elapsedSeconds).toLong()
        return total / SECONDS_PER_HOUR to (total % SECONDS_PER_HOUR) / SECONDS_PER_MINUTE
    }

    /** The trail under the hiker, hedged when newer fixes have overtaken the match. */
    fun trailLine(resources: Resources, recording: WatchPhoneRecording): String? = recording.trailName?.let { name ->
        if (recording.isTrailNameStale) resources.getString(R.string.trail_last_on, name) else name
    }

    fun refusal(resources: Resources, refusal: WatchCommandRefusal): String = resources.getString(
        when (refusal) {
            WatchCommandRefusal.NO_ACTIVE_RECORDING -> R.string.refusal_no_active_recording
            WatchCommandRefusal.BUSY_FINISHING -> R.string.refusal_busy_finishing
            WatchCommandRefusal.FINISH_ON_PHONE -> R.string.refusal_finish_on_phone
            WatchCommandRefusal.KEPT_UNSAVED -> R.string.refusal_kept_unsaved
            WatchCommandRefusal.PHONE_UNREACHABLE -> R.string.refusal_phone_unreachable
            WatchCommandRefusal.RECORDING_CHANGED -> R.string.refusal_recording_changed
            WatchCommandRefusal.STALE_BUTTON -> R.string.refusal_stale_button
        }
    )

    /**
     * A junction warning in the phone's own words: the distance rounded as the phone speaks it, or
     * the turn alone at the junction.
     */
    fun junctionCue(
        resources: Resources,
        cue: JunctionCue,
        unit: DistanceUnit,
        locale: Locale = resources.figureLocale
    ): String {
        val maneuver = cue.maneuver
        val ahead = cue.roundedAheadValue(unit) ?: return resources.getString(cueAt(maneuver))
        val distance = when (unit) {
            DistanceUnit.METRIC -> resources.getString(R.string.distance_meters, number(rounded(ahead, 0), 0, locale))
            DistanceUnit.IMPERIAL -> resources.getString(R.string.distance_feet, number(rounded(ahead, 0), 0, locale))
        }
        return resources.getString(cueIn(maneuver), distance)
    }

    /** The next turn ahead and how far, for the follow screen. */
    fun junctionAhead(
        resources: Resources,
        ahead: WatchJunctionAhead,
        unit: DistanceUnit,
        locale: Locale = resources.figureLocale
    ): String = resources.getString(cueIn(ahead.maneuver), distance(resources, ahead.metersAhead, unit, locale))

    fun percent(fraction: Double, locale: Locale): String =
        NumberFormat.getPercentInstance(locale).format(fraction.coerceIn(0.0, 1.0))

    private fun cueAt(maneuver: JunctionManeuver): Int = when (maneuver) {
        JunctionManeuver.KEEP_LEFT -> R.string.junction_cue_keep_left_at_fork
        JunctionManeuver.KEEP_RIGHT -> R.string.junction_cue_keep_right_at_fork
        JunctionManeuver.TURN_LEFT -> R.string.junction_cue_turn_left_at_junction
        JunctionManeuver.TURN_RIGHT -> R.string.junction_cue_turn_right_at_junction
        JunctionManeuver.SHARP_LEFT -> R.string.junction_cue_turn_sharp_left_at_junction
        JunctionManeuver.SHARP_RIGHT -> R.string.junction_cue_turn_sharp_right_at_junction
        JunctionManeuver.STRAIGHT -> R.string.junction_cue_go_straight_at_junction
    }

    private fun cueIn(maneuver: JunctionManeuver): Int = when (maneuver) {
        JunctionManeuver.KEEP_LEFT -> R.string.junction_cue_keep_left_at_fork_in
        JunctionManeuver.KEEP_RIGHT -> R.string.junction_cue_keep_right_at_fork_in
        JunctionManeuver.TURN_LEFT -> R.string.junction_cue_turn_left_at_junction_in
        JunctionManeuver.TURN_RIGHT -> R.string.junction_cue_turn_right_at_junction_in
        JunctionManeuver.SHARP_LEFT -> R.string.junction_cue_turn_sharp_left_at_junction_in
        JunctionManeuver.SHARP_RIGHT -> R.string.junction_cue_turn_sharp_right_at_junction_in
        JunctionManeuver.STRAIGHT -> R.string.junction_cue_go_straight_at_junction_in
    }

    /** [value], already [rounded] to [decimals] places, as [locale] writes it. */
    private fun number(value: BigDecimal, decimals: Int, locale: Locale): String =
        NumberFormat.getNumberInstance(locale).apply {
            minimumFractionDigits = decimals
            maximumFractionDigits = decimals
        }.format(value)
}
