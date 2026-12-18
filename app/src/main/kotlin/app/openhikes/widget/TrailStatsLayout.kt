package app.openhikes.widget

import app.openhikes.core.model.TrailWidgetSizeClass
import app.openhikes.core.ui.format.TrailStatsPresentation
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Where the Trail Stats widget puts things at one size and text scale: the map panel, and how many
 * of the optional parts fit beside and under it.
 *
 * **The figures lead, the map keeps a panel.** The panel takes the trailing three tenths of the
 * width. In the medium size it runs the full height; in the large size it is as tall as a narrow
 * map needs, at most half the widget, and the grid and the profile run the full width under it.
 *
 * **A widget cannot measure its text.** A home screen widget is drawn by the launcher from
 * `RemoteViews`, so nothing here can ask how tall a line came out, nor shrink one that does not
 * fit. The sizes are worked out from the text sizes and the reader's text scale instead, and parts
 * are dropped from the bottom before the launcher would clip them: the medium size gives up its
 * lower lines, then the line under its heading, then its bar, and the large size gives up its
 * profile and then rows of its grid. The same numbers lay out the Compose preview card, so the
 * screenshots show what the widget drops.
 *
 * Every size is in dp, and every text size in sp, which [fontScale] turns into dp.
 */
internal data class TrailStatsLayout(
    val isLarge: Boolean,
    val panelWidthDp: Float,
    /** The medium size's full height, or the large size's top row. */
    val panelHeightDp: Float,
    val showsDetail: Boolean,
    val showsProgress: Boolean,
    /** How many of the presentation's lines the medium size draws. */
    val lineCount: Int,
    /** How many of the grid's figures the large size draws. */
    val gridCount: Int,
    val gridColumns: Int,
    /** The profile's height, or `0` where it is not drawn. */
    val profileHeightDp: Float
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

        /** The bar's track: the secondary text color at this share, out of 100, over the widget's background. */
        const val TRACK_SHARE = 28

        /**
         * A line of text's height over its size: Roboto's ascent and descent with the padding a
         * widget's `TextView` keeps for accents, rounded up so an estimate errs toward dropping.
         */
        private const val LINE_HEIGHT_FACTOR = 1.35f

        fun of(
            widthDp: Float,
            heightDp: Float,
            fontScale: Float,
            presentation: TrailStatsPresentation
        ): TrailStatsLayout {
            val scale = if (fontScale.isFinite() && fontScale > 0f) fontScale else 1f
            val isLarge = widthDp >= TrailWidgetSizeClass.MEDIUM_MIN_WIDTH_DP &&
                heightDp >= TrailWidgetSizeClass.LARGE_MIN_HEIGHT_DP
            val panelWidth = (widthDp * PANEL_WIDTH_FRACTION).roundToInt().toFloat().coerceAtLeast(0f)
            return if (isLarge) {
                large(heightDp, scale, panelWidth, presentation)
            } else {
                medium(heightDp, scale, panelWidth, presentation)
            }
        }

        private fun medium(
            heightDp: Float,
            scale: Float,
            panelWidth: Float,
            presentation: TrailStatsPresentation
        ): TrailStatsLayout {
            val room = heightDp - 2 * MARGIN_DP
            val fixed = text(TITLE_SP, scale) + text(HEADING_SP, scale)
            val detail = text(DETAIL_SP, scale).takeIf { presentation.hasDetail }
            val progress = presentation.progress?.let { progressHeight(scale) }
            var used = fixed
            val showsProgress = progress != null && used + SECTION_SPACING_DP + progress <= room
            if (showsProgress) used += SECTION_SPACING_DP + checkNotNull(progress)
            val showsDetail = detail != null && used + detail <= room
            if (showsDetail) used += checkNotNull(detail)
            var lines = 0
            while (lines < presentation.lines.size) {
                val next = linesHeight(lines + 1, scale) + if (showsProgress) 0f else SECTION_SPACING_DP
                if (used + next > room) break
                lines += 1
            }
            return TrailStatsLayout(
                isLarge = false,
                panelWidthDp = panelWidth,
                panelHeightDp = heightDp,
                showsDetail = showsDetail,
                showsProgress = showsProgress,
                lineCount = lines,
                gridCount = 0,
                gridColumns = GRID_COLUMNS,
                profileHeightDp = 0f
            )
        }

        private fun large(
            heightDp: Float,
            scale: Float,
            panelWidth: Float,
            presentation: TrailStatsPresentation
        ): TrailStatsLayout {
            val narrowMap = min(
                (panelWidth / PANEL_ASPECT_RATIO).roundToInt().toFloat(),
                heightDp * LARGEST_PANEL_HEIGHT_FRACTION
            )
            val detail = text(DETAIL_SP, scale).takeIf { presentation.hasDetail } ?: 0f
            val progress = presentation.progress?.let { SECTION_SPACING_DP + progressHeight(scale) } ?: 0f
            val figures = MARGIN_DP + text(TITLE_SP, scale) + text(LARGE_HEADING_SP, scale) + detail + progress
            // Text set larger than the map is tall pushes the grid down rather than over the bar.
            val top = min(max(narrowMap, figures), heightDp - MARGIN_DP).coerceAtLeast(0f)
            val prominent = presentation.isGridProminent
            val columns = if (prominent) PROMINENT_GRID_COLUMNS else GRID_COLUMNS
            val rowHeight = if (prominent) {
                text(PROMINENT_GRID_VALUE_SP, scale) + text(PROMINENT_GRID_LABEL_SP, scale)
            } else {
                text(GRID_VALUE_SP, scale) + text(GRID_LABEL_SP, scale)
            }
            val rowSpacing = if (prominent) PROMINENT_GRID_ROW_SPACING_DP else GRID_ROW_SPACING_DP
            val room = heightDp - top - BLOCK_SPACING_DP - MARGIN_DP
            val rowsWanted = ceil(presentation.grid.size / columns.toFloat()).toInt()
            val rowsFit = if (room < rowHeight) 0 else floor((room + rowSpacing) / (rowHeight + rowSpacing)).toInt()
            val rows = min(rowsWanted, rowsFit)
            val gridHeight = if (rows == 0) 0f else rows * rowHeight + (rows - 1) * rowSpacing
            val profileRoom = room - gridHeight - if (rows > 0) BLOCK_SPACING_DP else 0f
            val profile = if (presentation.profile != null && profileRoom >= LEAST_PROFILE_DP) profileRoom else 0f
            return TrailStatsLayout(
                isLarge = true,
                panelWidthDp = panelWidth,
                panelHeightDp = top,
                showsDetail = presentation.hasDetail,
                showsProgress = presentation.progress != null,
                lineCount = 0,
                gridCount = min(presentation.grid.size, rows * columns),
                gridColumns = columns,
                profileHeightDp = profile
            )
        }

        private val TrailStatsPresentation.hasDetail: Boolean
            get() = detail != null || chips.isNotEmpty()

        private fun progressHeight(scale: Float): Float =
            PROGRESS_BAR_DP + PROGRESS_FIGURE_GAP_DP + text(PERCENT_SP, scale)

        private fun linesHeight(count: Int, scale: Float): Float =
            LINES_TOP_SPACING_DP + count * text(LINE_SP, scale) + (count - 1) * LINE_SPACING_DP

        private fun text(sizeSp: Float, scale: Float): Float = sizeSp * scale * LINE_HEIGHT_FACTOR
    }
}
