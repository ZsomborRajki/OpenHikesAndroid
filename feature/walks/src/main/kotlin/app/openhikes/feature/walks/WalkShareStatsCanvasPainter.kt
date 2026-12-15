package app.openhikes.feature.walks

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import app.openhikes.core.model.WalkShareBoxStyle
import app.openhikes.core.model.WalkShareLayout
import app.openhikes.core.model.WalkSharePoint
import app.openhikes.core.model.WalkShareRect
import app.openhikes.core.model.WalkShareSize
import app.openhikes.core.model.WalkShareStat
import app.openhikes.core.model.WalkShareWidget
import app.openhikes.core.model.clampedCenter
import app.openhikes.core.model.fitFactor
import app.openhikes.core.ui.format.uppercaseForLabel
import kotlin.math.max

/**
 * Measures and paints the walk share stats box onto an Android [Canvas] using the exact metrics
 * and clamping rules shared with [WalkShareStatsBox].
 */
internal object WalkShareStatsCanvasPainter {
    private const val HALF_FACTOR = 2f
    private const val STATS_COLUMNS = 2
    private const val MAX_FIT_REFINEMENT_PASSES = 3

    /**
     * The stats box measured and placed on a card of [exportSize]: where it is drawn ([StatsWidgetLayout.bounds],
     * which the scrim under bare figures is laid from) and everything needed to paint it there.
     */
    fun layoutStatsWidget(input: WalkShareRenderInput, exportSize: WalkShareSize, unit: Float): StatsWidgetLayout {
        val placement = input.layout.placement(WalkShareWidget.STATS)
        val style = input.layout.statsStyle
        val applyShadow = style == WalkShareBoxStyle.BARE
        val rows = WalkShareFormatting.printedRows(
            figures = input.figures,
            shown = input.layout.shownStats,
            unit = input.distanceUnit,
            locale = input.locale,
            zoneId = input.zoneId
        )
        val fitted = fitStatsBox(
            input = input,
            rows = rows,
            style = style,
            requestedMetric = unit * placement.scale.toFloat(),
            exportSize = exportSize,
            applyShadow = applyShadow
        )
        val center = WalkShareLayout.clampedCenter(
            proposed = WalkSharePoint(
                x = placement.center.x * exportSize.width,
                y = placement.center.y * exportSize.height
            ),
            boxSize = fitted.boxSize,
            canvas = exportSize
        )
        return StatsWidgetLayout(
            bounds = WalkShareRect.centered(center, fitted.boxSize),
            style = style,
            fitted = fitted
        )
    }

    fun drawStatsWidget(canvas: Canvas, layout: StatsWidgetLayout) {
        val bounds = layout.bounds
        val fitted = layout.fitted
        val left = bounds.minX.toFloat()
        val top = bounds.minY.toFloat()
        if (layout.style == WalkShareBoxStyle.CARD) {
            drawBacking(canvas, RectF(left, top, bounds.maxX.toFloat(), bounds.maxY.toFloat()), fitted.metric)
        }
        paintStats(
            canvas = canvas,
            measured = fitted.measured,
            paints = fitted.paints,
            startX = left + fitted.padding,
            startY = top + fitted.padding,
            metric = fitted.metric
        )
    }

    class StatsWidgetLayout internal constructor(
        val bounds: WalkShareRect,
        internal val style: WalkShareBoxStyle,
        internal val fitted: FittedStatsBox
    )

    private fun fitStatsBox(
        input: WalkShareRenderInput,
        rows: List<Pair<WalkShareStat, String>>,
        style: WalkShareBoxStyle,
        requestedMetric: Float,
        exportSize: WalkShareSize,
        applyShadow: Boolean
    ): FittedStatsBox {
        var current = measureFittedCandidate(input, rows, style, requestedMetric, applyShadow)
        repeat(MAX_FIT_REFINEMENT_PASSES) {
            val fit = WalkShareLayout.fitFactor(current.boxSize, exportSize)
            if (fit >= 1.0) return current
            current = measureFittedCandidate(input, rows, style, current.metric * fit.toFloat(), applyShadow)
        }
        return current
    }

    private fun measureFittedCandidate(
        input: WalkShareRenderInput,
        rows: List<Pair<WalkShareStat, String>>,
        style: WalkShareBoxStyle,
        metric: Float,
        applyShadow: Boolean
    ): FittedStatsBox {
        val padding = if (style == WalkShareBoxStyle.CARD) {
            WalkShareCardMetrics.CARD_PADDING * metric
        } else {
            WalkShareCardMetrics.BARE_PADDING * metric
        }
        val paints = buildPaints(metric, applyShadow)
        val measured = measureStats(input, rows, paints, metric)
        val boxSize = WalkShareSize(
            width = (measured.contentWidth + padding * HALF_FACTOR).toDouble(),
            height = (measured.contentHeight + padding * HALF_FACTOR).toDouble()
        )
        return FittedStatsBox(
            metric = metric,
            padding = padding,
            paints = paints,
            measured = measured,
            boxSize = boxSize
        )
    }

    private fun buildPaints(metric: Float, applyShadow: Boolean): StatsPaints {
        val titlePaint = createTextPaint(
            textSize = WalkShareCardMetrics.STATS_TITLE_SIZE * metric,
            colorArgb = Color.WHITE,
            metric = metric,
            applyShadow = applyShadow
        )
        val labelPaint = createTextPaint(
            textSize = WalkShareCardMetrics.STATS_LABEL_SIZE * metric,
            colorArgb = withAlpha(Color.WHITE, WalkShareCardMetrics.STATS_LABEL_OPACITY),
            metric = metric,
            applyShadow = applyShadow
        ).apply {
            letterSpacing = WalkShareCardMetrics.STATS_LABEL_TRACKING / WalkShareCardMetrics.STATS_LABEL_SIZE
        }
        val valuePaint = createTextPaint(
            textSize = WalkShareCardMetrics.STATS_VALUE_SIZE * metric,
            colorArgb = Color.WHITE,
            metric = metric,
            applyShadow = applyShadow
        ).apply {
            fontFeatureSettings = "tnum"
        }
        return StatsPaints(title = titlePaint, label = labelPaint, value = valuePaint)
    }

    private fun measureStats(
        input: WalkShareRenderInput,
        rows: List<Pair<WalkShareStat, String>>,
        paints: StatsPaints,
        metric: Float
    ): MeasuredStatsBox {
        val maxTitleWidth = WalkShareCardMetrics.STATS_TITLE_MAX_WIDTH * metric
        val titleText = TextUtils.ellipsize(input.figures.title, paints.title, maxTitleWidth, TextUtils.TruncateAt.END)
            .toString()
        val titleWidth = paints.title.measureText(titleText)
        val titleHeight = paints.title.fontMetrics.let { it.descent - it.ascent }
        val labelHeight = paints.label.fontMetrics.let { it.descent - it.ascent }
        val valueHeight = paints.value.fontMetrics.let { it.descent - it.ascent }
        val cellHeight = labelHeight + WalkShareCardMetrics.STATS_LABEL_SPACING * metric + valueHeight

        val columnWidths = FloatArray(STATS_COLUMNS)
        val cells = rows.chunked(STATS_COLUMNS).map { pair ->
            pair.mapIndexed { colIndex, (stat, value) ->
                val caption = (input.statCaptions[stat] ?: stat.rawValue).uppercaseForLabel(input.locale)
                val cellWidth = max(paints.label.measureText(caption), paints.value.measureText(value))
                columnWidths[colIndex] = max(columnWidths[colIndex], cellWidth)
                MeasuredStatCell(caption = caption, value = value)
            }
        }
        val gridWidth = if (columnWidths[1] > 0f) {
            columnWidths[0] + WalkShareCardMetrics.STATS_COLUMN_SPACING * metric + columnWidths[1]
        } else {
            columnWidths[0]
        }
        val gridHeight = if (cells.isEmpty()) {
            0f
        } else {
            cells.size * cellHeight + (cells.size - 1) * WalkShareCardMetrics.STATS_ROW_SPACING * metric
        }
        val contentHeight = if (cells.isEmpty()) {
            titleHeight
        } else {
            titleHeight + WalkShareCardMetrics.STATS_SECTION_SPACING * metric + gridHeight
        }
        return MeasuredStatsBox(
            titleText = titleText,
            cells = cells,
            columnWidths = columnWidths,
            titleHeight = titleHeight,
            labelHeight = labelHeight,
            cellHeight = cellHeight,
            contentWidth = max(titleWidth, gridWidth),
            contentHeight = contentHeight
        )
    }

    private fun paintStats(
        canvas: Canvas,
        measured: MeasuredStatsBox,
        paints: StatsPaints,
        startX: Float,
        startY: Float,
        metric: Float
    ) {
        canvas.drawText(measured.titleText, startX, startY - paints.title.fontMetrics.ascent, paints.title)
        var rowTop = startY + measured.titleHeight + WalkShareCardMetrics.STATS_SECTION_SPACING * metric
        val colGap = WalkShareCardMetrics.STATS_COLUMN_SPACING * metric
        val labelGap = WalkShareCardMetrics.STATS_LABEL_SPACING * metric
        val rowGap = WalkShareCardMetrics.STATS_ROW_SPACING * metric
        for (row in measured.cells) {
            var colX = startX
            for (index in row.indices) {
                val cell = row[index]
                canvas.drawText(cell.caption, colX, rowTop - paints.label.fontMetrics.ascent, paints.label)
                val valueBaseline = rowTop + measured.labelHeight + labelGap - paints.value.fontMetrics.ascent
                canvas.drawText(cell.value, colX, valueBaseline, paints.value)
                colX += measured.columnWidths[index] + colGap
            }
            rowTop += measured.cellHeight + rowGap
        }
    }

    internal fun drawBacking(canvas: Canvas, rect: RectF, metric: Float) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = withAlpha(Color.BLACK, WalkShareCardMetrics.BACKING_OPACITY)
        }
        val radius = WalkShareCardMetrics.CARD_CORNER_RADIUS * metric
        canvas.drawRoundRect(rect, radius, radius, paint)
    }

    private fun createTextPaint(textSize: Float, colorArgb: Int, metric: Float, applyShadow: Boolean): TextPaint =
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            this.textSize = textSize
            color = colorArgb
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            if (applyShadow) {
                setShadowLayer(
                    WalkShareCardMetrics.BARE_SHADOW_RADIUS * metric,
                    0f,
                    WalkShareCardMetrics.BARE_SHADOW_DY * metric,
                    withAlpha(Color.BLACK, WalkShareCardMetrics.SHADOW_OPACITY)
                )
            }
        }

    internal data class FittedStatsBox(
        val metric: Float,
        val padding: Float,
        val paints: StatsPaints,
        val measured: MeasuredStatsBox,
        val boxSize: WalkShareSize
    )

    internal data class StatsPaints(val title: TextPaint, val label: TextPaint, val value: TextPaint)

    internal data class MeasuredStatCell(val caption: String, val value: String)

    internal class MeasuredStatsBox(
        val titleText: String,
        val cells: List<List<MeasuredStatCell>>,
        val columnWidths: FloatArray,
        val titleHeight: Float,
        val labelHeight: Float,
        val cellHeight: Float,
        val contentWidth: Float,
        val contentHeight: Float
    )
}
