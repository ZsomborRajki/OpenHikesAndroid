package app.openhikes.core.model

/**
 * The trail's heights as a drawing for the share card: the profile fitted into a unit box once, with
 * the stretches the walk covered marked along it, as [WalkShareRouteShape] is the trail's line
 * fitted into a unit square.
 *
 * Drawn from the profile's plotted samples, which are already thinned to what a chart resolves and
 * always keep the true high and low points, so the box's top and bottom are the trail's.
 *
 * @property profile x the share of the trail's length, y 0 at the highest point and 1 at the lowest,
 *   as the card counts. One line per walked run, each of two points or more; nothing across a pause
 *   or a gap between GPX segments.
 * @property walked the covered stretches, as shares of the trail's length.
 */
data class WalkShareElevationShape(
    val profile: List<List<WalkSharePoint>>,
    val walked: List<ClosedFloatingPointRange<Double>>
) {
    /** Nothing to draw: a trail with no heights, or with one. */
    val isEmpty: Boolean
        get() = profile.isEmpty()

    companion object {
        val Empty = WalkShareElevationShape(profile = emptyList(), walked = emptyList())

        /**
         * A climb smaller than this is drawn as level ground rather than stretched to the box's
         * height, where a meter of GPS noise would read as a mountain.
         */
        const val MINIMUM_RELIEF_METERS = 10.0

        private const val MIDDLE = 0.5
        private const val HALF = 2.0

        /**
         * The profile of [samples], the trail's plotted heights in order along [lengthMeters], with
         * [walked] (meters along the same trail, or none for a trail changed since the walk) marked.
         */
        fun fit(
            samples: List<ElevationSample>,
            lengthMeters: Double,
            walked: List<ClosedFloatingPointRange<Double>>
        ): WalkShareElevationShape {
            val heights = samples.filter { it.elevationMeters.isFinite() && it.distanceMeters.isFinite() }
            if (heights.size < 2 || !(lengthMeters > 0.0)) return Empty
            val low = heights.minOf { it.elevationMeters }
            val high = heights.maxOf { it.elevationMeters }
            // Level ground sits on the box's middle line; anything else spans it.
            val relief = maxOf(high - low, MINIMUM_RELIEF_METERS)
            val middle = (high + low) / HALF

            fun fitted(sample: ElevationSample) = WalkSharePoint(
                x = (sample.distanceMeters / lengthMeters).coerceIn(0.0, 1.0),
                y = (MIDDLE - (sample.elevationMeters - middle) / relief).coerceIn(0.0, 1.0)
            )

            // A pause starts a new line: the profile is never joined across it.
            val lines = buildList<MutableList<WalkSharePoint>> {
                add(mutableListOf())
                for (sample in heights) {
                    if (sample.resumesAfterPause && last().isNotEmpty()) add(mutableListOf())
                    last().add(fitted(sample))
                }
            }
            val stretches = walked.mapNotNull { range ->
                val lower = (range.start / lengthMeters).coerceIn(0.0, 1.0)
                val upper = (range.endInclusive / lengthMeters).coerceIn(0.0, 1.0)
                if (upper > lower) lower..upper else null
            }
            return WalkShareElevationShape(profile = lines.filter { it.size > 1 }, walked = stretches)
        }

        /**
         * The profile of [profile]'s heights, the stretches [walk] covered marked along it only when
         * [trailMatchesWalk] confirms the route has not changed since the walk.
         */
        fun fromProfile(profile: RouteProfile?, walk: HikeWalk, trailMatchesWalk: Boolean): WalkShareElevationShape {
            if (profile == null) return Empty
            return fit(
                samples = profile.samples,
                lengthMeters = profile.totalDistanceMeters,
                walked = if (trailMatchesWalk) walk.coverage.ranges else emptyList()
            )
        }
    }
}
