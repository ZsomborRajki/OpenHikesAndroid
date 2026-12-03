package app.openhikes.core.location

import app.openhikes.core.common.RecordingTitle
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.PreparedRecording
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingPoint
import app.openhikes.core.model.RecordingTrailNames
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.RouteShape
import app.openhikes.core.model.TrailGraph
import app.openhikes.core.model.TrailGraphCorridor
import app.openhikes.core.model.TrailGraphProvider
import app.openhikes.core.model.TrailGraphRegion
import app.openhikes.core.model.TrailGraphSquareGrid
import app.openhikes.core.model.TrailMatchResult
import app.openhikes.core.model.TrailMatcher
import kotlin.math.max
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Coordinates sliding-window live trail matching, background routing-square prefetching,
 * dominant trail name tallying, and Stop-time gap-bridging graph loading for recording sessions.
 */
@Suppress("LongParameterList")
internal class RecordingLiveTrailMatcher(
    private val runtime: RecordingSessionRuntime,
    private val engineMutex: Mutex,
    private val trailGraphProvider: TrailGraphProvider,
    private val distanceEvidenceSource: RecordingDistanceEvidenceSource,
    private val scope: CoroutineScope,
    private val defaultDispatcher: CoroutineDispatcher
) {
    private val liveMatchWindow = ArrayList<RecordingPoint>()
    private val committedCoordinates = ArrayList<RouteCoordinate>()
    private var provisionalCoordinates: List<RouteCoordinate> = emptyList()
    private val trailNames = RecordingTrailNames()
    private val prefetchedRegions = HashSet<TrailGraphRegion>()

    private var traceGeneration: Long = 0L
    private var liveMatchingJob: Job? = null
    private var liveMatchNeedsRun: Boolean = false
    private var prefetchJob: Job? = null

    val isEnabled: Boolean
        get() = trailGraphProvider.isAvailable

    fun reset() {
        cancelLiveMatching(clearWindow = true)
        cancelPrefetches()
        committedCoordinates.clear()
        provisionalCoordinates = emptyList()
        trailNames.clear()
        prefetchedRegions.clear()
        traceGeneration += 1L
        runtime.currentTrail = null
        runtime.isCurrentTrailStale = false
        runtime.dominantTrailName = null
    }

    fun cancelLiveMatching(clearWindow: Boolean) {
        liveMatchingJob?.cancel()
        liveMatchingJob = null
        liveMatchNeedsRun = false
        runtime.currentTrail = null
        runtime.isCurrentTrailStale = false
        if (clearWindow) liveMatchWindow.clear()
    }

    fun cancelPrefetches() {
        prefetchJob?.cancel()
        prefetchJob = null
    }

    fun rebuildFromNormalized(points: List<RecordingPoint>) {
        cancelLiveMatching(clearWindow = true)
        traceGeneration += 1L
        committedCoordinates.clear()
        provisionalCoordinates = emptyList()
        if (points.isEmpty()) return

        if (isEnabled) {
            val windowStart = max(0, points.size - LIVE_MATCHING_MAX_POINTS)
            for (i in 0 until windowStart) {
                committedCoordinates.add(points[i].toRouteCoordinate())
            }
            liveMatchWindow.addAll(points.subList(windowStart, points.size))
            provisionalCoordinates = liveMatchWindow.map { it.toRouteCoordinate() }
        } else {
            for (point in points) committedCoordinates.add(point.toRouteCoordinate())
        }
    }

    fun onAcceptedPoint(point: RecordingPoint, distanceDeltaMeters: Double) {
        if (distanceDeltaMeters > 0.0) {
            trailNames.add(meters = distanceDeltaMeters, trailName = runtime.currentTrail?.name)
            runtime.dominantTrailName = trailNames.dominantName(totalMeters = runtime.accumulator.distanceMeters)
        }
        if (isEnabled) {
            liveMatchWindow.add(point)
            provisionalCoordinates = provisionalCoordinates + point.toRouteCoordinate()
            prefetchIfNeeded(point.coordinate)
            scheduleLiveMatching()
        } else {
            committedCoordinates.add(point.toRouteCoordinate())
        }
    }

    fun displayedRoute(rawFallback: List<RouteCoordinate>): List<RouteCoordinate> = when {
        !isEnabled -> rawFallback.toList()
        committedCoordinates.isEmpty() -> provisionalCoordinates.toList()
        provisionalCoordinates.isEmpty() -> committedCoordinates.toList()
        else -> ArrayList<RouteCoordinate>(committedCoordinates.size + provisionalCoordinates.size).apply {
            addAll(committedCoordinates)
            appendJoiningRouteCoordinates(this, provisionalCoordinates)
        }
    }

    fun suggestedTitle(startedAtEpochMillis: Long, distanceMeters: Double, route: List<RouteCoordinate>): String {
        val dominant = trailNames.dominantName(totalMeters = distanceMeters)
        val shape = RouteShape.of(route)
        return RecordingTitle.title(
            city = null,
            trail = dominant,
            shape = shape,
            startedAtEpochMillis = startedAtEpochMillis
        ) ?: RecordingTitle.defaultTitle(startedAtEpochMillis)
    }

    fun suggestedTitleForSave(prepared: PreparedRecording): String? {
        val dominant = trailNames.dominantName(totalMeters = prepared.distanceMeters) ?: prepared.matchedTrailName
        return RecordingTitle.title(
            city = null,
            trail = dominant,
            shape = prepared.shape,
            startedAtEpochMillis = prepared.startedAtEpochMillis
        )
    }

    /**
     * Loads the cached graph covering [points] plus any gap-bridging corridor, downloading missing
     * corridor regions within [GAP_GRAPH_DOWNLOAD_BUDGET_MILLIS] only when the recording has gaps.
     */
    suspend fun loadGraphForSave(points: List<RecordingPoint>): TrailGraph? {
        if (!isEnabled || points.size < 2) return null
        val corridor = TrailGraphCorridor.gapBridgingCoordinates(points)
        if (corridor.isNotEmpty()) {
            prefetchCorridorWithinBudget(corridor)
        }
        val covering = ArrayList<GeoCoordinate>(points.size + corridor.size)
        for (point in points) covering.add(point.coordinate)
        covering.addAll(corridor)
        return runCatching { trailGraphProvider.cachedGraphOnly(covering) }.getOrNull()
    }

    /**
     * Gathers pedometer distance evidence concurrently for every sparse leg in [points].
     */
    suspend fun collectGapDistances(points: List<RecordingPoint>): Map<Int, Double> {
        val sparseLegs = if (points.size <= 1) {
            emptyList()
        } else {
            (1 until points.size).filter { index ->
                TrailMatcher.needsDistanceEvidence(points[index - 1], points[index])
            }
        }
        return if (sparseLegs.isEmpty()) {
            emptyMap()
        } else {
            coroutineScope {
                sparseLegs.map { index ->
                    async(defaultDispatcher) {
                        val distance = runCatching {
                            distanceEvidenceSource.distanceMeters(
                                fromEpochMillis = points[index - 1].timestampEpochMillis,
                                toEpochMillis = points[index].timestampEpochMillis
                            )
                        }.getOrNull()
                        if (distance != null && distance.isFinite() && distance >= 0.0) index to distance else null
                    }
                }.awaitAll().filterNotNull().toMap()
            }
        }
    }

    private fun scheduleLiveMatching() {
        val phase = runtime.stateFlow.value.phase
        val canMatch = (phase == RecordingPhase.WAITING_FOR_FIX || phase == RecordingPhase.RECORDING) &&
            isEnabled &&
            liveMatchWindow.size > 1
        if (!canMatch) {
            runtime.currentTrail = null
            runtime.isCurrentTrailStale = false
            return
        }
        if (liveMatchingJob?.isActive == true) {
            liveMatchNeedsRun = true
            return
        }
        liveMatchNeedsRun = false
        val windowCopy = liveMatchWindow.take(LIVE_MATCHING_MAX_POINTS + 1)
        val retainedStart = liveWindowRetainedStart(windowCopy)
        val expectedSessionId = runtime.stateFlow.value.sessionId
        val expectedGeneration = traceGeneration
        liveMatchingJob = scope.launch {
            runLiveMatch(windowCopy, retainedStart, expectedSessionId, expectedGeneration)
        }
    }

    private suspend fun runLiveMatch(
        points: List<RecordingPoint>,
        retainedStart: Int,
        expectedSessionId: String?,
        expectedGeneration: Long
    ) {
        val graph = runCatching {
            trailGraphProvider.cachedGraphOnly(points.map { it.coordinate })
        }.getOrNull() ?: TrailGraph.Empty
        val match = withContext(defaultDispatcher) {
            TrailMatcher.match(points = points, graph = graph)
        }
        engineMutex.withLock {
            if (runtime.stateFlow.value.sessionId != expectedSessionId || traceGeneration != expectedGeneration) {
                return@withLock
            }
            liveMatchingJob = null
            val phase = runtime.stateFlow.value.phase
            if (phase != RecordingPhase.WAITING_FOR_FIX && phase != RecordingPhase.RECORDING) {
                if (liveMatchNeedsRun) scheduleLiveMatching()
                return@withLock
            }
            applyLiveMatchResult(points, match, retainedStart)
        }
    }

    private fun applyLiveMatchResult(points: List<RecordingPoint>, match: TrailMatchResult, retainedStart: Int) {
        if (!windowMatchesPrefix(liveMatchWindow, points)) {
            scheduleLiveMatching()
            return
        }
        val newerPoints = liveMatchWindow.drop(points.size)
        val retainedPoints = points.subList(retainedStart, points.size).toMutableList()
        val stablePoints: List<RecordingPoint>
        val provisionalPoints: List<RecordingPoint>
        if (retainedStart > 0) {
            val cutoff = points[retainedStart].timestampEpochMillis
            stablePoints = match.points.filter { it.timestampEpochMillis <= cutoff }
            provisionalPoints = match.points.filter { it.timestampEpochMillis >= cutoff }
            match.points.lastOrNull { it.timestampEpochMillis <= cutoff }?.let { retainedPoints[0] = it }
        } else {
            stablePoints = emptyList()
            provisionalPoints = match.points
        }

        appendJoiningRouteCoordinates(committedCoordinates, stablePoints.map { it.toRouteCoordinate() })
        provisionalCoordinates = (provisionalPoints + newerPoints).map { it.toRouteCoordinate() }
        liveMatchWindow.clear()
        liveMatchWindow.addAll(retainedPoints)
        liveMatchWindow.addAll(newerPoints)
        val isCurrent = newerPoints.isEmpty()
        runtime.currentTrail = if (isCurrent) match.currentTrail else (match.currentTrail ?: runtime.currentTrail)
        runtime.isCurrentTrailStale = !isCurrent && runtime.currentTrail != null
        runtime.publishSnapshots()
        if (liveMatchNeedsRun || newerPoints.isNotEmpty()) {
            scheduleLiveMatching()
        }
    }

    private fun prefetchIfNeeded(coordinate: GeoCoordinate) {
        val region = TrailGraphSquareGrid.regionContaining(coordinate)
        if (!prefetchedRegions.add(region)) return
        val targets = listOf(coordinate) + TrailGraphSquareGrid.neighboringRegionCenters(coordinate)
        val previousJob = prefetchJob
        prefetchJob = scope.launch(defaultDispatcher) {
            previousJob?.join()
            for (target in targets) {
                try {
                    trailGraphProvider.prefetchAround(target)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // Best-effort prefetch never interrupts live recording.
                }
            }
        }
    }

    private suspend fun prefetchCorridorWithinBudget(corridor: List<GeoCoordinate>) {
        val targets = TrailGraphCorridor.regionsCovering(
            covering = corridor,
            maxRegions = TrailGraphCorridor.MAXIMUM_GAP_REGIONS
        ).map { it.toTileAddress().centerCoordinate() }
        if (targets.isEmpty()) return
        withTimeoutOrNull(GAP_GRAPH_DOWNLOAD_BUDGET_MILLIS) {
            withContext(defaultDispatcher) {
                for (target in targets) {
                    try {
                        trailGraphProvider.prefetchAround(target)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        // Partial corridor downloads still match whichever squares landed.
                    }
                }
            }
        }
    }

    companion object {
        const val LIVE_MATCHING_MAX_POINTS = 20
        const val LIVE_MATCHING_DURATION_MILLIS = 60_000L
        const val GAP_GRAPH_DOWNLOAD_BUDGET_MILLIS = 8_000L

        internal fun liveWindowRetainedStart(points: List<RecordingPoint>): Int {
            if (points.size <= 2) return 0
            val earliest = points.last().timestampEpochMillis - LIVE_MATCHING_DURATION_MILLIS
            var start = max(0, points.size - LIVE_MATCHING_MAX_POINTS)
            while (start < points.size - 2 && points[start + 1].timestampEpochMillis < earliest) {
                start += 1
            }
            return start
        }
    }
}

private fun windowMatchesPrefix(window: List<RecordingPoint>, points: List<RecordingPoint>): Boolean =
    window.size >= points.size &&
        points.indices.all { idx ->
            val current = window[idx]
            val expected = points[idx]
            current.timestampEpochMillis == expected.timestampEpochMillis &&
                current.latitude == expected.latitude &&
                current.longitude == expected.longitude
        }

private fun appendJoiningRouteCoordinates(target: MutableList<RouteCoordinate>, segment: List<RouteCoordinate>) {
    if (segment.isEmpty()) return
    val previous = target.lastOrNull()
    val first = segment.first()
    val joins = previous != null &&
        RouteGeometry.distanceMeters(previous.coordinate, first.coordinate) <=
        TrailMatchResult.MERGE_THRESHOLD_METERS
    if (joins) {
        for (i in 1 until segment.size) target.add(segment[i])
    } else {
        target.addAll(segment)
    }
}
