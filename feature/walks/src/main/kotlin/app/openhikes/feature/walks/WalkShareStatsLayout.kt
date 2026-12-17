package app.openhikes.feature.walks

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import androidx.core.graphics.withTranslation
import app.openhikes.core.model.WalkShareBoxStyle
import app.openhikes.core.model.WalkShareFigureText
import app.openhikes.core.model.WalkShareLayout
import app.openhikes.core.model.WalkShareSize
import app.openhikes.core.model.fitFactor
import kotlin.math.ceil
import kotlin.math.max

/**
 * What the figures box says, already in the reader's language and units: the trail's name, the
 * walk's date when the box prints it, and each figure's caption and value.
 */
internal data class WalkShareStatsContent(
    val title: String,
    val date: String?,
    val figures: List<WalkShareFigureCell>,
    /** What TalkBack reads the box as. */
    val spoken: String
)

/** One figure: its caption, already in capitals, and its value as the app formats it. */
internal data class WalkShareFigureCell(val caption: String, val value: String)

/**
 * The figures box laid out in the card's reference units (a card [WalkShareLayout.REFERENCE_WIDTH]
 * wide), and drawn from there by both the editor and the export, which scale the canvas to their
 * own size. Text is measured once, at one size, so where the name wraps, how far it shrinks, and
 * whether the figures stand in one row are decided once: the picture sent is the card the hiker
 * arranged, whatever the two sizes round to.
 *
 * The name is the largest thing in the box and may take two lines, because it is what the picture
 * is of; a long one shrinks to [TITLE_SCALE_FLOOR] of its size before it is cut. The date stands
 * under it. The figures stand in one row where the card is wide enough for them and in two columns
 * where it is not, each with its number large and its unit small beside it — see
 * [WalkShareFigureText].
 *
 * @property metric the box's scale on the reference card, after it was shrunk to fit the card.
 * @property size the box's size on the reference card, padding included.
 */
// Everything measured once, then drawn as measured: the parts are the result, not options.
internal class WalkShareStatsLayout
@Suppress("LongParameterList")
private constructor(
    val metric: Float,
    val size: WalkShareSize,
    val style: WalkShareBoxStyle,
    private val padding: Float,
    private val paints: StatsPaints,
    private val title: StaticLayout,
    private val date: String?,
    private val cells: List<MeasuredCell>,
    private val oneRow: Boolean,
    private val columnWidths: FloatArray
) {
    /** How many lines the trail's name takes. */
    val titleLineCount: Int
        get() = title.lineCount

    /** The name's size as a share of its full size: below 1 where a long one was shrunk to fit. */
    val titleScale: Float
        get() = title.paint.textSize / (WalkShareCardMetrics.STATS_TITLE_SIZE * metric)

    /** Whether the name was cut short even at its smallest. */
    val isTitleCut: Boolean
        get() = title.lineCount > 0 && title.getEllipsisCount(title.lineCount - 1) > 0

    /** Whether the figures stand in one row rather than two columns. */
    val figuresInOneRow: Boolean
        get() = oneRow

    /** Draws the box's text with its top left corner at the canvas's origin, in reference units. */
    fun draw(canvas: Canvas) {
        var top = padding
        // A name in a right-to-left script stands at the far end of the width it was laid out in,
        // which is the card's, not the box's: drawn from its own left edge, it stays in the box.
        val titleLeft = (0 until title.lineCount).minOfOrNull { title.getLineLeft(it) } ?: 0f
        canvas.withTranslation(padding - titleLeft, top) { title.draw(this) }
        top += title.height
        if (date != null) {
            top += WalkShareCardMetrics.STATS_DATE_SPACING * metric
            canvas.drawText(date, padding, top - paints.date.fontMetrics.ascent, paints.date)
            top += lineHeight(paints.date)
        }
        if (cells.isEmpty()) return
        top += WalkShareCardMetrics.STATS_ROW_SPACING * metric
        val columnGap = WalkShareCardMetrics.STATS_COLUMN_SPACING * metric
        val rowGap = WalkShareCardMetrics.STATS_ROW_SPACING * metric
        val rows = if (oneRow) listOf(cells) else cells.chunked(STATS_COLUMNS)
        for (row in rows) {
            var left = padding
            for ((index, cell) in row.withIndex()) {
                drawCell(canvas, cell, left, top)
                left += (if (oneRow) cell.width else columnWidths[index]) + columnGap
            }
            top += cellHeight(paints, metric) + rowGap
        }
    }

    private fun drawCell(canvas: Canvas, cell: MeasuredCell, left: Float, top: Float) {
        canvas.drawText(cell.caption, left, top - paints.label.fontMetrics.ascent, paints.label)
        val baseline = top + lineHeight(paints.label) + WalkShareCardMetrics.STATS_LABEL_SPACING * metric -
            paints.number.fontMetrics.ascent
        var x = left
        for (run in cell.runs) {
            val paint = if (run.isNumber) paints.number else paints.unit
            canvas.drawText(run.text, x, baseline, paint)
            x += paint.measureText(run.text)
        }
    }

    private class StatsPaints(
        val title: TextPaint,
        val date: TextPaint,
        val label: TextPaint,
        val number: TextPaint,
        val unit: TextPaint
    )

    private class MeasuredCell(val caption: String, val runs: List<WalkShareFigureText.Run>, val width: Float)

    companion object {
        private const val STATS_COLUMNS = 2
        private const val HALF = 2.0
        private const val MAX_FIT_PASSES = 3

        /** The smallest share of its size the trail's name shrinks to before it is cut. */
        const val TITLE_SCALE_FLOOR = 0.8f
        private const val TITLE_SCALE_STEP = 0.02f
        private const val TITLE_MAX_LINES = 2

        // Weights the system font carries, for the date's medium and the captions' and units' semibold.
        private const val MEDIUM = 500
        private const val SEMIBOLD = 600
        private const val BOLD = 700

        /**
         * The box for [content] in [style] at [scale] on a reference card of [canvas], shrunk until
         * it fits inside the card's margins and above the wordmark.
         */
        fun fitted(
            content: WalkShareStatsContent,
            style: WalkShareBoxStyle,
            scale: Float,
            canvas: WalkShareSize
        ): WalkShareStatsLayout {
            val margins = canvas.width * WalkShareLayout.EDGE_MARGIN * HALF
            val widthLimit = max(0.0, canvas.width - margins).toFloat()
            var current = measure(content, style, scale, widthLimit)
            repeat(MAX_FIT_PASSES) {
                val fit = WalkShareLayout.fitFactor(current.size, canvas)
                if (fit >= 1.0) return current
                current = measure(content, style, current.metric * fit.toFloat(), widthLimit)
            }
            return current
        }

        private fun measure(
            content: WalkShareStatsContent,
            style: WalkShareBoxStyle,
            metric: Float,
            widthLimit: Float
        ): WalkShareStatsLayout {
            val padding = WalkShareCardRenderer.boxPadding(style, metric)
            val paints = paints(metric, shadowed = style == WalkShareBoxStyle.BARE)
            val contentLimit = max(1f, widthLimit - padding * HALF.toFloat())
            val title = titleLayout(content.title, paints.title, metric, contentLimit)
            val cells = content.figures.map { cell ->
                val runs = WalkShareFigureText.runs(cell.value)
                val valueWidth = runs.sumOf { run ->
                    (if (run.isNumber) paints.number else paints.unit).measureText(run.text).toDouble()
                }.toFloat()
                MeasuredCell(cell.caption, runs, max(paints.label.measureText(cell.caption), valueWidth))
            }
            val columnGap = WalkShareCardMetrics.STATS_COLUMN_SPACING * metric
            val rowWidth = cells.sumOf { it.width.toDouble() }.toFloat() + columnGap * max(0, cells.size - 1)
            val oneRow = rowWidth <= contentLimit
            val columnWidths = FloatArray(STATS_COLUMNS)
            cells.chunked(STATS_COLUMNS).forEach { pair ->
                pair.forEachIndexed { index, cell -> columnWidths[index] = max(columnWidths[index], cell.width) }
            }
            val gridWidth = when {
                oneRow -> rowWidth
                columnWidths[1] > 0f -> columnWidths[0] + columnGap + columnWidths[1]
                else -> columnWidths[0]
            }
            val rowCount = when {
                cells.isEmpty() -> 0
                oneRow -> 1
                else -> (cells.size + 1) / STATS_COLUMNS
            }
            val rowGap = WalkShareCardMetrics.STATS_ROW_SPACING * metric
            val gridHeight = rowCount * cellHeight(paints, metric) + max(0, rowCount - 1) * rowGap
            val dateWidth = content.date?.let { paints.date.measureText(it) } ?: 0f
            val titleWidth = (0 until title.lineCount).maxOfOrNull { title.getLineWidth(it) } ?: 0f
            var height = title.height.toFloat()
            if (content.date !=
                null
            ) {
                height += WalkShareCardMetrics.STATS_DATE_SPACING * metric + lineHeight(paints.date)
            }
            if (rowCount > 0) height += rowGap + gridHeight
            val width = ceil(maxOf(titleWidth, dateWidth, gridWidth)) + padding * HALF.toFloat()
            return WalkShareStatsLayout(
                metric = metric,
                size = WalkShareSize(width = width.toDouble(), height = (height + padding * HALF.toFloat()).toDouble()),
                style = style,
                padding = padding,
                paints = paints,
                title = title,
                date = content.date,
                cells = cells,
                oneRow = oneRow,
                columnWidths = columnWidths
            )
        }

        /**
         * The name at its full size on up to two lines, or the largest size down to
         * [TITLE_SCALE_FLOOR] of it at which it fits on them, or cut at that size.
         */
        private fun titleLayout(title: String, paint: TextPaint, metric: Float, width: Float): StaticLayout {
            val full = WalkShareCardMetrics.STATS_TITLE_SIZE * metric
            var factor = 1f
            while (true) {
                paint.textSize = full * factor
                val layout = titleLayout(title, paint, width)
                val cut = layout.lineCount > 0 && layout.getEllipsisCount(layout.lineCount - 1) > 0
                if (!cut || factor <= TITLE_SCALE_FLOOR) return layout
                factor = max(TITLE_SCALE_FLOOR, factor - TITLE_SCALE_STEP)
            }
        }

        private fun titleLayout(title: String, paint: TextPaint, width: Float): StaticLayout =
            StaticLayout.Builder.obtain(title, 0, title.length, TextPaint(paint), ceil(width).toInt())
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setIncludePad(false)
                .setMaxLines(TITLE_MAX_LINES)
                .setEllipsize(TextUtils.TruncateAt.END)
                .setLineSpacing(0f, 1f)
                .build()

        private fun cellHeight(paints: StatsPaints, metric: Float): Float =
            lineHeight(paints.label) + WalkShareCardMetrics.STATS_LABEL_SPACING * metric + lineHeight(paints.number)

        private fun lineHeight(paint: Paint): Float = paint.fontMetrics.let { it.descent - it.ascent }

        private fun paints(metric: Float, shadowed: Boolean): StatsPaints = StatsPaints(
            title = textPaint(WalkShareCardMetrics.STATS_TITLE_SIZE, BOLD, Color.WHITE, metric, shadowed),
            date = textPaint(
                WalkShareCardMetrics.STATS_DATE_SIZE,
                MEDIUM,
                withAlpha(Color.WHITE, WalkShareCardMetrics.STATS_DATE_OPACITY),
                metric,
                shadowed
            ),
            label = textPaint(
                WalkShareCardMetrics.STATS_LABEL_SIZE,
                SEMIBOLD,
                withAlpha(Color.WHITE, WalkShareCardMetrics.STATS_LABEL_OPACITY),
                metric,
                shadowed
            ).apply {
                letterSpacing = WalkShareCardMetrics.STATS_LABEL_TRACKING / WalkShareCardMetrics.STATS_LABEL_SIZE
            },
            number = textPaint(
                WalkShareCardMetrics.STATS_NUMBER_SIZE,
                BOLD,
                Color.WHITE,
                metric,
                shadowed
            ).apply {
                fontFeatureSettings = "tnum"
            },
            unit = textPaint(
                WalkShareCardMetrics.STATS_UNIT_SIZE,
                SEMIBOLD,
                withAlpha(Color.WHITE, WalkShareCardMetrics.STATS_UNIT_OPACITY),
                metric,
                shadowed
            )
        )

        /**
         * Linear and subpixel, so a size measures in proportion to it and the editor's card and the
         * export's agree on every width.
         */
        private fun textPaint(size: Float, weight: Int, argb: Int, metric: Float, shadowed: Boolean): TextPaint =
            TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG).apply {
                textSize = size * metric
                color = argb
                typeface = Typeface.create(Typeface.DEFAULT, weight, false)
                if (shadowed) {
                    setShadowLayer(
                        WalkShareCardMetrics.BARE_SHADOW_RADIUS * metric,
                        0f,
                        WalkShareCardMetrics.BARE_SHADOW_DY * metric,
                        withAlpha(Color.BLACK, WalkShareCardMetrics.SHADOW_OPACITY)
                    )
                }
            }
    }
}
