package app.openhikes.widget

import app.openhikes.core.model.TrailWidgetSizeClass
import app.openhikes.core.ui.format.TrailStatsPresentation
import app.openhikes.widget.TrailStatsTextMeasure.Weight
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Where the Trail Stats widget puts things at one size and text scale: the map panel, how many of
 * the optional parts fit beside and under it, and the size each line of text is set at.
 *
 * **The figures lead, the map keeps a panel.** The panel takes the trailing three tenths of the
 * width. In the medium size it runs the full height; in the large size it is as tall as a narrow
 * map needs, at most half the widget, and the grid and the profile run the full width under it.
 *
 * **A widget cannot measure its text.** A home screen widget is drawn by the launcher from
 * `RemoteViews`, so nothing here can ask how a line came out, nor shrink one that does not fit. So
 * each line is measured here with [TrailStatsTextMeasure] and set at a size it fits at before the
 * launcher sees it: smaller, down to a share of its size as the iOS widget's text shrinks, and
 * never cut. The heading goes to [LEAST_HEADING_SCALE] and then over two lines; the line under it
 * and the lines and figures below go to [LEAST_TEXT_SCALE], and a line that does not fit even then
 * is left out, as the grid gives up a column first. TalkBack hears all of it either way. Parts are
 * dropped from the bottom before the launcher would clip them: the medium size gives up its lower
 * lines, then the line under its heading, then its bar, and the large size gives up its profile and
 * then rows of its grid. The same numbers lay out the Compose preview card, so the screenshots
 * show what the widget drops.
 *
 * **The temperature and the trail's line never meet.** The panel is a plain field with no map, so
 * a temperature over the line would hide part of it. The temperature stands in the panel's top
 * corner, the start one in either layout direction, and the line is fitted, with its usual inset,
 * to the panel under the band the temperature takes across the panel's whole width
 * ([panelLineTopDp]). The band is measured as the rest of the text is, at the reader's text size,
 * and the temperature is set as large as it fits the panel's width, down to [LEAST_TEXT_SCALE];
 * where it fits at no size it is left out of the panel, and TalkBack still hears it.
 *
 * Every size is in dp, and every text size in sp, which [of]'s `fontScale` turns into dp.
 */
internal data class TrailStatsLayout(
    val isLarge: Boolean,
    val panelWidthDp: Float,
    /** The medium size's full height, or the large size's top row. */
    val panelHeightDp: Float,
    val headingSp: Float,
    /** One, or two where the heading does not fit on one line even at its least size. */
    val headingLines: Int,
    val detailSp: Float,
    val showsDetail: Boolean,
    val showsProgress: Boolean,
    val lineSp: Float,
    /** How many of the presentation's lines the medium size draws. */
    val lineCount: Int,
    val gridValueSp: Float,
    val gridLabelSp: Float,
    /** How many of the grid's figures the large size draws. */
    val gridCount: Int,
    val gridColumns: Int,
    /** The profile's height, or `0` where it is not drawn. */
    val profileHeightDp: Float,
    /** The temperature's size on the panel, or `null` where none is drawn there. */
    val weatherSp: Float? = null,
    /**
     * How far down the panel the box the trail's line is fitted to begins: under the temperature's
     * band, or `0` with no temperature on the panel.
     */
    val panelLineTopDp: Float = 0f
) {
    /** How wide the figures beside the panel are, and so how wide the bar under them is drawn. */
    fun figuresWidthDp(widthDp: Float): Float = max(0f, widthDp - panelWidthDp - MARGIN_DP - PANEL_GAP_DP)

    companion object {
        const val PANEL_WIDTH_FRACTION = 0.3f
        const val LARGEST_PANEL_HEIGHT_FRACTION = 0.5f

        /** A narrow map's width over its height, as the iOS widget's tall basemap. */
        const val PANEL_ASPECT_RATIO = 0.638f

        const val MARGIN_DP = 14f
        const val PANEL_GAP_DP = 8f
        const val SECTION_SPACING_DP = 6f
        const val BLOCK_SPACING_DP = 12f
        const val PROGRESS_BAR_DP = 5f
        const val PROGRESS_FIGURE_GAP_DP = 2f
        const val LINES_TOP_SPACING_DP = 4f
        const val LINE_SPACING_DP = 2f
        const val GRID_ROW_SPACING_DP = 10f
        const val PROMINENT_GRID_ROW_SPACING_DP = 16f
        const val LEAST_PROFILE_DP = 28f
        const val GRID_COLUMNS = 3
        const val PROMINENT_GRID_COLUMNS = 2

        const val TITLE_SP = 12f
        const val HEADING_SP = 24f
        const val LARGE_HEADING_SP = 28f
        const val DETAIL_SP = 12f
        const val PERCENT_SP = 11f
        const val LINE_SP = 12f
        const val GRID_VALUE_SP = 15f
        const val GRID_LABEL_SP = 11f
        const val PROMINENT_GRID_VALUE_SP = 22f
        const val PROMINENT_GRID_LABEL_SP = 13f
        const val WEATHER_SP = 12f

        /** The least share of its size the heading shrinks to before it takes a second line, as on iOS. */
        const val LEAST_HEADING_SCALE = 0.6f

        /** The least share of its size any other line shrinks to before it is left out, as on iOS. */
        const val LEAST_TEXT_SCALE = 0.7f

        const val CORNER_RADIUS_DP = 24f
        const val STATE_GLYPH_DP = 12f
        const val GLYPH_DP = 13f
        const val GLYPH_SPACING_DP = 4f
        const val CHIP_SPACING_DP = 10f

        /** The one corner of the large size's panel that faces the figures. */
        const val PANEL_INNER_CORNER_DP = 18f
        const val PANEL_LINE_WIDTH_DP = 3f
        const val PANEL_INSET_DP = 12f
        const val WEATHER_INSET_DP = 8f
        const val WEATHER_CORNER_DP = 8f
        const val WEATHER_PADDING_H_DP = 6f
        const val WEATHER_PADDING_V_DP = 2f

        /**
         * A line of text's height over its size: Roboto's ascent and descent with the padding a
         * widget's `TextView` keeps for accents, rounded up so an estimate errs toward dropping.
         */
        private const val LINE_HEIGHT_FACTOR = 1.35f

        /**
         * The share of its room a measured line may take: the launcher rounds each glyph's advance
         * to its own pixels, which a measure at one pixel to the dp does not.
         */
        private const val ROOM_SHARE = 0.97f

        /** Text sizes are tried in steps of this, from the largest down. */
        private const val SIZE_STEP_SP = 0.5f

        /** [temperature] is what the panel's corner says, or `null` for no reading. */
        @Suppress("LongParameterList")
        fun of(
            widthDp: Float,
            heightDp: Float,
            fontScale: Float,
            presentation: TrailStatsPresentation,
            measure: TrailStatsTextMeasure,
            temperature: String? = null
        ): TrailStatsLayout {
            val scale = if (fontScale.isFinite() && fontScale > 0f) fontScale else 1f
            val isLarge = widthDp >= TrailWidgetSizeClass.MEDIUM_MIN_WIDTH_DP &&
                heightDp >= TrailWidgetSizeClass.LARGE_MIN_HEIGHT_DP
            val panelWidth = (widthDp * PANEL_WIDTH_FRACTION).roundToInt().toFloat().coerceAtLeast(0f)
            val fit = Fit(measure, scale)
            val figuresWidth = max(0f, widthDp - panelWidth - MARGIN_DP - PANEL_GAP_DP)
            val text = TextFit(
                heading = fit.heading(
                    presentation.heading,
                    if (isLarge) LARGE_HEADING_SP else HEADING_SP,
                    figuresWidth
                ),
                detailSp = fit.detail(presentation, figuresWidth),
                lines = fit.lines(presentation.lines, figuresWidth)
            )
            val layout = if (isLarge) {
                large(widthDp, heightDp, fit, panelWidth, text, presentation)
            } else {
                medium(heightDp, fit, panelWidth, text, presentation)
            }
            val weatherSp = temperature?.let { fit.weather(it, panelWidth) }
            return layout.copy(
                weatherSp = weatherSp,
                panelLineTopDp = weatherSp?.let { weatherBandHeight(fit, it) } ?: 0f
            )
        }

        /** How far down the panel the temperature reaches: its inset, its line and its padding. */
        private fun weatherBandHeight(fit: Fit, weatherSp: Float): Float =
            WEATHER_INSET_DP + fit.lineHeight(weatherSp) + 2 * WEATHER_PADDING_V_DP

        private fun medium(
            heightDp: Float,
            fit: Fit,
            panelWidth: Float,
            text: TextFit,
            presentation: TrailStatsPresentation
        ): TrailStatsLayout {
            val room = heightDp - 2 * MARGIN_DP
            val fixed = fit.lineHeight(TITLE_SP) + text.heading.lines * fit.lineHeight(text.heading.sizeSp)
            val detail = text.detailSp?.let(fit::lineHeight)
            val progress = presentation.progress?.let { progressHeight(fit) }
            var used = fixed
            val showsProgress = progress != null && used + SECTION_SPACING_DP + progress <= room
            if (showsProgress) used += SECTION_SPACING_DP + checkNotNull(progress)
            val showsDetail = detail != null && used + detail <= room
            if (showsDetail) used += checkNotNull(detail)
            var lines = 0
            while (lines < text.lines.count) {
                val next = linesHeight(lines + 1, fit.lineHeight(text.lines.sizeSp)) +
                    if (showsProgress) 0f else SECTION_SPACING_DP
                if (used + next > room) break
                lines += 1
            }
            return TrailStatsLayout(
                isLarge = false,
                panelWidthDp = panelWidth,
                panelHeightDp = heightDp,
                headingSp = text.heading.sizeSp,
                headingLines = text.heading.lines,
                detailSp = text.detailSp ?: DETAIL_SP,
                showsDetail = showsDetail,
                showsProgress = showsProgress,
                lineSp = text.lines.sizeSp,
                lineCount = lines,
                gridValueSp = GRID_VALUE_SP,
                gridLabelSp = GRID_LABEL_SP,
                gridCount = 0,
                gridColumns = GRID_COLUMNS,
                profileHeightDp = 0f
            )
        }

        @Suppress("LongParameterList")
        private fun large(
            widthDp: Float,
            heightDp: Float,
            fit: Fit,
            panelWidth: Float,
            text: TextFit,
            presentation: TrailStatsPresentation
        ): TrailStatsLayout {
            val narrowMap = min(
                (panelWidth / PANEL_ASPECT_RATIO).roundToInt().toFloat(),
                heightDp * LARGEST_PANEL_HEIGHT_FRACTION
            )
            val detail = text.detailSp?.let(fit::lineHeight) ?: 0f
            val progress = presentation.progress?.let { SECTION_SPACING_DP + progressHeight(fit) } ?: 0f
            val figures = MARGIN_DP + fit.lineHeight(TITLE_SP) +
                text.heading.lines * fit.lineHeight(text.heading.sizeSp) + detail + progress
            // Text set larger than the map is tall pushes the grid down rather than over the bar.
            val top = min(max(narrowMap, figures), heightDp - MARGIN_DP).coerceAtLeast(0f)
            val grid = fit.grid(presentation, max(0f, widthDp - 2 * MARGIN_DP))
            val rowHeight = fit.lineHeight(grid.valueSp) + fit.lineHeight(grid.labelSp)
            val rowSpacing = if (presentation.isGridProminent) PROMINENT_GRID_ROW_SPACING_DP else GRID_ROW_SPACING_DP
            val room = heightDp - top - BLOCK_SPACING_DP - MARGIN_DP
            val rowsWanted = ceil(presentation.grid.size / grid.columns.toFloat()).toInt()
            val rowsFit = if (room < rowHeight) 0 else floor((room + rowSpacing) / (rowHeight + rowSpacing)).toInt()
            val rows = min(rowsWanted, rowsFit)
            val gridHeight = if (rows == 0) 0f else rows * rowHeight + (rows - 1) * rowSpacing
            val profileRoom = room - gridHeight - if (rows > 0) BLOCK_SPACING_DP else 0f
            // The profile is given up before a row of figures: it takes only what the whole grid leaves.
            val fitsWholeGrid = rows == rowsWanted
            val profile = if (presentation.profile != null && fitsWholeGrid && profileRoom >= LEAST_PROFILE_DP) {
                profileRoom
            } else {
                0f
            }
            return TrailStatsLayout(
                isLarge = true,
                panelWidthDp = panelWidth,
                panelHeightDp = top,
                headingSp = text.heading.sizeSp,
                headingLines = text.heading.lines,
                detailSp = text.detailSp ?: DETAIL_SP,
                showsDetail = text.detailSp != null,
                showsProgress = presentation.progress != null,
                lineSp = text.lines.sizeSp,
                lineCount = 0,
                gridValueSp = grid.valueSp,
                gridLabelSp = grid.labelSp,
                gridCount = min(presentation.grid.size, rows * grid.columns),
                gridColumns = grid.columns,
                profileHeightDp = profile
            )
        }

        private fun progressHeight(fit: Fit): Float =
            PROGRESS_BAR_DP + PROGRESS_FIGURE_GAP_DP + fit.lineHeight(PERCENT_SP)

        private fun linesHeight(count: Int, lineHeight: Float): Float =
            LINES_TOP_SPACING_DP + count * lineHeight + (count - 1) * LINE_SPACING_DP

        /** The sizes the text beside the panel is set at, worked out once for either size. */
        private class TextFit(
            val heading: Fit.Heading,
            /** `null` where there is no line under the heading, or it fits at no size. */
            val detailSp: Float?,
            val lines: Fit.Lines
        )

        /** Sizes that fit, measured with [measure] at the reader's text [scale]. */
        private class Fit(private val measure: TrailStatsTextMeasure, private val scale: Float) {
            class Heading(val sizeSp: Float, val lines: Int)

            /** The lines the medium size may draw, in order, and the one size they are all set at. */
            class Lines(val count: Int, val sizeSp: Float)

            class Grid(val columns: Int, val valueSp: Float, val labelSp: Float)

            fun lineHeight(sizeSp: Float): Float = sizeSp * scale * LINE_HEIGHT_FACTOR

            /**
             * On one line, as large as it fits down to [LEAST_HEADING_SCALE]; else over two lines.
             * Text set larger than standard may go down further over two, but never below the least
             * size the heading has at standard text: a single long word ("Paused", in Ukrainian)
             * has nowhere to break.
             */
            fun heading(heading: String, nominalSp: Float, roomDp: Float): Heading {
                val oneLine = largest(nominalSp, LEAST_HEADING_SCALE) { sizeSp ->
                    width(heading, sizeSp, Weight.BOLD) <= roomDp * ROOM_SHARE
                }
                if (oneLine != null) return Heading(oneLine, lines = 1)
                val leastScale = LEAST_HEADING_SCALE / max(1f, scale)
                val twoLines = largest(nominalSp, leastScale) { sizeSp ->
                    wrappedLines(heading, sizeSp, Weight.BOLD, roomDp * ROOM_SHARE) <= 2
                }
                return Heading(twoLines ?: (nominalSp * leastScale), lines = 2)
            }

            /** The line under the heading: its words, or its chips of glyph and figure. */
            fun detail(presentation: TrailStatsPresentation, roomDp: Float): Float? {
                val detail = presentation.detail
                val chips = presentation.chips
                return when {
                    detail != null -> largest(DETAIL_SP, LEAST_TEXT_SCALE) { sizeSp ->
                        width(detail, sizeSp, Weight.MEDIUM) <= roomDp * ROOM_SHARE
                    }
                    chips.isNotEmpty() -> largest(DETAIL_SP, LEAST_TEXT_SCALE) { sizeSp ->
                        val glyphs = chips.size * (GLYPH_DP + GLYPH_SPACING_DP) + (chips.size - 1) * CHIP_SPACING_DP
                        glyphs + chips.sumOf { width(it.value, sizeSp, Weight.MEDIUM).toDouble() }.toFloat() <=
                            roomDp * ROOM_SHARE
                    }
                    else -> null
                }
            }

            /** As many of [lines] as fit at one size, from the first: a line that fits at none ends them. */
            fun lines(lines: List<TrailStatsPresentation.Line>, roomDp: Float): Lines {
                val room = (roomDp - GLYPH_DP - GLYPH_SPACING_DP) * ROOM_SHARE
                var count = 0
                var sizeSp = LINE_SP
                for (line in lines) {
                    val fits = largest(LINE_SP, LEAST_TEXT_SCALE) { width(line.text, it, Weight.MEDIUM) <= room }
                        ?: break
                    sizeSp = min(sizeSp, fits)
                    count += 1
                }
                return Lines(count, sizeSp)
            }

            /**
             * The most columns, up to the grid's own, at which every figure and its label fit their
             * column at one size. Each figure is a value over its unit, so it is never cut.
             */
            fun grid(presentation: TrailStatsPresentation, roomDp: Float): Grid {
                val prominent = presentation.isGridProminent
                val valueSp = if (prominent) PROMINENT_GRID_VALUE_SP else GRID_VALUE_SP
                val labelSp = if (prominent) PROMINENT_GRID_LABEL_SP else GRID_LABEL_SP
                val values = presentation.grid.map { it.value }
                val labels = presentation.grid.map { it.spokenLabel }
                for (columns in (if (prominent) PROMINENT_GRID_COLUMNS else GRID_COLUMNS) downTo 2) {
                    val column = roomDp / columns * ROOM_SHARE
                    val value = largest(valueSp, LEAST_TEXT_SCALE) { size ->
                        values.all { width(it, size, Weight.BOLD) <= column }
                    }
                    val label = largest(labelSp, LEAST_TEXT_SCALE) { size ->
                        labels.all { width(it, size, Weight.NORMAL) <= column }
                    }
                    if (value != null && label != null) return Grid(columns, value, label)
                }
                val column = roomDp * ROOM_SHARE
                return Grid(
                    columns = 1,
                    valueSp = largest(valueSp, LEAST_TEXT_SCALE) { size ->
                        values.all { width(it, size, Weight.BOLD) <= column }
                    } ?: (valueSp * LEAST_TEXT_SCALE),
                    labelSp = largest(labelSp, LEAST_TEXT_SCALE) { size ->
                        labels.all { width(it, size, Weight.NORMAL) <= column }
                    } ?: (labelSp * LEAST_TEXT_SCALE)
                )
            }

            /**
             * The temperature, as large as it fits across a panel [panelWidthDp] wide inside its
             * padding, with the corner's inset kept on both sides; `null` where it fits at no size.
             */
            fun weather(temperature: String, panelWidthDp: Float): Float? {
                val room = (panelWidthDp - 2 * (WEATHER_INSET_DP + WEATHER_PADDING_H_DP)) * ROOM_SHARE
                return largest(WEATHER_SP, LEAST_TEXT_SCALE) { width(temperature, it, Weight.MEDIUM) <= room }
            }

            fun width(text: String, sizeSp: Float, weight: Weight): Float =
                measure.widthDp(text, sizeSp * scale, weight)

            /** How many lines [text] takes broken at its spaces, as a `TextView` breaks it. */
            private fun wrappedLines(text: String, sizeSp: Float, weight: Weight, roomDp: Float): Int {
                var lines = 1
                var current = ""
                for (word in text.split(' ')) {
                    val candidate = if (current.isEmpty()) word else "$current $word"
                    when {
                        width(candidate, sizeSp, weight) <= roomDp -> current = candidate
                        current.isEmpty() || width(word, sizeSp, weight) > roomDp -> return Int.MAX_VALUE
                        else -> {
                            lines += 1
                            current = word
                        }
                    }
                }
                return lines
            }

            /** The largest size from [nominalSp] down to [leastScale] of it that [fits], or `null`. */
            private inline fun largest(nominalSp: Float, leastScale: Float, fits: (Float) -> Boolean): Float? {
                val least = nominalSp * leastScale
                var sizeSp = nominalSp
                while (sizeSp >= least) {
                    if (fits(sizeSp)) return sizeSp
                    sizeSp -= SIZE_STEP_SP
                }
                return null
            }
        }
    }
}
