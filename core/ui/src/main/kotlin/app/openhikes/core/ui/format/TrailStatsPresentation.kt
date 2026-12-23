package app.openhikes.core.ui.format

import app.openhikes.core.model.TrailStatsProfile

/**
 * What the Trail Stats home screen widget says, worked out once per redraw by
 * [TrailWidgetFormatter.trailStats] and [TrailWidgetFormatter.recordingStats].
 *
 * The widget has three subjects, and each answers the same slots with its own figures, so one
 * layout draws all three:
 *
 * | Slot      | A walk under way          | A trail nobody is on | A recording             |
 * |-----------|---------------------------|----------------------|-------------------------|
 * | Heading   | time left                 | length               | its clock, or Paused    |
 * | Under it  | distance left, arrival    | climb and descent    | when the clock started  |
 * | Bar       | how much is hiked         | none                 | none                    |
 * | Lines     | climb ahead, heights      | heights              | distance, speed, climb  |
 * | Grid      | six figures               | high and low point   | its four figures        |
 *
 * The medium size draws the lines and the large one the grid, which says the same things with room
 * for more. A recording has no bar for the reason the Trail widget gives it none: it has no length
 * to be a fraction of. It has no profile either, so its grid is everything it measures, set larger.
 *
 * **This heading does not tick.** It is words, measured to fit beside the map before the launcher
 * draws them, and only a `Chronometer` counts by itself in a widget; the Trail widget's bottom line
 * has the one there is ([TrailWidgetFooter]). So a recording's heading is its clock at the redraw, in
 * whole minutes, and the recording redraws the widget as each minute turns while it captures fixes. The
 * line under it says when the clock started: a figure that stays true between two redraws, as a
 * walk's arrival does. A paused recording is not redrawn by the minute, so it leads with the word
 * Paused, which stays true for as long as the pause lasts, and its title says only what is paused.
 *
 * A value and not a view, so a test can read the words without rendering, and the Glance widget and
 * its Compose preview card draw the same thing.
 */
data class TrailStatsPresentation(
    val title: String,
    val stateGlyph: StateGlyph?,
    val heading: String,
    /** Under the heading, in words; `null` where [chips] says it instead. */
    val detail: String?,
    /** Under the heading as glyphs and figures: a trail's climb and descent, which need no words. */
    val chips: List<FormattedTrailWidgetMetric>,
    val progress: Progress?,
    val lines: List<Line>,
    val grid: List<FormattedTrailWidgetMetric>,
    val profile: TrailStatsProfile?,
    /** A recording's grid is all the large size has under its heading, so it is set larger. */
    val isGridProminent: Boolean,
    /** What TalkBack hears in place of the heading, what stands under it, and the bar. */
    val spokenLead: List<String>
) {
    /** The glyph before the title, for what would otherwise take a line of words. */
    enum class StateGlyph {
        RECORDING,
        PAUSED
    }

    /** How much of the trail is done, as the bar and the figure beside it. */
    data class Progress(val fraction: Double, val percent: String)

    /** One line of the medium size: a glyph and a few words, with what TalkBack reads for them. */
    data class Line(val glyph: LineGlyph, val text: String, val spoken: String)

    /** Which glyph leads a [Line]. */
    enum class LineGlyph {
        CLIMB,
        HEIGHTS,
        DISTANCE
    }

    /** Which of the two a size draws under its heading, and so which one is spoken. */
    enum class Detail {
        GRID,
        LINES
    }

    /**
     * The widget's one accessibility element: the title, the heading, then the figures the size
     * draws, then the temperature.
     */
    fun accessibilityDescription(showing: Detail, weatherSpoken: String?): String {
        val figures = when (showing) {
            Detail.GRID -> grid.map { it.accessibilityPhrase }
            Detail.LINES -> lines.map { it.spoken }
        }
        return (
            listOf(title) + spokenLead + chips.map { it.accessibilityPhrase } + figures +
                listOfNotNull(weatherSpoken)
            )
            .filter { it.isNotBlank() }
            .joinToString(separator = ", ")
    }
}
