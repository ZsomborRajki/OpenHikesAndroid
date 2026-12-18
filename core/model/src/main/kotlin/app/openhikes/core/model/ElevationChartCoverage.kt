package app.openhikes.core.model

import kotlin.math.max
import kotlin.math.min

/**
 * The stretches of a route one walk covered, for an elevation graph to tell from the rest.
 *
 * A walk's summary draws the trail's profile as the hike's own screen does and says on it which of
 * the trail was hiked: those stretches in the hike's colour and the rest in a muted gray. It is the
 * bar the summary used to draw under its percentage, laid along the profile, so a stretch left out
 * is seen for the climb it was: a walk that turned round before the climb and one that left out the
 * flat road back filled the same bar.
 *
 * [ranges] are the walk's own ([HikeWalk.coverage]), in meters from the start of the route, which is
 * the graph's x-axis. None draws the whole profile as left out, which is what a walk says of a
 * trail edited since: its stretches were measured along another line.
 */
data class ElevationChartCoverage(val ranges: List<ClosedFloatingPointRange<Double>>) {
    /**
     * One run of the graph, from [startFraction] to [endFraction] of its width, either hiked or not.
     */
    data class Band(val startFraction: Double, val endFraction: Double, val isCovered: Boolean)

    /**
     * Whether the walk covered the point [meters] along the route, which the graph says in colour
     * and its spoken value in words — colour alone would leave two walks over the same share of a
     * trail, one its climb and one its road back, the same graph to a hiker stepping along it.
     */
    fun covers(meters: Double): Boolean = ranges.any { meters in it }

    /**
     * The coverage as bands across a graph [totalMeters] wide, in order and with no gap between
     * them: a covered stretch, and what lies between two, before the first and after the last, left
     * out.
     *
     * The ranges are held to the graph: put in order, one that reaches back over the one before it
     * starts where that one ends, one that runs past the end of the graph stops there, and one left
     * with no width is dropped. Two that meet are one band, so nothing changes colour where nothing
     * changes.
     */
    fun bands(totalMeters: Double): List<Band> {
        if (!(totalMeters > 0.0) || !totalMeters.isFinite()) return emptyList()
        val bands = ArrayList<Band>(ranges.size * 2 + 1)
        var reached = 0.0
        for (range in ranges.sortedBy { it.start }) {
            val start = min(max(range.start / totalMeters, reached), 1.0)
            val end = min(max(range.endInclusive / totalMeters, start), 1.0)
            if (!(end > start)) continue
            if (start > reached) {
                bands.add(Band(startFraction = reached, endFraction = start, isCovered = false))
            }
            val last = bands.lastOrNull()
            if (last != null && last.isCovered && last.endFraction == start) {
                bands[bands.lastIndex] = last.copy(endFraction = end)
            } else {
                bands.add(Band(startFraction = start, endFraction = end, isCovered = true))
            }
            reached = end
        }
        if (reached < 1.0) {
            bands.add(Band(startFraction = reached, endFraction = 1.0, isCovered = false))
        }
        return bands
    }

    companion object {
        /**
         * What the graph of [walk] says it covered along a trail whose current line has [revision]:
         * its stretches while the trail is still the one it was walked along, and none once it is
         * not, because meters along the line that was walked say nothing about this one.
         */
        fun of(walk: HikeWalk, revision: String): ElevationChartCoverage =
            ElevationChartCoverage(if (walk.isAlong(revision)) walk.coverage.ranges else emptyList())
    }
}
