package app.openhikes.feature.walks

import android.content.Context
import android.content.res.Resources
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.WalkShareFigures
import app.openhikes.core.model.WalkShareLayout
import app.openhikes.core.model.WalkSharePoint
import app.openhikes.core.model.WalkShareRegion
import app.openhikes.core.model.WalkShareSize
import app.openhikes.core.model.WalkShareStat
import app.openhikes.core.model.drawnCenter
import app.openhikes.core.model.region
import app.openhikes.core.ui.format.HikeMetricsFormatter
import app.openhikes.core.ui.format.uppercaseForLabel
import java.time.ZoneId
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Presentation resources and locale-aware formatting for walk share card figures and accessibility
 * descriptions.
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
        locale: Locale = Locale.getDefault()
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
    }

    /** The day the walk began, as the card prints it under the trail's name. */
    fun dateText(
        figures: WalkShareFigures,
        locale: Locale = Locale.getDefault(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ) = HikeMetricsFormatter.formatDate(figures.startedAtEpochMillis, locale, zoneId)

    fun printedRows(
        figures: WalkShareFigures,
        shown: List<WalkShareStat>,
        unit: DistanceUnit,
        locale: Locale = Locale.getDefault()
    ): List<Pair<WalkShareStat, String>> = shown.mapNotNull { stat ->
        formatValue(figures, stat, unit, locale)?.let { stat to it }
    }

    /**
     * TalkBack summary of the stats box: the date when the box prints it, then each printed figure
     * in order by its full name (e.g. "Average Speed"), omitting any unavailable figures.
     */
    fun spokenSummary(
        figures: WalkShareFigures,
        shown: List<WalkShareStat>,
        showsDate: Boolean,
        unit: DistanceUnit,
        fullNameFor: (WalkShareStat) -> String,
        locale: Locale = Locale.getDefault(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): String {
        val lead = if (showsDate) listOf(dateText(figures, locale, zoneId)) else emptyList()
        val rows = printedRows(figures, shown, unit, locale).map { (stat, value) -> "${fullNameFor(stat)} $value" }
        return (lead + rows).joinToString(separator = ", ")
    }

    /** What the figures box of [layout] says about [figures], in [locale] and [unit]. */
    internal fun statsContent(
        figures: WalkShareFigures,
        layout: WalkShareLayout,
        unit: DistanceUnit,
        captionFor: (WalkShareStat) -> String,
        fullNameFor: (WalkShareStat) -> String,
        locale: Locale = Locale.getDefault(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): WalkShareStatsContent = WalkShareStatsContent(
        title = figures.title,
        date = if (layout.showsDate) dateText(figures, locale, zoneId) else null,
        figures = printedRows(figures, layout.shownStats, unit, locale).map { (stat, value) ->
            WalkShareFigureCell(caption = captionFor(stat).uppercaseForLabel(locale), value = value)
        },
        spoken = spokenSummary(figures, layout.shownStats, layout.showsDate, unit, fullNameFor, locale, zoneId)
    )

    fun captionMap(context: Context): Map<WalkShareStat, String> =
        WalkShareStat.menuOrder.associateWith { stat -> context.getString(captionRes(stat)) }

    internal fun spokenPlacement(
        centerFraction: WalkSharePoint,
        boxSize: WalkShareSize,
        scale: Double,
        canvas: WalkShareSize,
        resources: Resources
    ): String {
        val center = WalkShareLayout.drawnCenter(centerFraction, boxSize, canvas)
        val region = WalkShareLayout.region(center = center, canvas = canvas)
        val regionLabel = resources.getString(regionRes(region))
        val percent = (scale * PERCENT_SCALE).roundToInt()
        return resources.getString(R.string.walk_share_spoken_placement, regionLabel, percent)
    }
}

/** Uses the committed box's fitted dimensions, with the same pixel rounding as its layout. */
@Composable
internal fun rememberWalkSharePlacement(
    centerFraction: WalkSharePoint,
    drawing: WalkShareBoxDrawing,
    canvas: WalkShareSize
): String {
    val resources = LocalResources.current
    val configuration = LocalConfiguration.current
    val density = LocalDensity.current
    return remember(centerFraction, drawing, canvas, resources, configuration, density) {
        val unitDp = WalkShareLayout.unit(canvas).toFloat()
        val boxSize = with(density) {
            WalkShareSize(
                width = (drawing.size.width * unitDp).dp.roundToPx().toDp().value.toDouble(),
                height = (drawing.size.height * unitDp).dp.roundToPx().toDp().value.toDouble()
            )
        }
        WalkShareFormatting.spokenPlacement(centerFraction, boxSize, drawing.metric.toDouble(), canvas, resources)
    }
}
