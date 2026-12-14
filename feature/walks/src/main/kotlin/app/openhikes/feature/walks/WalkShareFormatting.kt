package app.openhikes.feature.walks

import android.content.Context
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.WalkShareFigures
import app.openhikes.core.model.WalkShareLayout
import app.openhikes.core.model.WalkSharePoint
import app.openhikes.core.model.WalkShareRegion
import app.openhikes.core.model.WalkShareSize
import app.openhikes.core.model.WalkShareStat
import app.openhikes.core.model.region
import app.openhikes.core.ui.format.HikeMetricsFormatter
import java.time.ZoneId
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Presentation resources and locale-aware formatting for walk share card figures and accessibility
 * announcements.
 */
object WalkShareFormatting {
    private const val PERCENT_SCALE = 100.0

    @StringRes
    fun captionRes(stat: WalkShareStat): Int = when (stat) {
        WalkShareStat.DISTANCE -> R.string.walk_share_stat_distance
        WalkShareStat.ASCENT -> R.string.walk_share_stat_ascent
        WalkShareStat.TIME -> R.string.walk_share_stat_time
        WalkShareStat.SPEED -> R.string.walk_share_stat_speed_short
        WalkShareStat.DESCENT -> R.string.walk_share_stat_descent
        WalkShareStat.COMPLETION -> R.string.walk_share_stat_completion
        WalkShareStat.DATE -> R.string.walk_share_stat_date
    }

    @StringRes
    fun fullNameRes(stat: WalkShareStat): Int = when (stat) {
        WalkShareStat.SPEED -> R.string.walk_share_stat_speed_full
        else -> captionRes(stat)
    }

    @DrawableRes
    fun iconRes(stat: WalkShareStat): Int = when (stat) {
        WalkShareStat.DISTANCE -> OpenHikesIcons.Route
        WalkShareStat.ASCENT -> OpenHikesIcons.TrendingUp
        WalkShareStat.TIME -> OpenHikesIcons.History
        WalkShareStat.SPEED -> OpenHikesIcons.Speed
        WalkShareStat.DESCENT -> OpenHikesIcons.TrendingDown
        WalkShareStat.COMPLETION -> OpenHikesIcons.Flag
        WalkShareStat.DATE -> OpenHikesIcons.CalendarToday
    }

    @StringRes
    fun regionRes(region: WalkShareRegion): Int = when (region) {
        WalkShareRegion.TOP_LEFT -> R.string.walk_share_region_top_left
        WalkShareRegion.TOP -> R.string.walk_share_region_top
        WalkShareRegion.TOP_RIGHT -> R.string.walk_share_region_top_right
        WalkShareRegion.LEFT -> R.string.walk_share_region_left
        WalkShareRegion.CENTER -> R.string.walk_share_region_center
        WalkShareRegion.RIGHT -> R.string.walk_share_region_right
        WalkShareRegion.BOTTOM_LEFT -> R.string.walk_share_region_bottom_left
        WalkShareRegion.BOTTOM -> R.string.walk_share_region_bottom
        WalkShareRegion.BOTTOM_RIGHT -> R.string.walk_share_region_bottom_right
    }

    /**
     * Formats [stat] for [figures], returning `null` when there is no valid value to print so the
     * card omits unavailable figures instead of rendering dashes.
     */
    fun formatValue(
        figures: WalkShareFigures,
        stat: WalkShareStat,
        unit: DistanceUnit,
        locale: Locale = Locale.getDefault(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): String? = when (stat) {
        WalkShareStat.DISTANCE -> HikeMetricsFormatter.formatDistance(figures.walkedMeters, unit, locale)
        WalkShareStat.ASCENT -> figures.ascentMeters?.let { HikeMetricsFormatter.formatElevation(it, unit, locale) }
        WalkShareStat.DESCENT -> figures.descentMeters?.let { HikeMetricsFormatter.formatElevation(it, unit, locale) }
        WalkShareStat.TIME ->
            figures.activeSeconds
                .takeIf { it > 0.0 }
                ?.let { HikeMetricsFormatter.formatDuration(it) }
        WalkShareStat.SPEED -> figures.averageMetersPerSecond?.let {
            HikeMetricsFormatter.formatSpeed(it, unit, locale)
        }
        WalkShareStat.COMPLETION -> HikeMetricsFormatter.formatPercent(figures.completion, locale)
        WalkShareStat.DATE -> HikeMetricsFormatter.formatDate(figures.startedAtEpochMillis, locale, zoneId)
    }

    fun printedRows(
        figures: WalkShareFigures,
        shown: List<WalkShareStat>,
        unit: DistanceUnit,
        locale: Locale = Locale.getDefault(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): List<Pair<WalkShareStat, String>> = shown.mapNotNull { stat ->
        formatValue(figures, stat, unit, locale, zoneId)?.let { stat to it }
    }

    /**
     * TalkBack summary of the stats box reading each printed figure in order by its full name
     * (e.g. "Average Speed") and omitting any unavailable figures.
     */
    fun spokenSummary(
        figures: WalkShareFigures,
        shown: List<WalkShareStat>,
        unit: DistanceUnit,
        fullNameFor: (WalkShareStat) -> String,
        locale: Locale = Locale.getDefault(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): String = printedRows(figures, shown, unit, locale, zoneId)
        .joinToString(separator = ", ") { (stat, value) -> "${fullNameFor(stat)} $value" }

    fun captionMap(context: Context): Map<WalkShareStat, String> =
        WalkShareStat.menuOrder.associateWith { stat -> context.getString(captionRes(stat)) }

    fun spokenPlacement(
        centerFraction: WalkSharePoint,
        scale: Double,
        canvas: WalkShareSize,
        context: Context
    ): String {
        val center = WalkSharePoint(x = centerFraction.x * canvas.width, y = centerFraction.y * canvas.height)
        val region = WalkShareLayout.region(center = center, canvas = canvas)
        val regionLabel = context.getString(regionRes(region))
        val percent = (scale * PERCENT_SCALE).roundToInt()
        return context.getString(R.string.walk_share_spoken_placement, regionLabel, percent)
    }
}
