package app.openhikes.wear.format

import android.content.res.Configuration
import android.content.res.Resources
import android.icu.number.LocalizedNumberFormatter
import android.icu.number.NumberFormatter
import android.icu.number.NumberFormatter.UnitWidth
import android.icu.number.Precision
import android.icu.text.DecimalFormatSymbols
import android.icu.text.ListFormatter
import android.icu.util.MeasureUnit
import android.text.format.DateFormat
import app.openhikes.core.model.ClockPattern
import app.openhikes.core.model.DistanceFigure
import app.openhikes.core.model.DistanceFigure.Length
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.JunctionCue
import app.openhikes.core.model.JunctionManeuver
import app.openhikes.core.model.WatchCommandRefusal
import app.openhikes.core.model.WatchJunctionAhead
import app.openhikes.core.model.WatchPhoneRecording
import app.openhikes.core.model.WordsLocale
import app.openhikes.wear.R
import java.text.NumberFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DecimalStyle
import java.util.Locale
import kotlin.math.max

/**
 * The locale these resources draw their figures in. Android puts the shipped language it chose
 * first in the app's configuration. With no match, the hiker's first locale still supplies figures.
 */
val Resources.figureLocale: Locale
    get() = configuration.figureLocale

/**
 * The first of the configuration's locales, or the process's default when the list is empty.
 */
val Configuration.figureLocale: Locale
    get() = if (locales.isEmpty) Locale.getDefault() else locales[0]

/**
 * Words follow the watch's resources, falling back to English in the configured region.
 */
private val Locale.wordsLocale: Locale
    get() = WordsLocale.of(this)

/**
 * Locale-aware words and figures for the watch, in the unit the hiker chose on the phone. Follows
 * the phone's own units and rounding through [DistanceFigure].
 *
 * Every figure follows the [figureLocale] of the screen's or tile's resources, including when
 * the words around it fall back to English.
 *
 * A figure TalkBack reads ([spokenDistance], [spokenClimb], [spokenSpeed], [spokenMinutes]) is the
 * same figure in the words the phone's widgets speak it in: ICU's full unit names, with the plural
 * the number takes, joined as the language joins two units (`1 hour 5 minutes`,
 * `1 Stunde, 5 Minuten`), never a resource's abbreviation, which a screen reader spells out or
 * misreads.
 */
@Suppress("TooManyFunctions") // One formatter for every figure the watch shows.
object WatchFigureFormatter {
    private const val SECONDS_PER_MINUTE = 60
    private const val SECONDS_PER_HOUR = 3600
    private const val FEET_PER_METER = 3.280839895
    private const val MPS_TO_KMH = 3.6
    private const val MPS_TO_MPH = 2.23693629
    private const val COMPACT_LENGTH = 7

    fun distance(
        resources: Resources,
        meters: Double,
        unit: DistanceUnit,
        locale: Locale = resources.figureLocale
    ): String {
        val (value, length, decimals) = DistanceFigure.from(meters, unit)
        return resources.getString(symbol(length), number(value, decimals, locale))
    }

    /**
     * [distance] in the seven characters a round slot of a watch face has room for. Nearly always the
     * same text; a longer one (`54,3 χλμ`) loses its decimal, then all but its digits and unit.
     */
    fun compactDistance(resources: Resources, meters: Double, unit: DistanceUnit): String {
        val full = distance(resources, meters, unit)
        if (full.length <= COMPACT_LENGTH) return full
        val (value, length) = DistanceFigure.from(meters, unit)
        val whole = resources.getString(symbol(length), number(value, 0, resources.figureLocale))
        return if (whole.length <= COMPACT_LENGTH) whole else whole.filter(Char::isLetterOrDigit)
    }

    private fun symbol(length: Length): Int = when (length) {
        Length.METERS -> R.string.distance_meters
        Length.KILOMETERS -> R.string.distance_kilometers
        Length.FEET -> R.string.distance_feet
        Length.MILES -> R.string.distance_miles
    }

    /**
     * [distance] as TalkBack reads it: the same figure, the very value [distance] draws, with its
     * unit's full name in the language of the resources' words (`5.4 kilometers`, `750 meters`,
     * `3.2 miles`).
     */
    fun spokenDistance(resources: Resources, meters: Double, unit: DistanceUnit): String {
        val (value, length, decimals) = DistanceFigure.from(meters, unit)
        val measure = when (length) {
            Length.METERS -> MeasureUnit.METER
            Length.KILOMETERS -> MeasureUnit.KILOMETER
            Length.FEET -> MeasureUnit.FOOT
            Length.MILES -> MeasureUnit.MILE
        }
        return measurement(resources, value, decimals, measure, UnitWidth.FULL_NAME)
    }

    /** A climb as the phone draws it, in whole meters or feet however far up: `1,240 m`, `4,068 ft`. */
    fun climb(resources: Resources, meters: Double, unit: DistanceUnit): String {
        val symbol = when (unit) {
            DistanceUnit.METRIC -> R.string.distance_meters
            DistanceUnit.IMPERIAL -> R.string.distance_feet
        }
        return resources.getString(symbol, number(climbValue(meters, unit), 0, resources.figureLocale))
    }

    /** [climb] as TalkBack reads it: `1,240 meters`. */
    fun spokenClimb(resources: Resources, meters: Double, unit: DistanceUnit): String {
        val measure = when (unit) {
            DistanceUnit.METRIC -> MeasureUnit.METER
            DistanceUnit.IMPERIAL -> MeasureUnit.FOOT
        }
        return measurement(resources, climbValue(meters, unit), 0, measure, UnitWidth.FULL_NAME)
    }

    private fun climbValue(meters: Double, unit: DistanceUnit): Double = when (unit) {
        DistanceUnit.METRIC -> meters
        DistanceUnit.IMPERIAL -> meters * FEET_PER_METER
    }

    /** A speed as the phone draws it, to one decimal: `5.0 km/h`, `3.1 mph`. The unit stays on the figure's line. */
    fun speed(resources: Resources, metersPerSecond: Double, unit: DistanceUnit): String =
        speed(resources, metersPerSecond, unit, UnitWidth.SHORT).replace(' ', '\u00A0')

    /** [speed] as TalkBack reads it: `5.0 kilometers per hour`. */
    fun spokenSpeed(resources: Resources, metersPerSecond: Double, unit: DistanceUnit): String =
        speed(resources, metersPerSecond, unit, UnitWidth.FULL_NAME)

    private fun speed(resources: Resources, metersPerSecond: Double, unit: DistanceUnit, width: UnitWidth): String =
        when (unit) {
            DistanceUnit.METRIC ->
                measurement(resources, metersPerSecond * MPS_TO_KMH, 1, MeasureUnit.KILOMETER_PER_HOUR, width)
            DistanceUnit.IMPERIAL ->
                measurement(resources, metersPerSecond * MPS_TO_MPH, 1, MeasureUnit.MILE_PER_HOUR, width)
        }

    /** ICU's [value] with its unit in the language of the resources' words, and its figure in [figureLocale]. */
    private fun measurement(
        resources: Resources,
        value: Double,
        decimals: Int,
        measure: MeasureUnit,
        width: UnitWidth
    ): String {
        val locale = resources.figureLocale
        val words = locale.wordsLocale
        val wordsFormatter = NumberFormatter.withLocale(words).precision(Precision.fixedFraction(decimals))
        val measurement = wordsFormatter.unit(measure).unitWidth(width).format(value).toString()
        if (words == locale) return measurement
        val wordsFigure = wordsFormatter.format(value).toString()
        return measurement.replaceFirst(wordsFigure, number(value, decimals, locale))
    }

    /** ICU's numbers in [locale], with the unit's full name in the language of the app's words. */
    private fun spoken(locale: Locale): LocalizedNumberFormatter {
        val words = locale.wordsLocale
        val formatter = NumberFormatter.withLocale(words).unitWidth(UnitWidth.FULL_NAME)
        return if (locale == words) formatter else formatter.symbols(DecimalFormatSymbols.getInstance(locale))
    }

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
        // A pattern holds words of its own, such as Finnish `klo` before the time.
        val words = locale.wordsLocale
        // English has no date order for many regions and writes the American 06/07/26 there, so a
        // watch in a language the app lacks gets the month's name instead of a date to misread.
        val dateSkeleton = if (words == locale) "yyMMdd" else "yMMMd"
        val skeleton = if (at.toLocalDate() == today) hourSkeleton else "$dateSkeleton$hourSkeleton"
        val pattern = ClockPattern.keepDayPeriodTogether(DateFormat.getBestDateTimePattern(words, skeleton))
        return DateTimeFormatter.ofPattern(pattern, words)
            .withDecimalStyle(DecimalStyle.of(locale))
            .format(at)
    }

    /** A reading that stays true for a minute, for surfaces that cannot tick every second. */
    fun minutes(resources: Resources, elapsedSeconds: Double): String {
        val (hours, minutes) = hoursAndMinutes(elapsedSeconds)
        val locale = resources.figureLocale
        return if (hours > 0) {
            String.format(locale, resources.getString(R.string.elapsed_hours_minutes), hours, minutes)
        } else {
            String.format(locale, resources.getString(R.string.elapsed_minutes), minutes)
        }
    }

    /**
     * [minutes] as TalkBack reads it: the same whole minutes, spelled out as the phone's widgets
     * speak a walk's time (`1 hour 5 minutes`, `1 hour`, `12 minutes`).
     */
    fun spokenMinutes(resources: Resources, elapsedSeconds: Double): String {
        val locale = resources.figureLocale
        val (hours, minutes) = hoursAndMinutes(elapsedSeconds)
        val counted = spoken(locale).precision(Precision.integer())
        val hoursText = counted.unit(MeasureUnit.HOUR).format(hours).toString()
        val minutesText = counted.unit(MeasureUnit.MINUTE).format(minutes).toString()
        return when {
            hours > 0 && minutes > 0 ->
                ListFormatter.getInstance(locale.wordsLocale, ListFormatter.Type.UNITS, ListFormatter.Width.NARROW)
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
            DistanceUnit.METRIC -> resources.getString(R.string.distance_meters, number(ahead, 0, locale))
            DistanceUnit.IMPERIAL -> resources.getString(R.string.distance_feet, number(ahead, 0, locale))
        }
        return resources.getString(cueIn(maneuver), distance)
    }

    /** [junctionCue] as TalkBack reads it: the same sentence and figure, `Turn left at the junction in 90 feet`. */
    fun spokenJunctionCue(resources: Resources, cue: JunctionCue, unit: DistanceUnit): String {
        val ahead = cue.roundedAheadValue(unit) ?: return resources.getString(cueAt(cue.maneuver))
        val measure = when (unit) {
            DistanceUnit.METRIC -> MeasureUnit.METER
            DistanceUnit.IMPERIAL -> MeasureUnit.FOOT
        }
        val distance = measurement(resources, ahead, 0, measure, UnitWidth.FULL_NAME)
        return resources.getString(cueIn(cue.maneuver), distance)
    }

    /** The next turn ahead and how far, for the follow screen. */
    fun junctionAhead(
        resources: Resources,
        ahead: WatchJunctionAhead,
        unit: DistanceUnit,
        locale: Locale = resources.figureLocale
    ): String = resources.getString(cueIn(ahead.maneuver), distance(resources, ahead.metersAhead, unit, locale))

    /** [junctionAhead] as TalkBack reads it. */
    fun spokenJunctionAhead(resources: Resources, ahead: WatchJunctionAhead, unit: DistanceUnit): String =
        resources.getString(cueIn(ahead.maneuver), spokenDistance(resources, ahead.metersAhead, unit))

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

    /** ICU rounds both widths of a figure half-way to the even neighbor. */
    private fun number(value: Double, decimals: Int, locale: Locale): String =
        NumberFormatter.withLocale(locale).precision(Precision.fixedFraction(decimals)).format(value).toString()
}
