package app.openhikes.widget

import app.openhikes.core.model.SharedWeatherReading
import app.openhikes.core.model.TemperatureUnit
import app.openhikes.core.ui.format.FormattedTrailWidgetMetric
import app.openhikes.core.ui.format.TrailWidgetFormatter
import app.openhikes.widget.TrailStatsTextMeasure.Weight
import kotlin.math.max

/** The recording's mark at the head of the top line, and what stands between it and the temperature. */
internal const val HEADER_INDICATOR_DP = 12
internal const val HEADER_GAP_DP = 5

/** The temperature's text size. A chip is set as the bottom line's is ([TrailWidgetFoot.TRAILING_SP]). */
internal const val HEADER_TEMPERATURE_SP = 12

/**
 * The chips the top line draws of [metrics]: the first ones that stand whole beside [weather]'s
 * temperature and over the foot.
 *
 * In a small widget, or with the text set large, a chip more would be cut to its first digit and
 * push the bottom line off the widget. TalkBack hears every chip, drawn or not.
 */
internal fun TrailWidgetFoot.headerChips(
    metrics: List<FormattedTrailWidgetMetric>,
    weather: SharedWeatherReading?,
    unit: TemperatureUnit,
    hasIndicator: Boolean = false,
    measure: TrailStatsTextMeasure = PaintTextMeasure
): List<FormattedTrailWidgetMetric> {
    val chipHeightDp = max(
        TrailWidgetFoot.GLYPH_DP.toFloat(),
        TrailWidgetFoot.TRAILING_SP * textScale * TrailWidgetFoot.LINE_HEIGHT_FACTOR
    )
    val indicatorDp = if (hasIndicator) HEADER_INDICATOR_DP + HEADER_GAP_DP else 0
    val temperatureDp = weather?.let { reading ->
        val text = TrailWidgetFormatter.temperatureNarrow(reading, unit)
        measure.widthDp(text, HEADER_TEMPERATURE_SP * textScale, Weight.MEDIUM)
    } ?: 0f
    val roomDp = contentWidthDp - indicatorDp - temperatureDp - TrailWidgetFoot.LINE_GAP_DP
    return metrics.take((headHeightDp / chipHeightDp).toInt().coerceAtLeast(0)).takeWhile { metric ->
        val textDp = measure.widthDp(metric.value, TrailWidgetFoot.TRAILING_SP * textScale, Weight.MEDIUM)
        TrailWidgetFoot.GLYPH_DP + TrailWidgetFoot.GLYPH_GAP_DP + textDp <= roomDp
    }
}
