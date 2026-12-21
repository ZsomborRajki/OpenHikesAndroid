package app.openhikes.core.model

import kotlin.math.max
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Inclusive `start..endInclusive` index slice into a saved or raw route point list.
 */
@Serializable
data class RouteIndexRange(val start: Int, val endInclusive: Int) {
    fun toIntRange(): IntRange = start..endInclusive

    fun isValidFor(size: Int): Boolean = start >= 0 && endInclusive >= start && endInclusive < size
}

/**
 * One stretch of a saved recording that trail matching moved, bridged, or found ambiguous,
 * persisted inside [RouteAssembly] so Edit Route can toggle its choice later.
 */
@Serializable
data class RouteCheck(
    val id: Int,
    val kind: Kind,
    val savedChoice: Choice,
    val savedRange: RouteIndexRange,
    val rawRange: RouteIndexRange,
    val trailName: String? = null,
    val unobservedSeconds: Double? = null,
    val isBridged: Boolean = true,
    val alternatives: List<Alternative> = emptyList(),
    val choice: Choice = savedChoice,
    val isChecked: Boolean = false
) {
    @Serializable
    enum class Kind {
        @SerialName("ambiguous")
        AMBIGUOUS,

        @SerialName("gap")
        GAP,

        @SerialName("snapped")
        SNAPPED;

        companion object {
            fun from(kind: RouteReviewSection.Kind): Kind = when (kind) {
                RouteReviewSection.Kind.AMBIGUOUS -> AMBIGUOUS
                RouteReviewSection.Kind.GAP -> GAP
                RouteReviewSection.Kind.SNAPPED -> SNAPPED
            }
        }
    }

    @Serializable
    sealed interface Choice {
        @Serializable
        @SerialName("matched")
        data object Matched : Choice

        @Serializable
        @SerialName("gps")
        data object Gps : Choice

        @Serializable
        @SerialName("alternative")
        data class Alternative(val id: Int) : Choice

        companion object {
            fun from(choice: TrailRouteChoice): Choice = when (choice) {
                TrailRouteChoice.Matched -> Matched
                TrailRouteChoice.Gps -> Gps
                is TrailRouteChoice.Alternative -> Alternative(choice.id)
            }
        }
    }

    @Serializable
    data class Alternative(val id: Int, val points: List<RouteCoordinate>, val trailNames: List<String> = emptyList())

    val availableChoices: List<Choice>
        get() = when (kind) {
            Kind.SNAPPED -> listOf(Choice.Matched, Choice.Gps)
            Kind.AMBIGUOUS -> listOf(Choice.Gps) + alternatives.map { Choice.Alternative(it.id) }
            Kind.GAP -> if (isBridged) listOf(Choice.Matched, Choice.Gps) else listOf(Choice.Gps)
        }

    val isQuestion: Boolean
        get() = availableChoices.size > 1
}

/**
 * Reversible assembly plan recording how a matched recording's saved route was composed from
 * kept stretches and reviewable [RouteCheck] stretches.
 */
@Serializable
data class RouteAssembly(val pieces: List<Piece>, val checks: List<RouteCheck>) {
    @Serializable
    sealed interface Piece {
        @Serializable
        @SerialName("check")
        data class Check(val id: Int) : Piece

        @Serializable
        @SerialName("kept")
        data class Kept(val range: RouteIndexRange) : Piece
    }

    /**
     * Rebuilt route under current [checks] answers together with index ranges of each check and piece.
     */
    data class Line(
        val route: List<RouteCoordinate>,
        val checkRanges: Map<Int, RouteIndexRange> = emptyMap(),
        val pieceRanges: List<RouteIndexRange?> = emptyList()
    )

    val uncheckedCount: Int
        get() = checks.count { !it.isChecked }

    val isAsSaved: Boolean
        get() = checks.all { it.choice == it.savedChoice }

    /**
     * Resets every stretch back to its saved default while preserving [RouteCheck.isChecked].
     */
    val asSaved: RouteAssembly
        get() = copy(checks = checks.map { it.copy(choice = it.savedChoice) })

    /**
     * Marks every check as looked at while leaving all current choices intact.
     */
    val looked: RouteAssembly
        get() = copy(checks = checks.map { it.copy(isChecked = true) })

    fun isDrawable(raw: List<RouteCoordinate>): Boolean =
        checks.all { canDraw(choice = it.choice, check = it, raw = raw) }

    /**
     * Whether a saved line of [savedSize] points and a raw trace of [rawSize] still hold every
     * stretch this plan names. Library backup asks it of a hike before writing one and after
     * reading one, so both sides agree on what is whole.
     *
     * A recording keeps its trace only when matching moved the line ([RecordingPreparation]), so a
     * plan can be whole without one: a signal gap away from any trail is a check saved on GPS, and
     * the saved line is that answer. [keptRawSize] is how many points the trace was kept with, `0`
     * for none. It is `null` for a hike or a backup from before the count was stored; there the
     * checks tell. A line that was moved always has a stretch saved on the trail, so a plan saved
     * on GPS throughout never had a trace, and any other plan without one is taken to have lost it.
     * That includes a gap bridged by a trail the fixes were already on, whose line did not move:
     * nothing stored without the count tells it from a lost trace.
     */
    fun isWholeWith(savedSize: Int, rawSize: Int, keptRawSize: Int?): Boolean {
        val savedHolds = pieces.all { it !is Piece.Kept || it.range.isValidFor(savedSize) } &&
            checks.all { it.savedRange.isValidFor(savedSize) }
        val rawHolds = when {
            keptRawSize != null && keptRawSize != rawSize -> false
            rawSize > 0 -> checks.all { it.rawRange.isValidFor(rawSize) }
            else -> keptRawSize == 0 || checks.all { it.savedChoice == RouteCheck.Choice.Gps }
        }
        return savedHolds && rawHolds
    }

    fun line(saved: List<RouteCoordinate>, raw: List<RouteCoordinate>): Line {
        val route = ArrayList<RouteCoordinate>(saved.size)
        val checkRanges = LinkedHashMap<Int, RouteIndexRange>(checks.size)
        val pieceRanges = ArrayList<RouteIndexRange?>(pieces.size)
        val checksById = checks.associateBy { it.id }

        for (piece in pieces) {
            val stretch = when (piece) {
                is Piece.Kept -> slice(saved, piece.range)
                is Piece.Check -> checksById[piece.id]?.let { stretch(it, saved = saved, raw = raw) }.orEmpty()
            }
            val startIndex = route.appendJoiningRoute(stretch)
            val drawn = startIndex?.let { RouteIndexRange(it, route.lastIndex) }
            pieceRanges.add(drawn)
            if (piece is Piece.Check && drawn != null) {
                checkRanges[piece.id] = drawn
            }
        }
        return Line(route = route, checkRanges = checkRanges, pieceRanges = pieceRanges)
    }

    private class Walk {
        val pieces = ArrayList<Piece>()
        val ranges = LinkedHashMap<Int, RouteIndexRange>()
        private var kept: RouteIndexRange? = null
        private var count: Int = 0
        private var last: RecordingPoint? = null

        fun append(points: List<RecordingPoint>, sectionPosition: Int?, sections: List<RouteReviewSection>) {
            val first = points.firstOrNull() ?: return
            val end = points.last()
            val prev = last
            val joins = prev != null && sharesBoundaryFix(prev, first)
            val lower = if (joins) count - 1 else count
            count += points.size - if (joins) 1 else 0
            val range = RouteIndexRange(lower, count - 1)
            last = if (prev != null && joins) joinedTail(prev, points) else end

            if (sectionPosition == null) {
                kept = kept?.let { RouteIndexRange(it.start, range.endInclusive) } ?: range
                return
            }
            closeKept()
            val open = ranges[sectionPosition]
            if (open != null) {
                ranges[sectionPosition] = RouteIndexRange(open.start, range.endInclusive)
            } else {
                ranges[sectionPosition] = range
                pieces.add(Piece.Check(sections[sectionPosition].id))
            }
        }

        fun closeKept() {
            val open = kept ?: return
            pieces.add(Piece.Kept(open))
            kept = null
        }

        private fun joinedTail(prev: RecordingPoint, points: List<RecordingPoint>): RecordingPoint =
            if (points.size > 1 || isResumedAt(prev, points.first())) points.last() else prev
    }

    companion object {
        const val MAXIMUM_ALTERNATIVE_COORDINATES = 1_500
        const val JOIN_METERS = 0.05

        fun saved(
            match: TrailMatchResult,
            sections: List<RouteReviewSection>,
            alternativeBudget: Int = MAXIMUM_ALTERNATIVE_COORDINATES
        ): RouteAssembly? {
            if (sections.isEmpty() || match.legs.isEmpty()) return null
            val walk = walkSavedLegs(match = match, sections = sections)
            val (pieces, checks) = collectChecks(
                sections = sections,
                walk = walk,
                alternativeBudget = alternativeBudget
            )
            return if (checks.isEmpty()) null else RouteAssembly(pieces = pieces, checks = checks)
        }

        private fun walkSavedLegs(match: TrailMatchResult, sections: List<RouteReviewSection>): Walk {
            val sectionOfLeg = HashMap<Int, Int>()
            for ((position, section) in sections.withIndex()) {
                for (legIndex in section.legIndices) sectionOfLeg[legIndex] = position
            }
            val walk = Walk()
            for (leg in match.legs) {
                val position = sectionOfLeg[leg.index]
                val choice = position?.let { sections[it].defaultChoice } ?: TrailRouteChoice.Matched
                walk.append(leg.points(choice), position, sections)
            }
            walk.closeKept()
            return walk
        }

        private fun collectChecks(
            sections: List<RouteReviewSection>,
            walk: Walk,
            alternativeBudget: Int
        ): Pair<List<Piece>, List<RouteCheck>> {
            var remainingBudget = alternativeBudget
            var pieces: List<Piece> = walk.pieces
            val checks = ArrayList<RouteCheck>(sections.size)
            for ((position, section) in sections.withIndex()) {
                val range = walk.ranges[position]
                val firstLeg = section.legIndices.firstOrNull()
                val lastLeg = section.legIndices.lastOrNull()
                if (range != null && firstLeg != null && lastLeg != null) {
                    val (alternatives, updatedBudget) = fitAlternatives(section, remainingBudget)
                    remainingBudget = updatedBudget
                    if (section.kind == RouteReviewSection.Kind.AMBIGUOUS && alternatives.isEmpty()) {
                        pieces = keeping(range = range, inPlaceOfId = section.id, inPieces = pieces)
                    } else {
                        checks.add(
                            RouteCheck(
                                id = section.id,
                                kind = RouteCheck.Kind.from(section.kind),
                                savedChoice = RouteCheck.Choice.from(section.defaultChoice),
                                savedRange = range,
                                rawRange = RouteIndexRange(firstLeg, lastLeg + 1),
                                trailName = section.trailName,
                                unobservedSeconds = section.unobservedDurationSeconds,
                                isBridged = section.isBridged,
                                alternatives = alternatives
                            )
                        )
                    }
                }
            }
            return pieces to checks
        }

        fun canDraw(choice: RouteCheck.Choice, check: RouteCheck, raw: List<RouteCoordinate>): Boolean {
            if (choice == check.savedChoice) return true
            return when (choice) {
                RouteCheck.Choice.Matched -> false
                is RouteCheck.Choice.Alternative ->
                    check.alternatives.any { it.id == choice.id && it.points.isNotEmpty() }
                RouteCheck.Choice.Gps -> check.rawRange.isValidFor(raw.size)
            }
        }

        fun stretch(
            check: RouteCheck,
            saved: List<RouteCoordinate>,
            raw: List<RouteCoordinate>,
            choice: RouteCheck.Choice = check.choice
        ): List<RouteCoordinate> {
            val savedStretch = slice(saved, check.savedRange)
            return if (choice == check.savedChoice || !canDraw(choice, check, raw)) {
                savedStretch
            } else {
                when (choice) {
                    RouteCheck.Choice.Matched -> savedStretch
                    is RouteCheck.Choice.Alternative ->
                        check.alternatives.firstOrNull { it.id == choice.id }?.points ?: savedStretch
                    RouteCheck.Choice.Gps -> gpsStretch(check, raw, savedStretch)
                }
            }
        }

        private fun gpsStretch(
            check: RouteCheck,
            raw: List<RouteCoordinate>,
            fallback: List<RouteCoordinate>
        ): List<RouteCoordinate> {
            val fixes = slice(raw, check.rawRange).toMutableList()
            if (fixes.isEmpty()) return fallback
            if (check.kind == RouteCheck.Kind.GAP && fixes.size > 1) {
                val lastIdx = fixes.lastIndex
                fixes[lastIdx] = fixes[lastIdx].copy(provenance = RouteProvenance.INFERRED)
            }
            return fixes
        }

        internal fun keeping(range: RouteIndexRange, inPlaceOfId: Int, inPieces: List<Piece>): List<Piece> {
            val kept = ArrayList<Piece>(inPieces.size)
            for (piece in inPieces) {
                val next = if (piece is Piece.Check && piece.id == inPlaceOfId) Piece.Kept(range) else piece
                val previous = kept.lastOrNull()
                val joinsPrevious = next is Piece.Kept &&
                    previous is Piece.Kept &&
                    next.range.start <= previous.range.endInclusive + 1
                if (joinsPrevious) {
                    kept[kept.lastIndex] = Piece.Kept(
                        RouteIndexRange(
                            previous.range.start,
                            max(previous.range.endInclusive, next.range.endInclusive)
                        )
                    )
                } else {
                    kept.add(next)
                }
            }
            return kept
        }

        private fun fitAlternatives(section: RouteReviewSection, budget: Int): Pair<List<RouteCheck.Alternative>, Int> {
            var remaining = budget
            val kept = ArrayList<RouteCheck.Alternative>(section.alternatives.size)
            for (alternative in section.alternatives) {
                if (alternative.points.size <= remaining) {
                    remaining -= alternative.points.size
                    kept.add(
                        RouteCheck.Alternative(
                            id = alternative.id,
                            points = alternative.points.map { it.toRouteCoordinate() },
                            trailNames = alternative.trailNames
                        )
                    )
                }
            }
            return kept to remaining
        }

        /**
         * Returns true when [last] and [next] meet at the resumed fix after a pause so the
         * post-pause stretch draws it instead of the preceding paused leg.
         */
        fun isResumedAt(last: RouteCoordinate, next: RouteCoordinate): Boolean =
            last.isPauseBoundary && next.isPauseBoundary

        /**
         * Recording-point overload of [isResumedAt] matching [RecordingPointFlags.RESUMED].
         */
        fun isResumedAt(last: RecordingPoint, next: RecordingPoint): Boolean =
            last.hasFlag(RecordingPointFlags.RESUMED) && next.hasFlag(RecordingPointFlags.RESUMED)

        private fun slice(points: List<RouteCoordinate>, range: RouteIndexRange): List<RouteCoordinate> {
            if (!range.isValidFor(points.size)) return emptyList()
            return points.subList(range.start, range.endInclusive + 1)
        }
    }
}
