package app.openhikes.wear.format

import android.content.res.Configuration
import android.content.res.Resources
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.JunctionCue
import app.openhikes.core.model.JunctionManeuver
import app.openhikes.core.model.WatchCommandRefusal
import app.openhikes.core.model.WatchJunctionAhead
import app.openhikes.core.model.WatchPhoneRecording
import app.openhikes.wear.R
import java.text.NumberFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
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
 * Locale-aware words and figures for the watch, in the unit the hiker chose on the phone. Follows
 * the phone's own rounding: meters below a kilometer, feet below a tenth of a mile, one decimal
 * above.
 *
 * Every figure follows the locale of the configuration it is drawn for (the [figureLocale] of the
 * screen's or the tile's resources), never the JVM's default: the words come from that
 * configuration, and a figure formatted any other way sits in a sentence of another language
 * (`5.2 km` in French).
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
        val safeMeters = max(0.0, meters)
        return when (unit) {
            DistanceUnit.METRIC -> if (safeMeters >= METERS_PER_KILOMETER) {
                resources.getString(R.string.distance_kilometers, number(safeMeters / METERS_PER_KILOMETER, 1, locale))
            } else {
                resources.getString(R.string.distance_meters, number(safeMeters, 0, locale))
            }
            DistanceUnit.IMPERIAL -> {
                val feet = safeMeters * FEET_PER_METER
                if (feet < SHORT_DISTANCE_FEET_THRESHOLD) {
                    resources.getString(R.string.distance_feet, number(feet, 0, locale))
                } else {
                    resources.getString(R.string.distance_miles, number(safeMeters / METERS_PER_MILE, 1, locale))
                }
            }
        }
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
    fun timeOfDay(epochMillis: Long, nowEpochMillis: Long, zone: ZoneId, locale: Locale): String {
        val at = Instant.ofEpochMilli(epochMillis).atZone(zone)
        val today = Instant.ofEpochMilli(nowEpochMillis).atZone(zone).toLocalDate()
        val formatter = if (at.toLocalDate() == today) {
            DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)
        } else {
            DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT)
        }
        return formatter.withLocale(locale).format(at)
    }

    /** A reading that stays true for a minute, for surfaces that cannot tick every second. */
    fun minutes(resources: Resources, elapsedSeconds: Double): String {
        val total = max(0.0, elapsedSeconds).toLong()
        val hours = (total / SECONDS_PER_HOUR).toInt()
        val minutes = ((total % SECONDS_PER_HOUR) / SECONDS_PER_MINUTE).toInt()
        return if (hours > 0) {
            resources.getString(R.string.elapsed_hours_minutes, hours, minutes)
        } else {
            resources.getString(R.string.elapsed_minutes, minutes)
        }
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

    private fun number(value: Double, decimals: Int, locale: Locale): String =
        NumberFormat.getNumberInstance(locale).apply {
            minimumFractionDigits = decimals
            maximumFractionDigits = decimals
        }.format(value)
}
