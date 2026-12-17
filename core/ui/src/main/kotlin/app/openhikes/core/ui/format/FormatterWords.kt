package app.openhikes.core.ui.format

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import app.openhikes.core.model.TrailWidgetMetricKind
import app.openhikes.core.model.WeatherUvCategory
import app.openhikes.core.ui.R

/**
 * The words [WeatherReadingFormatter] puts around its figures. ICU has no compass points, UV
 * categories or wind sentences, so they come from string resources, through this seam so the
 * formatter stays testable without Android.
 */
interface WeatherWords {
    /** One of the sixteen compass points, north first and clockwise: `0` is `N`, `15` is `NNW`. */
    fun compassPoint(index: Int): String

    fun uvCategory(category: WeatherUvCategory): String

    /** “{index} {category}”: `3 Moderate`. */
    fun uvIndex(number: String, category: String): String

    /** “{speed} {compass point}”: `14 km/h NW`. */
    fun windFrom(speed: String, direction: String): String

    /** “{wind}, gusting {gust}”. */
    fun windGusting(wind: String, gust: String): String

    /** “Gusts {gust}”: a gust with no steady wind reported. */
    fun gustsOnly(gust: String): String
}

/**
 * The words [TrailWidgetFormatter] puts around its figures on the home screen widget and in what
 * TalkBack reads from it. Whole phrases, so each language orders them its own way.
 */
interface TrailWidgetWords {
    fun metricLabel(kind: TrailWidgetMetricKind): String

    /** “{label} {value}”: `Ascent 480 meters`. */
    fun metricSpoken(label: String, value: String): String

    /**
     * How much of a walk is behind the hiker: `50% hiked`, `Paused · 50% hiked · 6.2 km left`.
     * [remaining] is `null` until a fix places the hiker on the trail.
     */
    fun walkProgress(percent: String, isPaused: Boolean, remaining: String?): String

    /** A trail followed without a walk: `40% · 6.2 km left`. */
    fun trailProgress(percent: String, remaining: String): String

    /** `Recording Hike`, or `Recording Paused` while no fixes are captured. */
    fun recordingTitle(isCapturingFixes: Boolean): String

    /** `120 pts`, with the plural [count] takes; [formattedCount] is [count] in the reader's digits. */
    fun pointCount(count: Int, formattedCount: String): String
}

/**
 * [WeatherWords] and [TrailWidgetWords] read from this module's string resources, in the language
 * [context] is in at the moment a phrase is made. Built cheaply and read only when a phrase is: the
 * widget renders it, or a card composes.
 */
class ResourceFormatterWords(private val context: Context) :
    WeatherWords,
    TrailWidgetWords {
    override fun compassPoint(index: Int): String = context.getString(COMPASS_POINTS[index])

    override fun uvCategory(category: WeatherUvCategory): String = context.getString(
        when (category) {
            WeatherUvCategory.LOW -> R.string.weather_uv_low
            WeatherUvCategory.MODERATE -> R.string.weather_uv_moderate
            WeatherUvCategory.HIGH -> R.string.weather_uv_high
            WeatherUvCategory.VERY_HIGH -> R.string.weather_uv_very_high
            WeatherUvCategory.EXTREME -> R.string.weather_uv_extreme
        }
    )

    override fun uvIndex(number: String, category: String): String =
        context.getString(R.string.weather_uv_index_value, number, category)

    override fun windFrom(speed: String, direction: String): String =
        context.getString(R.string.weather_wind_speed_direction, speed, direction)

    override fun windGusting(wind: String, gust: String): String =
        context.getString(R.string.weather_wind_gusting, wind, gust)

    override fun gustsOnly(gust: String): String = context.getString(R.string.weather_wind_gusts_only, gust)

    override fun metricLabel(kind: TrailWidgetMetricKind): String = context.getString(
        when (kind) {
            TrailWidgetMetricKind.ASCENT -> R.string.trail_widget_metric_ascent
            TrailWidgetMetricKind.AVERAGE_SPEED -> R.string.trail_widget_metric_average_speed
            TrailWidgetMetricKind.CURRENT_ELEVATION -> R.string.trail_widget_metric_elevation
            TrailWidgetMetricKind.DISTANCE -> R.string.trail_widget_metric_hiked
            TrailWidgetMetricKind.LENGTH -> R.string.trail_widget_metric_length
        }
    )

    override fun metricSpoken(label: String, value: String): String =
        context.getString(R.string.trail_widget_metric_spoken, label, value)

    override fun walkProgress(percent: String, isPaused: Boolean, remaining: String?): String = when {
        isPaused && remaining != null -> context.getString(R.string.trail_widget_walk_paused_left, percent, remaining)
        isPaused -> context.getString(R.string.trail_widget_walk_paused, percent)
        remaining != null -> context.getString(R.string.trail_widget_walk_left, percent, remaining)
        else -> context.getString(R.string.trail_widget_walk, percent)
    }

    override fun trailProgress(percent: String, remaining: String): String =
        context.getString(R.string.trail_widget_trail_left, percent, remaining)

    override fun recordingTitle(isCapturingFixes: Boolean): String = context.getString(
        if (isCapturingFixes) R.string.trail_widget_recording else R.string.trail_widget_recording_paused
    )

    override fun pointCount(count: Int, formattedCount: String): String =
        context.resources.getQuantityString(R.plurals.trail_widget_point_count, count, formattedCount)

    private companion object {
        val COMPASS_POINTS = intArrayOf(
            R.string.compass_n,
            R.string.compass_nne,
            R.string.compass_ne,
            R.string.compass_ene,
            R.string.compass_e,
            R.string.compass_ese,
            R.string.compass_se,
            R.string.compass_sse,
            R.string.compass_s,
            R.string.compass_ssw,
            R.string.compass_sw,
            R.string.compass_wsw,
            R.string.compass_w,
            R.string.compass_wnw,
            R.string.compass_nw,
            R.string.compass_nnw
        )
    }
}

/**
 * [ResourceFormatterWords] for the composition, made again when the app's language changes so the
 * next phrase is in the new one.
 */
@Composable
fun rememberFormatterWords(): ResourceFormatterWords {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    return remember(context, configuration) { ResourceFormatterWords(context) }
}
