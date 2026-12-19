package app.openhikes.core.model

/**
 * What OpenStreetMap knows about the trail underfoot right now during live recording.
 *
 * The name comes from the last confidently matched leg (the trail as a whole), while surface and
 * SAC difficulty come from the single edge under the final fix so ground tags are never averaged
 * across multiple ways.
 */
data class RecordingTrailContext(
    val name: String? = null,
    val surface: TrailSurface = TrailSurface.UNKNOWN,
    val difficulty: TrailDifficulty = TrailDifficulty.UNKNOWN
) {
    /**
     * `true` when there is neither a trail name nor any surveyed surface/difficulty tag to display.
     */
    val isEmpty: Boolean
        get() = name == null && !difficulty.isSurveyed && !surface.isSurveyed

    companion object {
        fun fromEdge(name: String?, edge: TrailGraphEdge): RecordingTrailContext = RecordingTrailContext(
            name = name,
            surface = TrailSurface.fromEdge(edge),
            difficulty = TrailDifficulty.fromEdge(edge)
        )
    }
}

/**
 * Meter-weighted running tally of named OSM trails followed during a recording, determining
 * whether one dominant trail has covered enough of the walk to suggest its title.
 */
class RecordingTrailNames {
    private val mutableMetersByName = LinkedHashMap<String, Double>()

    val metersByName: Map<String, Double>
        get() = mutableMetersByName

    fun add(meters: Double, trailName: String?) {
        if (trailName.isNullOrBlank() || !meters.isFinite() || meters <= 0.0) return
        mutableMetersByName[trailName] = (mutableMetersByName[trailName] ?: 0.0) + meters
    }

    /**
     * Returns the trail covering at least [floor] of [totalMeters], breaking exact meter ties
     * alphabetically (matching [TrailMatcher.match]'s dominant trail tie-break).
     */
    fun dominantName(totalMeters: Double, floor: Double = COVERAGE_FLOOR): String? {
        val validTotal = totalMeters.isFinite() && totalMeters > 0.0
        val leader = if (validTotal) {
            mutableMetersByName.entries.maxWithOrNull(
                compareBy<Map.Entry<String, Double>> { it.value }
                    .thenByDescending { it.key }
            )
        } else {
            null
        }
        return leader?.takeIf { it.value / totalMeters >= floor }?.key
    }

    fun clear() {
        mutableMetersByName.clear()
    }

    companion object {
        const val COVERAGE_FLOOR = 0.5
    }
}

/**
 * Projection of a GPS fix onto one OSM [TrailGraphEdge].
 */
data class TrailMatcherCandidate(
    val edgeIndex: Int,
    val projectedCoordinate: GeoCoordinate,
    val offsetMeters: Double,
    val offRouteMeters: Double
) : Comparable<TrailMatcherCandidate> {
    override fun compareTo(other: TrailMatcherCandidate): Int = when {
        offRouteMeters != other.offRouteMeters -> offRouteMeters.compareTo(other.offRouteMeters)
        else -> edgeIndex.compareTo(other.edgeIndex)
    }
}

/**
 * Ranked alternative graph path between two candidate projections on a sparse or declined leg.
 */
data class TrailMatcherTransitionAlternative(
    val distanceMeters: Double,
    val coordinates: List<GeoCoordinate>,
    val trailNames: List<String>
)

/**
 * Best graph transition between two consecutive candidate projections plus its likelihood margin
 * and any ranked alternatives.
 */
data class TrailMatcherTransition(
    val distanceMeters: Double,
    val coordinates: List<GeoCoordinate>,
    val likelihoodMargin: Double,
    val trailNames: List<String>,
    val alternatives: List<TrailMatcherTransitionAlternative>
)

/**
 * How far the hiker walked across one sparse leg, by a measure other than GPS, and how sure that
 * measure is: the walked distance lies between [minimumMeters] and [maximumMeters], and
 * [distanceMeters] is the measure's own reading.
 *
 * An [exact] distance (both bounds equal to the reading) is taken at its word, as the matcher
 * always has. A range is what a step count gives ([StepDistanceEvidence]): [TrailMatcher] settles
 * a fork with it only when no more than one of the paths fits inside it, and keeps a walk to a
 * dead end and back only when no path without one fits.
 *
 * [wideMinimumMeters]..[wideMaximumMeters] is where the walked distance lies if the measure is
 * wrong by more than it states: for a step count, by twice its stated error. Evidence for a leg
 * GPS alone settles acts only when it rules GPS's path out across this wider range; otherwise it
 * is dropped and GPS alone's save stands ([TrailMatcherLegs.evidenceThatActs]).
 */
data class GapDistanceEvidence(
    val distanceMeters: Double,
    val minimumMeters: Double,
    val maximumMeters: Double,
    val wideMinimumMeters: Double = minimumMeters,
    val wideMaximumMeters: Double = maximumMeters
) {
    init {
        require(minimumMeters.isFinite() && maximumMeters.isFinite() && distanceMeters.isFinite())
        require(wideMinimumMeters.isFinite() && wideMaximumMeters.isFinite())
        require(minimumMeters in 0.0..distanceMeters && distanceMeters <= maximumMeters)
        require(wideMinimumMeters in 0.0..minimumMeters && maximumMeters <= wideMaximumMeters)
    }

    val isExact: Boolean get() = minimumMeters == maximumMeters

    /** This evidence read across its wide range, as though that were the range it stated. */
    fun widened(): GapDistanceEvidence =
        GapDistanceEvidence(distanceMeters, wideMinimumMeters, wideMaximumMeters, wideMinimumMeters, wideMaximumMeters)

    companion object {
        fun exact(meters: Double): GapDistanceEvidence = GapDistanceEvidence(meters, meters, meters)
    }
}

/**
 * Parameters governing routing search ceiling and transition likelihood scoring for one leg.
 *
 * [expectedMinimum]..[expectedMaximum] is the range of walked distances the leg's evidence allows;
 * without evidence, or with exact evidence, both equal [expectedDistance].
 */
data class TrailMatcherTransitionParameters(
    val expectedDistance: Double,
    val maximumDistance: Double,
    val beta: Double,
    val isSparse: Boolean,
    val hasDistanceEvidence: Boolean,
    val startEndpointTolerance: Double,
    val endEndpointTolerance: Double,
    val expectedMinimum: Double = expectedDistance,
    val expectedMaximum: Double = expectedDistance
) {
    /** Whether the evidence is a range rather than an exact distance. */
    val hasUncertainEvidence: Boolean get() = hasDistanceEvidence && expectedMaximum > expectedMinimum

    /**
     * Whether [meters] lies within the range of ranged evidence; always, without one. When no
     * path does, the hiker walked one the matcher cannot draw (a loop, or a detour in the middle
     * of the gap), and the path nearest the range is a guess.
     */
    fun fitsUncertainEvidence(meters: Double): Boolean = !hasUncertainEvidence || distanceError(meters) == 0.0

    /**
     * How far [meters] falls outside the expected range: zero inside it, and the plain difference
     * from [expectedDistance] when the range is a single distance.
     */
    fun distanceError(meters: Double): Double = if (expectedMaximum > expectedMinimum) {
        maxOf(0.0, expectedMinimum - meters, meters - expectedMaximum)
    } else {
        kotlin.math.abs(meters - expectedDistance)
    }
}

/**
 * One reviewable alternative geometry across an ambiguous leg.
 */
data class TrailMatchAlternative(
    val id: Int,
    val points: List<RecordingPoint>,
    val distanceMeters: Double,
    val trailNames: List<String>
)

/**
 * Ambiguous leg offering one or more plausible mapped trails alongside the default geometry.
 */
data class TrailMatchAmbiguity(
    val id: Int,
    val defaultPoints: List<RecordingPoint>,
    val alternatives: List<TrailMatchAlternative>
)

/**
 * How a matched leg of a recorded route is drawn.
 */
sealed interface TrailRouteChoice {
    data object Matched : TrailRouteChoice

    data object Gps : TrailRouteChoice

    data class Alternative(val id: Int) : TrailRouteChoice
}

/**
 * Complete reviewable record of one leg between consecutive recorded fixes.
 */
data class TrailMatchLeg(
    val index: Int,
    val defaultPoints: List<RecordingPoint>,
    val rawPoints: List<RecordingPoint>,
    val alternatives: List<TrailMatchAlternative>,
    val trailNames: List<String>,
    val isInferred: Boolean = false,
    val unobservedDurationSeconds: Double? = null,
    val isBridged: Boolean = false
) {
    fun points(choice: TrailRouteChoice): List<RecordingPoint> = when (choice) {
        TrailRouteChoice.Matched -> defaultPoints
        TrailRouteChoice.Gps -> rawPoints.ifEmpty { defaultPoints }
        is TrailRouteChoice.Alternative ->
            alternatives.firstOrNull { it.id == choice.id }?.points ?: defaultPoints
    }
}

/**
 * Output of running HMM map matching ([TrailMatcher.match]) over a sequence of recorded fixes.
 */
data class TrailMatchResult(
    val points: List<RecordingPoint>,
    val matchedLegCount: Int,
    val ambiguousLegCount: Int,
    val matchedTrailName: String?,
    val currentTrail: RecordingTrailContext?,
    val didMoveRoute: Boolean,
    val ambiguities: List<TrailMatchAmbiguity>,
    val legs: List<TrailMatchLeg>
) {
    /**
     * Rebuilds the matched point sequence applying per-leg choices; unspecified legs retain
     * [TrailRouteChoice.Matched].
     */
    fun points(resolving: Map<Int, TrailRouteChoice>): List<RecordingPoint> {
        if (legs.isEmpty()) return points
        val output = ArrayList<RecordingPoint>(points.size)
        for (leg in legs) {
            output.appendJoiningRoute(leg.points(resolving[leg.index] ?: TrailRouteChoice.Matched))
        }
        return output
    }

    companion object {
        const val MERGE_THRESHOLD_METERS = 0.05
    }
}

/**
 * Returns true when [first] represents the same shared fix as [previous] across adjacent legs or
 * assembly pieces — either by matching timestamp (including Trail ↔ GPS joins whose coordinates
 * differ) or by matching coordinate with identical pause flag.
 */
fun sharesBoundaryFix(previous: RecordingPoint, first: RecordingPoint): Boolean {
    val sameTimestamp = previous.timestampEpochMillis == first.timestampEpochMillis
    val sameCoordinate = previous.hasFlag(RecordingPointFlags.RESUMED) == first.hasFlag(RecordingPointFlags.RESUMED) &&
        RouteGeometry.distanceMeters(previous.coordinate, first.coordinate) <= TrailMatchResult.MERGE_THRESHOLD_METERS
    return sameTimestamp || sameCoordinate
}

/**
 * Returns true when [first] represents the same shared fix as [previous] across adjacent route
 * stretches — either by matching non-null timestamp or by matching coordinate with identical pause flag.
 */
fun sharesBoundaryFix(previous: RouteCoordinate, first: RouteCoordinate): Boolean {
    val sameTimestamp = previous.timestampEpochMillis != null &&
        previous.timestampEpochMillis == first.timestampEpochMillis
    val sameCoordinate = previous.isPauseBoundary == first.isPauseBoundary &&
        RouteGeometry.distanceMeters(previous.coordinate, first.coordinate) <= TrailMatchResult.MERGE_THRESHOLD_METERS
    return sameTimestamp || sameCoordinate
}

/**
 * Appends [segment] to this mutable route, omitting its leading point when it represents the same
 * shared fix as the current tail (and replacing the tail when both mark the resumed fix after a
 * pause so the post-pause stretch draws it).
 */
fun MutableList<RecordingPoint>.appendJoiningRoute(segment: List<RecordingPoint>) {
    val first = segment.firstOrNull() ?: return
    val previous = lastOrNull()
    val joins = previous != null && sharesBoundaryFix(previous, first)
    if (joins) {
        if (RouteAssembly.isResumedAt(previous, first)) {
            this[lastIndex] = first
        }
        for (i in 1 until segment.size) add(segment[i])
    } else {
        addAll(segment)
    }
}

/**
 * Appends [segment] to this mutable coordinate route using the same shared-fix and resumed-fix
 * join rules, returning the starting index of [segment] or `null` when empty.
 */
fun MutableList<RouteCoordinate>.appendJoiningRoute(segment: List<RouteCoordinate>): Int? {
    val first = segment.firstOrNull() ?: return null
    val previous = lastOrNull()
    val joins = previous != null && sharesBoundaryFix(previous, first)
    if (joins) {
        if (RouteAssembly.isResumedAt(previous, first)) {
            this[lastIndex] = first
        }
        for (i in 1 until segment.size) add(segment[i])
    } else {
        addAll(segment)
    }
    return size - segment.size
}
