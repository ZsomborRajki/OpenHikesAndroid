package app.openhikes.widget

import app.openhikes.core.model.SharedTrailSnapshot
import app.openhikes.core.model.TrailWidgetSizeClass
import app.openhikes.core.model.statsProfile
import app.openhikes.core.ui.format.TrailWidgetFooter
import app.openhikes.widget.TrailStatsTextMeasure.Weight
import kotlin.math.max

/**
 * The Trail widget's foot at one size and text scale: how tall the ribbon ([TrailRibbonRenderer])
 * stands on the bottom edge, where the bottom line ([TrailWidgetFooter]) stands over it, and how that
 * line is written so that it fits.
 *
 * A widget cannot measure its text, so the line is measured here before the launcher draws it, as
 * [TrailStatsLayout] measures the Trail Stats widget's. A long translation or text set larger gives
 * up the arrival's words for its clock time, then the arrival, and then sets the lead smaller, down
 * to [LEAST_LEAD_SCALE]. A recording gives up its chip before its clock. TalkBack hears all of it.
 *
 * The trail's line is fitted clear of the foot and as far off the head, so it stays in the middle. A
 * widget too short for that, or its words set too large, keeps it clear of the foot and lets it
 * nearer the head ([lineTopInsetDp], [lineBottomInsetDp]). Sizes are in dp, and [leadSp] in sp.
 */
internal data class TrailWidgetFoot(
    val sizeClass: TrailWidgetSizeClass,
    /** The ribbon's height on the widget's edge, or `0` for a route with no heights. */
    val ribbonHeightDp: Int,
    /** The content's padding over the widget's bottom edge: its own, or clear of the ribbon. */
    val bottomPaddingDp: Int,
    val leadSp: Float,
    val arrival: ArrivalForm?,
    /** Whether the chip the header had no room for fits beside the clock. */
    val showsMetric: Boolean,
    /** How far the trail's line keeps from the widget's top. */
    val lineTopInsetDp: Float,
    /** How far the trail's line keeps from the widget's bottom: always clear of the foot. */
    val lineBottomInsetDp: Float,
    /** The width text has between the content's sides, and the height between its top and the foot. */
    val contentWidthDp: Float,
    val headHeightDp: Float,
    val textScale: Float,
    /** A map's source line below the figures and the ribbon. No map takes no space. */
    val creditHeightDp: Int = 0
) {
    /** How the arrival is written, longest first. */
    enum class ArrivalForm {
        WORDS,
        TIME
    }

    val chipHeightDp: Float
        get() = max(GLYPH_DP.toFloat(), TRAILING_SP * textScale * LINE_HEIGHT_FACTOR)

    /** A full row has to fit above the line. The spoken summary still includes the temperature. */
    val showsTemperature: Boolean
        get() = creditHeightDp == 0 || headHeightDp >= HEADER_TEMPERATURE_SP * textScale * LINE_HEIGHT_FACTOR

    /** Keep the clock and climb clear of the credit even at the smallest size and largest text. */
    fun withCredit(
        widthDp: Float,
        heightDp: Float,
        credit: String,
        measure: TrailStatsTextMeasure = PaintTextMeasure
    ): TrailWidgetFoot {
        val width = measure.widthDp(credit, CREDIT_DP, Weight.NORMAL)
        val creditHeight = if (width <= widthDp - CREDIT_SIDES_DP) CREDIT_ONE_LINE_DP else CREDIT_TWO_LINES_DP
        val available = heightDp - lineTopInsetDp - lineBottomInsetDp
        val shrink = (creditHeight + MIN_LINE_DP - available).coerceAtLeast(0f).toInt()
            .coerceAtMost((ribbonHeightDp - MIN_RIBBON_DP).coerceAtLeast(0))
        val extra = if (ribbonHeightDp > 0) creditHeight - shrink else creditHeight + SPACING_DP - bottomPaddingDp
        val bottom = lineBottomInsetDp + extra
        // The route can point straight at either corner. Only give the header space above the
        // line, leaving a little room for its end marks and giving up a chip before the line.
        val padding = sizeClass.paddingDp.toFloat()
        val limit = (heightDp - bottom - MIN_LINE_DP).coerceAtLeast(padding)
        val header = padding + sizeClass.metricLimit * chipHeightDp + sizeClass.routeLineWidthDp
        val top = minOf(limit, header)
        return copy(
            ribbonHeightDp = ribbonHeightDp - shrink,
            bottomPaddingDp = bottomPaddingDp + extra,
            lineTopInsetDp = top,
            lineBottomInsetDp = bottom,
            headHeightDp = top - padding,
            creditHeightDp = creditHeight
        )
    }

    companion object {
        const val LEAD_SP = 12f
        const val TRAILING_SP = 11f
        const val GLYPH_DP = 11
        const val GLYPH_GAP_DP = 3
        const val BAR_HEIGHT_DP = 3
        const val CREDIT_DP = 9f
        const val CREDIT_ONE_LINE_DP = 15
        private const val CREDIT_TWO_LINES_DP = 26
        private const val CREDIT_SIDES_DP = 32
        private const val MIN_LINE_DP = 20
        private const val MIN_RIBBON_DP = 8

        /** Between the bottom line and the ribbon or the bar under it. */
        const val SPACING_DP = 4

        /** Between the line's lead and what trails it. */
        const val LINE_GAP_DP = 6

        /** How far in from the content's padding the trail's line keeps with nothing on the foot. */
        const val LINE_EXTRA_INSET_DP = 16

        private const val LEAST_LEAD_SCALE = 0.7f
        private const val LEAD_STEP_SP = 0.5f

        /** The longest a clock reads on any hike the widget is likely to draw. */
        private const val WIDEST_CLOCK = "00:00:00"

        /** A line of text's height over its size, and the bottom line's height at standard text. */
        const val LINE_HEIGHT_FACTOR = 1.35f
        private const val LINE_HEIGHT_DP = 20f

        /** Room for the launcher's rounding of each glyph, as [TrailStatsLayout] leaves. */
        private const val ROOM_SHARE = 0.97f

        /** What the trail's line keeps from the foot, in widths of its stroke: its end mark reaches 1.45. */
        private const val LINE_CLEARANCE_WIDTHS = 2f

        /** The trail's line takes room from the head before it has less than this share of the widget. */
        private const val LEAST_LINE_SHARE = 0.25f

        @Suppress("LongParameterList")
        fun of(
            sizeClass: TrailWidgetSizeClass,
            widthDp: Float,
            heightDp: Float,
            fontScale: Float,
            footer: TrailWidgetFooter?,
            hasRibbon: Boolean,
            hasBar: Boolean = false,
            measure: TrailStatsTextMeasure = PaintTextMeasure
        ): TrailWidgetFoot {
            val scale = if (fontScale.isFinite() && fontScale > 0f) fontScale else 1f
            val ribbon = if (hasRibbon) sizeClass.ribbonHeightDp else 0
            val bottomPadding = when {
                hasRibbon && footer != null -> ribbon + SPACING_DP
                else -> sizeClass.paddingDp
            }
            val words = if (footer == null) 0f else max(LINE_HEIGHT_DP, LEAD_SP * scale * LINE_HEIGHT_FACTOR)
            val bar = if (hasBar) BAR_HEIGHT_DP + (if (footer == null) 0 else SPACING_DP) else 0
            val foot = if (hasRibbon && footer == null) ribbon.toFloat() else bottomPadding + bar + words
            val clear = foot + sizeClass.routeLineWidthDp * LINE_CLEARANCE_WIDTHS
            val leastInset = (sizeClass.paddingDp + LINE_EXTRA_INSET_DP).toFloat()
            val lineBottomInset = max(leastInset, clear)
            val lineTopInset = (heightDp * (1f - LEAST_LINE_SHARE) - lineBottomInset)
                .coerceIn(leastInset, lineBottomInset)
            val contentWidth = (widthDp - 2 * sizeClass.paddingDp) * ROOM_SHARE
            val line = LineFit(measure, scale, contentWidth)
            return TrailWidgetFoot(
                sizeClass = sizeClass,
                ribbonHeightDp = ribbon,
                bottomPaddingDp = bottomPadding,
                leadSp = footer?.let(line::leadSp) ?: LEAD_SP,
                arrival = footer?.let(line::arrival),
                showsMetric = footer != null && line.fitsMetric(footer),
                lineTopInsetDp = lineTopInset,
                lineBottomInsetDp = lineBottomInset,
                contentWidthDp = contentWidth,
                headHeightDp = heightDp - sizeClass.paddingDp - foot,
                textScale = scale
            )
        }

        /** What fits on the bottom line, [roomDp] wide, at the reader's text [scale]. */
        private class LineFit(
            private val measure: TrailStatsTextMeasure,
            private val scale: Float,
            private val roomDp: Float
        ) {
            fun leadSp(footer: TrailWidgetFooter): Float {
                var sizeSp = LEAD_SP
                while (lead(footer, sizeSp) > roomDp && sizeSp - LEAD_STEP_SP >= LEAD_SP * LEAST_LEAD_SCALE) {
                    sizeSp -= LEAD_STEP_SP
                }
                return sizeSp
            }

            fun arrival(footer: TrailWidgetFooter): ArrivalForm? {
                val arrival = footer.arrival ?: return null
                val room = roomDp - lead(footer, LEAD_SP) - LINE_GAP_DP
                return when {
                    trailing(arrival.words) <= room -> ArrivalForm.WORDS
                    GLYPH_DP + GLYPH_GAP_DP + trailing(arrival.time) <= room -> ArrivalForm.TIME
                    else -> null
                }
            }

            fun fitsMetric(footer: TrailWidgetFooter): Boolean = footer.metric?.let { metric ->
                lead(footer, LEAD_SP) + LINE_GAP_DP + GLYPH_DP + GLYPH_GAP_DP + trailing(metric.value) <= roomDp
            } ?: false

            private fun lead(footer: TrailWidgetFooter, sizeSp: Float): Float {
                val text = when (val lead = footer.lead) {
                    is TrailWidgetFooter.Lead.Clock -> WIDEST_CLOCK
                    is TrailWidgetFooter.Lead.Words -> lead.text
                }
                val glyph = if (footer.isPaused) GLYPH_DP + GLYPH_GAP_DP else 0
                return glyph + measure.widthDp(text, sizeSp * scale, Weight.BOLD)
            }

            private fun trailing(text: String): Float = measure.widthDp(text, TRAILING_SP * scale, Weight.MEDIUM)
        }
    }
}

/** How far the plain bar is filled: only a route with no heights, which has no ribbon, has one. */
internal val SharedTrailSnapshot.barFraction: Double?
    get() = progressFraction.takeIf { statsProfile == null }
