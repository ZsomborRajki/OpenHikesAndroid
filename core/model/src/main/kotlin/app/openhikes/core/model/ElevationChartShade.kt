package app.openhikes.core.model

import kotlin.math.max
import kotlin.math.min

/**
 * The colours an elevation graph is drawn in and what they stand for: how steep the trail is with
 * [RouteColoring.ELEVATION], how hard with [RouteColoring.DIFFICULTY]. The two share one scale, so the
 * colours alone do not tell.
 */
data class ElevationChartShading(val coloring: RouteColoring, val shades: List<ElevationChartShade>)

/**
 * One stretch of an elevation graph drawn in a colour of the map's scale.
 *
 * With *Color By* on, a hike's graph draws its profile over the map's own stretches in the map's own
 * colours, so a climb found on one is found on the other. Nothing is measured here: [meters], along
 * the route from its start, are the map's ([RouteShadeStretch.meters]).
 */
data class ElevationChartShade(val meters: ClosedFloatingPointRange<Double>, val shade: RouteShade) {
    /**
     * One run of the graph, from [startFraction] to [endFraction] of its width. No [shade] is a
     * stretch nothing was measured along, which keeps the hike's own colour.
     */
    data class Band(val startFraction: Double, val endFraction: Double, val shade: RouteShade?)

    companion object {
        /**
         * [shades], in route order, as bands across a graph [totalMeters] wide with no gap between
         * them, or none when there is nothing to colour.
         *
         * They are held to the graph: just after an edit they can still be those of the line before.
         * A stretch starts no earlier than the last one ended and stops at the graph's end, one left
         * with no width is dropped, and two that meet in one shade are one band.
         */
        fun bands(shades: List<ElevationChartShade>, totalMeters: Double): List<Band> {
            if (!(totalMeters > 0.0) || !totalMeters.isFinite()) return emptyList()
            val bands = ArrayList<Band>(shades.size * 2 + 1)
            var reached = 0.0
            fun reach(end: Double, shade: RouteShade?) {
                if (!(end > reached)) return
                val last = bands.lastOrNull()
                if (last != null && last.shade == shade) {
                    bands[bands.lastIndex] = last.copy(endFraction = end)
                } else {
                    bands.add(Band(startFraction = reached, endFraction = end, shade = shade))
                }
                reached = end
            }
            for (stretch in shades) {
                val start = min(max(stretch.meters.start / totalMeters, reached), 1.0)
                val end = min(stretch.meters.endInclusive / totalMeters, 1.0)
                if (!(end > start)) continue
                reach(start, shade = null)
                reach(end, stretch.shade)
            }
            reach(1.0, shade = null)
            return if (bands.any { it.shade != null }) bands else emptyList()
        }

        /** The shade of [bands] at [fraction] of the graph's width; where two meet, the one that begins. */
        fun shadeAt(bands: List<Band>, fraction: Double): RouteShade? =
            bands.lastOrNull { it.startFraction <= fraction }?.shade
    }
}
