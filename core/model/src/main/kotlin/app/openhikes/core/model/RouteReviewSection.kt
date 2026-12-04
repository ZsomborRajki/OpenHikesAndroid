package app.openhikes.core.model

/**
 * Groups the matcher's per-fix legs into reviewable sections a hiker can inspect and toggle
 * between mapped trail, recorded GPS, or alternative trail options in Edit Route.
 */
data class RouteReviewSection(
    val id: Int,
    val kind: Kind,
    val legIndices: List<Int>,
    val matchedPoints: List<RecordingPoint>,
    val rawPoints: List<RecordingPoint>,
    val alternatives: List<TrailMatchAlternative>,
    val trailNames: List<String>,
    val unobservedDurationSeconds: Double? = null,
    val isBridged: Boolean = true
) {
    enum class Kind {
        SNAPPED,
        AMBIGUOUS,
        GAP
    }

    /**
     * Saved default choice requiring no blocking prompt at Stop:
     * ambiguous legs keep GPS measurement, snapped legs keep the matched trail, and gaps keep a
     * bridged trail when available (or GPS straight line otherwise).
     */
    val defaultChoice: TrailRouteChoice
        get() = when (kind) {
            Kind.AMBIGUOUS -> TrailRouteChoice.Gps
            Kind.SNAPPED -> TrailRouteChoice.Matched
            Kind.GAP -> if (isBridged) TrailRouteChoice.Matched else TrailRouteChoice.Gps
        }

    val trailName: String?
        get() = trailNames.minOrNull()

    val matchedDistanceMeters: Double
        get() = distanceOf(matchedPoints)

    val rawDistanceMeters: Double
        get() = distanceOf(rawPoints)

    val availableChoices: List<TrailRouteChoice>
        get() = when (kind) {
            Kind.SNAPPED -> listOf(TrailRouteChoice.Matched, TrailRouteChoice.Gps)
            Kind.AMBIGUOUS -> listOf(TrailRouteChoice.Gps) + alternatives.map { TrailRouteChoice.Alternative(it.id) }
            Kind.GAP -> if (isBridged) {
                listOf(TrailRouteChoice.Matched, TrailRouteChoice.Gps)
            } else {
                listOf(TrailRouteChoice.Gps)
            }
        }

    private class Run {
        val legIndices = ArrayList<Int>()
        val matchedPoints = ArrayList<RecordingPoint>()
        val rawPoints = ArrayList<RecordingPoint>()
        val trailNames = LinkedHashSet<String>()
        var unmovedDistanceMeters: Double = 0.0
            private set
        private var containsMovedLeg: Boolean = false

        val isOpen: Boolean
            get() = legIndices.isNotEmpty()

        fun append(leg: TrailMatchLeg, moved: Boolean) {
            legIndices.add(leg.index)
            matchedPoints.appendJoiningRoute(leg.defaultPoints)
            rawPoints.appendJoiningRoute(leg.rawPoints)
            trailNames.addAll(leg.trailNames)
            if (moved) {
                containsMovedLeg = true
                unmovedDistanceMeters = 0.0
            } else {
                unmovedDistanceMeters += legDistance(leg)
            }
        }

        fun toSectionOrNull(id: Int): RouteReviewSection? {
            if (!containsMovedLeg) return null
            return RouteReviewSection(
                id = id,
                kind = Kind.SNAPPED,
                legIndices = legIndices.toList(),
                matchedPoints = matchedPoints.toList(),
                rawPoints = rawPoints.toList(),
                alternatives = emptyList(),
                trailNames = trailNames.sorted()
            )
        }
    }

    companion object {
        const val MOVED_THRESHOLD_METERS = 1.0
        const val ABSORBED_UNMOVED_DISTANCE_METERS = 100.0

        fun sections(result: TrailMatchResult): List<RouteReviewSection> {
            val sections = ArrayList<RouteReviewSection>()
            var run = Run()

            fun flush() {
                run.toSectionOrNull(sections.size)?.let(sections::add)
                run = Run()
            }

            for (leg in result.legs) {
                when {
                    isPauseLeg(leg) -> flush()
                    leg.alternatives.isNotEmpty() -> {
                        flush()
                        sections.add(
                            RouteReviewSection(
                                id = sections.size,
                                kind = Kind.AMBIGUOUS,
                                legIndices = listOf(leg.index),
                                matchedPoints = leg.defaultPoints,
                                rawPoints = leg.rawPoints,
                                alternatives = leg.alternatives,
                                trailNames = leg.trailNames,
                                unobservedDurationSeconds = leg.unobservedDurationSeconds
                            )
                        )
                    }
                    leg.isInferred -> {
                        flush()
                        sections.add(
                            RouteReviewSection(
                                id = sections.size,
                                kind = Kind.GAP,
                                legIndices = listOf(leg.index),
                                matchedPoints = leg.defaultPoints,
                                rawPoints = leg.rawPoints,
                                alternatives = emptyList(),
                                trailNames = leg.trailNames,
                                unobservedDurationSeconds = leg.unobservedDurationSeconds,
                                isBridged = leg.isBridged
                            )
                        )
                    }
                    legMoved(leg) -> run.append(leg, moved = true)
                    run.isOpen && run.unmovedDistanceMeters + legDistance(leg) <= ABSORBED_UNMOVED_DISTANCE_METERS ->
                        run.append(leg, moved = false)
                    else -> flush()
                }
            }
            flush()
            return sections
        }

        fun defaultLegChoices(sections: List<RouteReviewSection>): Map<Int, TrailRouteChoice> {
            val choices = LinkedHashMap<Int, TrailRouteChoice>()
            for (section in sections) {
                for (legIndex in section.legIndices) {
                    choices[legIndex] = section.defaultChoice
                }
            }
            return choices
        }

        fun legMoved(leg: TrailMatchLeg): Boolean {
            if (leg.rawPoints.isEmpty()) return false
            return pointsMoved(leg.defaultPoints, from = leg.rawPoints)
        }

        /**
         * Single shared predicate deciding whether [points] moved away from recorded [from] fixes.
         */
        fun pointsMoved(points: List<RecordingPoint>, from: List<RecordingPoint>): Boolean = points.size != from.size ||
            points.indices.any { i ->
                RouteGeometry.distanceMeters(points[i].coordinate, from[i].coordinate) > MOVED_THRESHOLD_METERS
            }

        private fun isPauseLeg(leg: TrailMatchLeg): Boolean =
            leg.rawPoints.lastOrNull()?.hasFlag(RecordingPointFlags.RESUMED) == true ||
                leg.defaultPoints.lastOrNull()?.hasFlag(RecordingPointFlags.RESUMED) == true

        private fun legDistance(leg: TrailMatchLeg): Double = distanceOf(leg.rawPoints)

        private fun distanceOf(points: List<RecordingPoint>): Double =
            RouteGeometry.lengthMeters(points.map { it.coordinate })
    }
}
