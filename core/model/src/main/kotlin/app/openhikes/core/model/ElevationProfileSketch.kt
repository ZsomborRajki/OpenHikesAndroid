package app.openhikes.core.model

/**
 * A route's heights at even steps of its length, each read from the walked piece its step is on,
 * for the Trail Stats widget's elevation profile ([SharedTrailSnapshot.elevationProfileMeters]).
 *
 * A pause, a lift or the jump between two GPX segments has no length ([RouteBoundary]), so the
 * heights either side of one stand at one distance, and the nearest sample to a step beside it can
 * be across it. A step that took that height would draw a slope where the route counts no climb.
 * So each step is read among the samples of its own piece, and the steps a pause arrives at are
 * named in [pauseIndices] for the widget to draw the pieces apart.
 *
 * Enough heights to draw the shape of the climb, not to measure it: the totals beside it are counted
 * over every height and are never read off these.
 *
 * @property meters the heights, or none for a route with no length or no heights.
 * @property pauseIndices the indices into [meters] of the steps a pause arrives at, in order.
 */
data class ElevationProfileSketch(val meters: List<Double>, val pauseIndices: List<Int>) {
    companion object {
        /**
         * How many heights the profile is drawn from. A large widget is some three hundred dp wide, so
         * more would be drawn on top of each other.
         */
        const val SAMPLE_COUNT = 48

        private val EMPTY = ElevationProfileSketch(meters = emptyList(), pauseIndices = emptyList())

        /** Each step is a binary search among the plotted samples: cheap enough to take beside every match. */
        fun of(profile: RouteProfile, count: Int = SAMPLE_COUNT): ElevationProfileSketch {
            val total = profile.totalDistanceMeters
            val samples = profile.samples
            val hasLength = total.isFinite() && total > 0.0
            if (!hasLength || count < 2 || samples.isEmpty()) return EMPTY
            val pauses = profile.pauseDistances
            val runs = runsOf(samples, pauses)
            val meters = ArrayList<Double>(count)
            val pauseIndices = ArrayList<Int>()
            var crossed = 0
            var previousPiece = 0
            for (step in 0 until count) {
                val distance = total * step / (count - 1)
                // A step that stands on a pause is on the piece after it.
                while (crossed < pauses.size && pauses[crossed] <= distance) crossed += 1
                if (step > 0 && crossed != previousPiece) pauseIndices.add(step)
                previousPiece = crossed
                // A piece with no heights of its own takes the nearest there is.
                val run = runs[crossed] ?: samples.indices
                meters.add(samples[nearest(distance, run, samples)].elevationMeters)
            }
            return ElevationProfileSketch(meters = meters, pauseIndices = pauseIndices)
        }

        /**
         * The samples of each walked piece, by how many pauses come before it. A sample standing on a
         * pause is on the piece before it unless it is the one the walk resumed at.
         */
        private fun runsOf(samples: List<ElevationSample>, pauses: List<Double>): Map<Int, IntRange> {
            val runs = HashMap<Int, IntRange>()
            var crossed = 0
            for ((index, sample) in samples.withIndex()) {
                while (crossed < pauses.size && sample.isPast(pauses[crossed])) crossed += 1
                runs[crossed] = (runs[crossed]?.first ?: index)..index
            }
            return runs
        }

        private fun ElevationSample.isPast(pause: Double): Boolean =
            pause < distanceMeters || (pause == distanceMeters && resumesAfterPause)

        /**
         * The sample of [run] nearest [distance]. The samples are in route order, so their distances
         * never decrease.
         */
        private fun nearest(distance: Double, run: IntRange, samples: List<ElevationSample>): Int {
            var low = run.first
            var high = run.last
            while (low < high) {
                val middle = (low + high) / 2
                if (samples[middle].distanceMeters < distance) low = middle + 1 else high = middle
            }
            if (low <= run.first) return low
            val before = distance - samples[low - 1].distanceMeters
            val after = samples[low].distanceMeters - distance
            return if (before <= after) low - 1 else low
        }
    }
}
