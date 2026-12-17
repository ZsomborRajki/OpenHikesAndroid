package app.openhikes.core.model

import java.util.PriorityQueue
import kotlin.math.abs
import kotlin.math.max

/**
 * Candidate lookup, Yen's k-shortest simple paths, and HMM transition ranking over a
 * [TrailGraphIndex].
 *
 * ## No turn without distance evidence
 *
 * Every pairing of the start edge's and end edge's nodes is routed, so one pairing can walk on to a
 * node and straight back: from a candidate a few meters short of a node, on to it and back to a
 * candidate beside the first. When two fixes scattered either side of the trail put the expected
 * distance nearer twice those meters than nothing, that turn won and the line had a spur nobody
 * walked. Without distance evidence the expected distance is the straight line between the fixes,
 * which favors a turn only through their scatter, so such an option is dropped ([turnNodes]).
 * A pedometer's count can say the hiker walked to a dead end and back between two fixes; a leg
 * with one keeps its turns, as long as no option without a turn also fits the count's error
 * ([rankedOptions]). Beside each turn stands an option shorter by twice the stretch turned
 * on, so dropping turns never leaves a transition without an answer it had a walk for.
 *
 * A turn is told by the two nodes walked between, never by the edge: OpenStreetMap can draw one
 * stretch twice, as two ways over the same two nodes (whatever their tags) or as one way out to a
 * node and back over them, and on to the node along one drawing and back along the other is the
 * same spur. The same pair of nodes is how [TrailForkNetwork] tells one trail from a doubled one.
 * The turn is looked for over every meter walked, to a tolerance of rounding rather than of GPS,
 * so a partial stretch of the start's or end's edge counts even within its fix's accuracy.
 */
object TrailMatcherRouting {
    private const val CANDIDATE_SEARCH_RADIUS_METERS = 50.0
    private const val CANDIDATE_SEARCH_ACCURACY_FACTOR = 3.0
    private const val SIMILARITY_THRESHOLD_FRACTION = 0.15
    private const val COST_EPSILON_METERS = 1e-6
    private const val SPARSE_OPTION_LIMIT = 5
    private const val DENSE_OPTION_LIMIT = 1
    private const val SPARSE_ALTERNATIVE_LIMIT = 2

    private data class Traversal(val edgeIndex: Int, val isForward: Boolean)

    private data class PathOption(
        val distance: Double,
        val coordinates: List<GeoCoordinate>,
        val signature: List<Traversal>,
        val trailNames: List<String>,
        val turns: Boolean = false,
        val turnsMidTrail: Boolean = false
    )

    /**
     * Returns up to [TrailMatcher.MAXIMUM_CANDIDATES_PER_FIX] nearest edge projections for [point],
     * sorted nearest-first.
     */
    fun candidates(index: TrailGraphIndex, point: RecordingPoint): List<TrailMatcherCandidate> {
        val radius = max(
            CANDIDATE_SEARCH_RADIUS_METERS,
            point.horizontalAccuracyMeters * CANDIDATE_SEARCH_ACCURACY_FACTOR
        )
        val farthestFirst = PriorityQueue<TrailMatcherCandidate>(
            TrailMatcher.MAXIMUM_CANDIDATES_PER_FIX + 1,
            reverseOrder()
        )
        index.forEachProjection(point.coordinate, radius) { candidate ->
            farthestFirst.add(candidate)
            if (farthestFirst.size > TrailMatcher.MAXIMUM_CANDIDATES_PER_FIX) {
                farthestFirst.poll()
            }
        }
        return farthestFirst.sorted()
    }

    /**
     * Computes up to [limit] shortest simple node paths from [start] to [end] within [maximumDistance]
     * using Yen's k-shortest-paths algorithm.
     */
    fun pathOptions(
        index: TrailGraphIndex,
        start: Long,
        end: Long,
        maximumDistance: Double,
        limit: Int
    ): List<TrailGraphIndex.NodePath> = YenPathFinder.pathOptions(index, start, end, maximumDistance, limit)

    /**
     * Finds and ranks transitions between [start] and [end] under [parameters].
     */
    fun transition(
        index: TrailGraphIndex,
        start: TrailMatcherCandidate,
        end: TrailMatcherCandidate,
        parameters: TrailMatcherTransitionParameters
    ): TrailMatcherTransition? {
        val ranked = rankedOptions(index, start, end, parameters)
        val best = ranked.firstOrNull() ?: return null
        val margin = computeLikelihoodMargin(ranked, parameters)
        return makeTransitionResult(best, ranked, margin, parameters)
    }

    /**
     * Every option between [start] and [end], best first: all of them, where [transition] keeps
     * only the best and offers [SPARSE_ALTERNATIVE_LIMIT], and with the walks to a dead end and
     * back that [rankedOptions] otherwise drops while a path without a turn fits. Such
     * a walk is no likelier than that path, but no less likely either, so it is a rival to it. A
     * turn on a trail that leads on, back from a junction short of where the trail ends, is no
     * place hikers walk to, and stays out.
     */
    internal fun options(
        index: TrailGraphIndex,
        start: TrailMatcherCandidate,
        end: TrailMatcherCandidate,
        parameters: TrailMatcherTransitionParameters
    ): List<TrailMatcherTransitionAlternative> =
        rankedOptions(index, start, end, parameters, keepTurns = true).map { option ->
            TrailMatcherTransitionAlternative(
                distanceMeters = option.distance,
                coordinates = option.coordinates,
                trailNames = option.trailNames.sorted()
            )
        }

    /**
     * The options between [start] and [end] a leg's evidence leaves eligible, best first. A count
     * with an error can say the hiker walked to a dead end and back only when no path without a
     * turn fits inside that error: a count a little high is far likelier than a walk out a few
     * meters and straight back. So while any option without a turn fits, the turns go, as they do
     * without evidence. A turn back from a node where the trail leads on is never a walk a count
     * can stand for: such a count is as likely a dead end and back somewhere the matcher cannot
     * draw. Exact evidence keeps them all. With [keepTurns], every walk to a dead end and back
     * stays.
     */
    private fun rankedOptions(
        index: TrailGraphIndex,
        start: TrailMatcherCandidate,
        end: TrailMatcherCandidate,
        parameters: TrailMatcherTransitionParameters,
        keepTurns: Boolean = false
    ): List<PathOption> {
        val options = ArrayList<PathOption>()
        val startEdge = index.edges[start.edgeIndex]
        val endEdge = index.edges[end.edgeIndex]
        if (start.edgeIndex == end.edgeIndex) {
            options.add(
                PathOption(
                    distance = abs(end.offsetMeters - start.offsetMeters),
                    coordinates = listOf(start.projectedCoordinate, end.projectedCoordinate),
                    signature = listOf(Traversal(start.edgeIndex, end.offsetMeters >= start.offsetMeters)),
                    trailNames = startEdge.displayName?.let(::listOf).orEmpty()
                )
            )
        }
        collectNodePathOptions(index, start, end, startEdge, endEdge, parameters, options)

        val unique = LinkedHashMap<List<Traversal>, PathOption>()
        for (option in options) {
            if (option.distance <= parameters.maximumDistance) {
                val existing = unique[option.signature]
                if (existing == null || option.distance < existing.distance) {
                    unique[option.signature] = option
                }
            }
        }
        val eligible = when {
            keepTurns -> unique.values.filterNot { it.turnsMidTrail }
            !parameters.hasUncertainEvidence -> unique.values
            else -> {
                val walkable = unique.values.filterNot { it.turnsMidTrail }
                val straightFits = walkable.any { !it.turns && parameters.distanceError(it.distance) == 0.0 }
                if (straightFits) walkable.filterNot { it.turns } else walkable
            }
        }
        return eligible.sortedWith(
            compareBy<PathOption> { parameters.distanceError(it.distance) }
                .thenBy { abs(it.distance - parameters.expectedDistance) }
                .thenBy { it.distance }
        )
    }

    @Suppress("LongParameterList")
    private fun collectNodePathOptions(
        index: TrailGraphIndex,
        start: TrailMatcherCandidate,
        end: TrailMatcherCandidate,
        startEdge: TrailGraphEdge,
        endEdge: TrailGraphEdge,
        parameters: TrailMatcherTransitionParameters,
        out: MutableList<PathOption>
    ) {
        val startEndpoints = index.endpoints(start.edgeIndex, start.offsetMeters, weighted = false)
        val endEndpoints = index.endpoints(end.edgeIndex, end.offsetMeters, weighted = false)
        val optionLimit = if (parameters.isSparse) SPARSE_OPTION_LIMIT else DENSE_OPTION_LIMIT
        for (startEndpoint in startEndpoints) {
            for (endEndpoint in endEndpoints) {
                val available = parameters.maximumDistance - startEndpoint.cost - endEndpoint.cost
                if (available < 0.0) continue
                val paths = YenPathFinder.pathOptions(
                    index = index,
                    start = startEndpoint.nodeId,
                    end = endEndpoint.nodeId,
                    maximumDistance = available,
                    limit = optionLimit
                )
                for (path in paths) {
                    buildPathOption(
                        index = index,
                        start = start,
                        end = end,
                        startEdge = startEdge,
                        endEdge = endEdge,
                        startEndpoint = startEndpoint,
                        endEndpoint = endEndpoint,
                        path = path,
                        parameters = parameters
                    )?.let(out::add)
                }
            }
        }
    }

    @Suppress("LongParameterList")
    private fun buildPathOption(
        index: TrailGraphIndex,
        start: TrailMatcherCandidate,
        end: TrailMatcherCandidate,
        startEdge: TrailGraphEdge,
        endEdge: TrailGraphEdge,
        startEndpoint: TrailGraphIndex.Endpoint,
        endEndpoint: TrailGraphIndex.Endpoint,
        path: TrailGraphIndex.NodePath,
        parameters: TrailMatcherTransitionParameters
    ): PathOption? {
        val rawTraversals = collectTraversals(
            index = index,
            start = start,
            startEndpoint = startEndpoint,
            path = path,
            end = end,
            endEndpoint = endEndpoint,
            startTolerance = COST_EPSILON_METERS,
            endTolerance = COST_EPSILON_METERS
        )
        val turnNodes = turnNodes(index, rawTraversals)
        val turns = turnNodes.isNotEmpty()
        if (turns && !parameters.hasDistanceEvidence) return null

        val coordinates = ArrayList<GeoCoordinate>(path.nodes.size + 2)
        coordinates.add(start.projectedCoordinate)
        for (nodeId in path.nodes) {
            index.nodes[nodeId]?.coordinate?.let(coordinates::add)
        }
        coordinates.add(end.projectedCoordinate)

        val names = LinkedHashSet<String>()
        startEdge.displayName?.let(names::add)
        for (edgeIndex in path.edgeIndices) {
            index.edges[edgeIndex].displayName?.let(names::add)
        }
        endEdge.displayName?.let(names::add)

        return PathOption(
            distance = startEndpoint.cost + path.cost + endEndpoint.cost,
            coordinates = TrailMatcher.deduplicated(coordinates),
            signature = collectTraversals(
                index = index,
                start = start,
                startEndpoint = startEndpoint,
                path = path,
                end = end,
                endEndpoint = endEndpoint,
                startTolerance = parameters.startEndpointTolerance,
                endTolerance = parameters.endEndpointTolerance
            ),
            trailNames = names.toList(),
            turns = turns,
            turnsMidTrail = turnNodes.any { node ->
                index.adjacency[node].orEmpty().distinctBy { it.nodeId }.size > 1
            }
        )
    }

    @Suppress("LongParameterList")
    private fun collectTraversals(
        index: TrailGraphIndex,
        start: TrailMatcherCandidate,
        startEndpoint: TrailGraphIndex.Endpoint,
        path: TrailGraphIndex.NodePath,
        end: TrailMatcherCandidate,
        endEndpoint: TrailGraphIndex.Endpoint,
        startTolerance: Double,
        endTolerance: Double
    ): List<Traversal> {
        val traversals = ArrayList<Traversal>(path.edgeIndices.size + 2)
        if (startEndpoint.cost > startTolerance) {
            val edge = index.edges[start.edgeIndex]
            traversals.add(Traversal(start.edgeIndex, startEndpoint.nodeId == edge.toNodeId))
        }
        for (i in path.edgeIndices.indices) {
            val edgeIndex = path.edgeIndices[i]
            val node = path.nodes[i]
            traversals.add(Traversal(edgeIndex, node == index.edges[edgeIndex].fromNodeId))
        }
        if (endEndpoint.cost > endTolerance) {
            val edge = index.edges[end.edgeIndex]
            traversals.add(Traversal(end.edgeIndex, endEndpoint.nodeId == edge.fromNodeId))
        }
        return traversals
    }

    /**
     * The nodes where [traversals] walks between two nodes and then straight back between them,
     * along the same edge or another drawing over the same two nodes. A loop edge, from a node to
     * itself, turns nowhere.
     */
    private fun turnNodes(index: TrailGraphIndex, traversals: List<Traversal>): List<Long> =
        (1 until traversals.size).mapNotNull { i ->
            val walked = index.edges[traversals[i - 1].edgeIndex]
            val next = index.edges[traversals[i].edgeIndex]
            val walkedTowards = if (traversals[i - 1].isForward) walked.toNodeId else walked.fromNodeId
            val walkedFrom = if (traversals[i - 1].isForward) walked.fromNodeId else walked.toNodeId
            val nextTowards = if (traversals[i].isForward) next.toNodeId else next.fromNodeId
            val nextFrom = if (traversals[i].isForward) next.fromNodeId else next.toNodeId
            val turnsBack = walkedFrom != walkedTowards && nextFrom == walkedTowards && nextTowards == walkedFrom
            walkedTowards.takeIf { turnsBack }
        }

    /**
     * How far the best option leads the runner-up, in log likelihood. Without evidence, options
     * within [SIMILARITY_THRESHOLD_FRACTION] of each other are similarly long and lead nothing.
     * With evidence the lead is how much further the runner-up falls outside the evidence's range
     * than the best: two options inside the range of a step count lead nothing, however far they
     * sit from its reading, because the count cannot tell them apart.
     */
    private fun computeLikelihoodMargin(
        ranked: List<PathOption>,
        parameters: TrailMatcherTransitionParameters
    ): Double {
        if (!parameters.isSparse || ranked.size <= 1) return Double.POSITIVE_INFINITY
        val best = ranked[0]
        val second = ranked[1]
        val bestError = parameters.distanceError(best.distance)
        val nextError = parameters.distanceError(second.distance)
        val similarlyLong = !parameters.hasDistanceEvidence &&
            abs(second.distance - best.distance) <= max(second.distance, best.distance) * SIMILARITY_THRESHOLD_FRACTION
        return if (similarlyLong) {
            0.0
        } else {
            max(0.0, (nextError - bestError) / parameters.beta)
        }
    }

    private fun makeTransitionResult(
        best: PathOption,
        ranked: List<PathOption>,
        likelihoodMargin: Double,
        parameters: TrailMatcherTransitionParameters
    ): TrailMatcherTransition {
        val alternatives = if (parameters.isSparse) {
            ranked.take(SPARSE_ALTERNATIVE_LIMIT).map { option ->
                TrailMatcherTransitionAlternative(
                    distanceMeters = option.distance,
                    coordinates = option.coordinates,
                    trailNames = option.trailNames.sorted()
                )
            }
        } else {
            emptyList()
        }
        return TrailMatcherTransition(
            distanceMeters = best.distance,
            coordinates = best.coordinates,
            likelihoodMargin = likelihoodMargin,
            trailNames = best.trailNames,
            alternatives = alternatives
        )
    }
}

private object YenPathFinder {
    private data class RankedPath(val path: TrailGraphIndex.NodePath) : Comparable<RankedPath> {
        override fun compareTo(other: RankedPath): Int {
            val byCost = path.cost.compareTo(other.path.cost)
            return if (byCost != 0) byCost else compareEdgeLists(path.edgeIndices, other.path.edgeIndices)
        }
    }

    fun pathOptions(
        index: TrailGraphIndex,
        start: Long,
        end: Long,
        maximumDistance: Double,
        limit: Int
    ): List<TrailGraphIndex.NodePath> {
        val first = if (limit > 0) {
            index.shortestPath(from = start, to = end, maximumCost = maximumDistance)
        } else {
            null
        }
        return when {
            first == null -> emptyList()
            limit == 1 || first.nodes.size <= 1 -> listOf(first)
            else -> runYenSearch(index, first, end, maximumDistance, limit)
        }
    }

    private fun runYenSearch(
        index: TrailGraphIndex,
        first: TrailGraphIndex.NodePath,
        end: Long,
        maximumDistance: Double,
        limit: Int
    ): List<TrailGraphIndex.NodePath> {
        val accepted = ArrayList<TrailGraphIndex.NodePath>(limit)
        accepted.add(first)
        val candidateHeap = PriorityQueue<RankedPath>()
        val seenSignatures = HashSet<List<Int>>()
        seenSignatures.add(first.edgeIndices)

        while (accepted.size < limit) {
            val previous = accepted.last()
            for (spurIndex in 0 until (previous.nodes.size - 1)) {
                evaluateSpurCandidate(
                    index = index,
                    previous = previous,
                    spurIndex = spurIndex,
                    end = end,
                    maximumDistance = maximumDistance,
                    accepted = accepted,
                    seenSignatures = seenSignatures,
                    candidateHeap = candidateHeap
                )
            }
            val next = candidateHeap.poll() ?: break
            accepted.add(next.path)
        }
        return accepted
    }

    @Suppress("LongParameterList")
    private fun evaluateSpurCandidate(
        index: TrailGraphIndex,
        previous: TrailGraphIndex.NodePath,
        spurIndex: Int,
        end: Long,
        maximumDistance: Double,
        accepted: List<TrailGraphIndex.NodePath>,
        seenSignatures: MutableSet<List<Int>>,
        candidateHeap: PriorityQueue<RankedPath>
    ) {
        val rootNodes = previous.nodes.subList(0, spurIndex + 1)
        val rootEdges = previous.edgeIndices.subList(0, spurIndex)
        val rootDistance = rootEdges.sumOf { index.costOfEdge(it) }
        val spur = if (rootDistance <= maximumDistance) {
            index.shortestPath(
                from = rootNodes.last(),
                to = end,
                maximumCost = maximumDistance - rootDistance,
                bannedNodes = if (spurIndex > 0) rootNodes.subList(0, spurIndex).toHashSet() else emptySet(),
                bannedEdges = collectBannedSpurEdges(accepted, rootNodes, spurIndex)
            )
        } else {
            null
        } ?: return

        val pathNodes = ArrayList<Long>(spurIndex + spur.nodes.size)
        for (i in 0 until spurIndex) pathNodes.add(rootNodes[i])
        pathNodes.addAll(spur.nodes)
        val isSimple = pathNodes.toHashSet().size == pathNodes.size
        val edgeIndices = ArrayList<Int>(rootEdges.size + spur.edgeIndices.size)
        edgeIndices.addAll(rootEdges)
        edgeIndices.addAll(spur.edgeIndices)
        if (isSimple && seenSignatures.add(edgeIndices)) {
            candidateHeap.add(
                RankedPath(
                    TrailGraphIndex.NodePath(
                        nodes = pathNodes,
                        edgeIndices = edgeIndices,
                        cost = rootDistance + spur.cost
                    )
                )
            )
        }
    }

    private fun collectBannedSpurEdges(
        accepted: List<TrailGraphIndex.NodePath>,
        rootNodes: List<Long>,
        spurIndex: Int
    ): Set<Int> {
        val banned = HashSet<Int>()
        for (path in accepted) {
            if (path.nodes.size > spurIndex && path.nodes.subList(0, spurIndex + 1) == rootNodes) {
                if (spurIndex in path.edgeIndices.indices) {
                    banned.add(path.edgeIndices[spurIndex])
                }
            }
        }
        return banned
    }

    private fun compareEdgeLists(lhs: List<Int>, rhs: List<Int>): Int {
        val shared = minOf(lhs.size, rhs.size)
        for (i in 0 until shared) {
            val diff = lhs[i].compareTo(rhs[i])
            if (diff != 0) return diff
        }
        return lhs.size.compareTo(rhs.size)
    }
}
