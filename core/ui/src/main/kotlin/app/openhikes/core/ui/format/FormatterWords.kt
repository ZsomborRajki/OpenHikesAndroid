package app.openhikes.core.ui.format

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import app.openhikes.core.model.TrailWalkDirection
import app.openhikes.core.model.TrailWidgetMetricKind
import app.openhikes.core.model.WeatherUvCategory
import app.openhikes.core.ui.R

/** The sixteen compass points in the reader's language, for wind and for coordinates. */
interface CompassWords {
    /** One of the sixteen compass points, north first and clockwise: `0` is `N`, `15` is `NNW`. */
    fun compassPoint(index: Int): String
}

/**
 * The units [StorageSizeFormatter] writes a size in: `B`, `KB`, `MB`, `GB` in English, `Mo` in
 * French, `МБ` in Russian. Each takes the figure already in the reader's digits.
 */
interface StorageSizeWords {
    fun bytes(figure: String): String

    fun kilobytes(figure: String): String

    fun megabytes(figure: String): String

    fun gigabytes(figure: String): String
}

/**
 * What TalkBack reads for a photo pin on the map and for a photo in a strip, as whole sentences
 * so each language orders the date and the count its own way.
 */
interface PhotoPinWords {
    /** “Photo taken {date}”. */
    fun photoTaken(timestamp: String): String

    /** “{count} photos taken here, first on {date}”, in the plural [count] takes. */
    fun photosTakenHere(count: Int, timestamp: String): String

    /** “First of {count} photos taken here”. */
    fun firstOfPhotosTakenHere(count: Int): String

    /** “Open photo taken {date}”. */
    fun openPhotoTaken(timestamp: String): String

    /** “Open photo taken {date}, first of {count} taken here”. */
    fun openFirstOfPhotosTaken(count: Int, timestamp: String): String

    /** “{label}, no photo in the file”: a photo that keeps only its place. */
    fun placeOnly(label: String): String

    /** “Photo {n} of {total}, pinned to the trail” or “…, not pinned to the trail”. */
    fun stripTile(number: Int, total: Int, isPinned: Boolean): String

    /** Reader's 12/24-hour clock preference when known from an Android `Context`, or `null` for locale default. */
    fun is24HourClock(): Boolean? = null
}

/**
 * The words [WeatherReadingFormatter] puts around its figures. ICU has no compass points, UV
 * categories or wind sentences, so they come from string resources, through this seam so the
 * formatter stays testable without Android.
 */
interface WeatherWords : CompassWords {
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
@Suppress("TooManyFunctions") // One phrase per slot of both trail widgets, each whole for its language.
interface TrailWidgetWords {
    fun metricLabel(kind: TrailWidgetMetricKind): String

    /** “{label} {value}”: `Ascent 480 meters`. */
    fun metricSpoken(label: String, value: String): String

    /**
     * How much of a walk is behind the hiker: `50% hiked`, `Paused · 50% hiked · 6.2 km left`.
     * [remaining] is `null` until a fix places the hiker on the trail.
     */
    fun walkProgress(percent: String, isPaused: Boolean, remaining: String?): String

    fun walkDirection(direction: TrailWalkDirection): String

    /** A trail followed without a walk: `40% · 6.2 km left`. */
    fun trailProgress(percent: String, remaining: String): String

    /** `Recording Hike`, or `Recording Paused` while no fixes are captured. */
    fun recordingTitle(isCapturingFixes: Boolean): String

    /** `120 pts`, with the plural [count] takes; [formattedCount] is [count] in the reader's digits. */
    fun pointCount(count: Int, formattedCount: String): String

    /** The Trail Stats widget's heading for a walk: “{time or distance} left”. */
    fun statsLeft(figure: String): String

    /** “arrive about {clock time}”: when a walk under way reaches its end. */
    fun statsArrival(time: String): String

    /** “{elevation} still to climb” between where a walk is and its end. */
    fun statsAscentLeft(elevation: String): String

    /** “{elevation} climbed” so far by a recording. */
    fun statsClimbed(elevation: String): String

    /** “Lowest {low} · top {high}”: the two heights a trail runs between. */
    fun statsHeights(low: String, high: String): String

    /** “{now} now · top {high}”: the height the hiker is at, and the trail's highest. */
    fun statsHeightsNow(now: String, high: String): String

    /** “{length} long”. */
    fun statsLength(length: String): String

    /** `Finished`: a walk that reached its end. */
    fun statsFinished(): String

    /** `Paused`: a walk on hold. */
    fun statsPaused(): String

    /** `Hike Recording`: what a paused recording's heading says is paused, so the title need not. */
    fun statsRecording(): String

    /** “{n} percent hiked” of a walk, or “{n} percent complete” of a trail followed without one. */
    fun statsPercent(wholePercent: String, isWalking: Boolean): String

    /** “Started {clock time}”: when a recording's clock began. */
    fun statsStarted(time: String): String

    /** Two figures on one line with a dot between them. */
    fun statsJoined(first: String, second: String): String
}

/**
 * The words of this file's interfaces read from this module's string resources, in the language
 * [context] is in at the moment a phrase is made. Built cheaply and read only when a phrase is: the
 * widget renders it, a card composes, or a screen's photo pins change.
 */
@Suppress("TooManyFunctions") // One resource reader for every formatter seam the app hands out.
class ResourceFormatterWords(private val context: Context) :
    WeatherWords,
    TrailWidgetWords,
    StorageSizeWords,
    PhotoPinWords {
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
            TrailWidgetMetricKind.ASCENT_LEFT -> R.string.trail_widget_metric_ascent_left
            TrailWidgetMetricKind.AVERAGE_SPEED -> R.string.trail_widget_metric_average_speed
            TrailWidgetMetricKind.CURRENT_ELEVATION -> R.string.trail_widget_metric_elevation
            TrailWidgetMetricKind.DESCENT -> R.string.trail_widget_metric_descent
            TrailWidgetMetricKind.DISTANCE -> R.string.trail_widget_metric_hiked
            TrailWidgetMetricKind.ELAPSED -> R.string.trail_widget_metric_elapsed
            TrailWidgetMetricKind.HIGH_POINT -> R.string.trail_widget_metric_high_point
            TrailWidgetMetricKind.LENGTH -> R.string.trail_widget_metric_length
            TrailWidgetMetricKind.LOW_POINT -> R.string.trail_widget_metric_low_point
            TrailWidgetMetricKind.POINTS -> R.string.trail_widget_metric_points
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

    override fun walkDirection(direction: TrailWalkDirection): String = context.getString(
        when (direction) {
            TrailWalkDirection.TOWARDS_START -> R.string.trail_widget_toward_start
            TrailWalkDirection.TOWARDS_END -> R.string.trail_widget_toward_end
        }
    )

    override fun recordingTitle(isCapturingFixes: Boolean): String = context.getString(
        if (isCapturingFixes) R.string.trail_widget_recording else R.string.trail_widget_recording_paused
    )

    override fun pointCount(count: Int, formattedCount: String): String =
        context.resources.getQuantityString(R.plurals.trail_widget_point_count, count, formattedCount)

    override fun statsLeft(figure: String): String = context.getString(R.string.trail_stats_left, figure)

    override fun statsArrival(time: String): String = context.getString(R.string.trail_stats_arrival, time)

    override fun statsAscentLeft(elevation: String): String =
        context.getString(R.string.trail_stats_ascent_left, elevation)

    override fun statsClimbed(elevation: String): String = context.getString(R.string.trail_stats_climbed, elevation)

    override fun statsHeights(low: String, high: String): String =
        context.getString(R.string.trail_stats_heights, low, high)

    override fun statsHeightsNow(now: String, high: String): String =
        context.getString(R.string.trail_stats_heights_now, now, high)

    override fun statsLength(length: String): String = context.getString(R.string.trail_stats_length, length)

    override fun statsFinished(): String = context.getString(R.string.trail_stats_finished)

    override fun statsPaused(): String = context.getString(R.string.trail_stats_paused)

    override fun statsRecording(): String = context.getString(R.string.trail_stats_recording)

    override fun statsPercent(wholePercent: String, isWalking: Boolean): String = context.getString(
        if (isWalking) R.string.trail_stats_percent_hiked else R.string.trail_stats_percent_complete,
        wholePercent
    )

    override fun statsStarted(time: String): String = context.getString(R.string.trail_stats_started, time)

    override fun statsJoined(first: String, second: String): String =
        context.getString(R.string.trail_stats_joined, first, second)

    override fun bytes(figure: String): String = context.getString(R.string.storage_size_bytes, figure)

    override fun kilobytes(figure: String): String = context.getString(R.string.storage_size_kilobytes, figure)

    override fun megabytes(figure: String): String = context.getString(R.string.storage_size_megabytes, figure)

    override fun gigabytes(figure: String): String = context.getString(R.string.storage_size_gigabytes, figure)

    override fun photoTaken(timestamp: String): String = context.getString(R.string.photo_pin_taken, timestamp)

    override fun photosTakenHere(count: Int, timestamp: String): String =
        context.resources.getQuantityString(R.plurals.photo_pin_taken_here, count, count, timestamp)

    override fun firstOfPhotosTakenHere(count: Int): String =
        context.resources.getQuantityString(R.plurals.photo_pin_first_of_taken_here, count, count)

    override fun openPhotoTaken(timestamp: String): String = context.getString(R.string.photo_pin_open_taken, timestamp)

    override fun openFirstOfPhotosTaken(count: Int, timestamp: String): String =
        context.resources.getQuantityString(R.plurals.photo_pin_open_first_of_taken_here, count, timestamp, count)

    override fun placeOnly(label: String): String = context.getString(R.string.photo_pin_place_only, label)

    override fun stripTile(number: Int, total: Int, isPinned: Boolean): String = context.getString(
        if (isPinned) R.string.photo_strip_tile_pinned else R.string.photo_strip_tile_not_pinned,
        number,
        total
    )

    override fun is24HourClock(): Boolean = context.is24HourClock()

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
