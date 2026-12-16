package app.openhikes.core.location

import app.openhikes.core.common.RecordingTitle
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.PreparedRecording
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingPoint
import app.openhikes.core.model.RecordingPointFlags
import app.openhikes.core.model.RecordingTrailNames
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteShape
import app.openhikes.core.model.TrailGraph
import app.openhikes.core.model.TrailGraphCorridor
import app.openhikes.core.model.TrailGraphProvider
import app.openhikes.core.model.TrailGraphRegion
import app.openhikes.core.model.TrailGraphSquareGrid
import app.openhikes.core.model.TrailMatchResult
import app.openhikes.core.model.TrailMatcher
import app.openhikes.core.model.sharesBoundaryFix
import kotlin.math.max
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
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
    private val prefetchTracker = RecordingPrefetchTracker(
        runtime = runtime,
        engineMutex = engineMutex,
        trailGraphProvider = trailGraphProvider,
        scope = scope,
        defaultDispatcher = defaultDispatcher
    )

    private var traceGeneration: Long = 0L
    private var liveMatchingJob: Job? = null
    private var liveMatchNeedsRun: Boolean = false

    val isEnabled: Boolean
        get() = trailGraphProvider.isAvailable

    fun reset() {
        cancelLiveMatching(clearWindow = true)
        prefetchTracker.reset()
        committedCoordinates.clear()
        provisionalCoordinates = emptyList()
        trailNames.clear()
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
        prefetchTracker.cancel()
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
            prefetchTracker.prefetchAroundIfNeeded(point.coordinate)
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

    data class TitleSnapshot(
        val startedAtEpochMillis: Long,
        val dominantTrailName: String?,
        val route: List<RouteCoordinate>
    ) {
        fun buildTitle(): String {
            val shape = RouteShape.of(route)
            return RecordingTitle.title(
                city = null,
                trail = dominantTrailName,
                shape = shape,
                startedAtEpochMillis = startedAtEpochMillis
            ) ?: RecordingTitle.defaultTitle(startedAtEpochMillis)
        }
    }

    fun captureTitleSnapshot(
        startedAtEpochMillis: Long,
        distanceMeters: Double,
        route: List<RouteCoordinate>
    ): TitleSnapshot = TitleSnapshot(
        startedAtEpochMillis = startedAtEpochMillis,
        dominantTrailName = trailNames.dominantName(totalMeters = distanceMeters),
        route = route.toList()
    )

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
            prefetchTracker.prefetchCorridorWithinBudget(corridor)
        }
        val runs = walkedRuns(points) + corridor.map(::listOf)
        return if (runs.isEmpty()) {
            null
        } else {
            runCatching { trailGraphProvider.cachedGraphOnlyForRuns(runs) }.getOrNull()
        }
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
        val runs = walkedRuns(points)
        val graph = if (runs.isEmpty()) {
            TrailGraph.Empty
        } else {
            runCatching { trailGraphProvider.cachedGraphOnlyForRuns(runs) }.getOrNull() ?: TrailGraph.Empty
        }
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

    companion object {
        const val LIVE_MATCHING_MAX_POINTS = 20
        const val LIVE_MATCHING_DURATION_MILLIS = 60_000L
        const val GAP_GRAPH_DOWNLOAD_BUDGET_MILLIS = 8_000L

        /**
         * Splits [points] at every resume so the graph is read along what was walked, never across
         * a pause. A run of one fix, as right after a resume, still names the region it lies in:
         * the matcher snaps that fix too.
         */
        internal fun walkedRuns(points: List<RecordingPoint>): List<List<GeoCoordinate>> {
            val runs = ArrayList<List<GeoCoordinate>>()
            val current = ArrayList<GeoCoordinate>()
            for (point in points) {
                if (point.hasFlag(RecordingPointFlags.RESUMED) && current.isNotEmpty()) {
                    runs.add(current.toList())
                    current.clear()
                }
                current.add(point.coordinate)
            }
            if (current.isNotEmpty()) runs.add(current.toList())
            return runs
        }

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

/**
 * Tracks per-square cache state, in-flight deduplication, and exponential retry backoff for
 * speculative live-recording routing-square prefetches, plus interactive Stop-time gap fetches.
 */
internal class RecordingPrefetchTracker(
    private val runtime: RecordingSessionRuntime,
    private val engineMutex: Mutex,
    private val trailGraphProvider: TrailGraphProvider,
    private val scope: CoroutineScope,
    private val defaultDispatcher: CoroutineDispatcher
) {
    private val cachedRegions = HashSet<TrailGraphRegion>()
    private val inFlightRegions = HashSet<TrailGraphRegion>()
    private val failedAttempts = HashMap<TrailGraphRegion, Int>()
    private val retryAfterMonotonicMillis = HashMap<TrailGraphRegion, Long>()
    private val prefetchJobs = ArrayList<Job>()
    private var prefetchGeneration: Long = 0L

    fun reset() {
        cancel()
        cachedRegions.clear()
        failedAttempts.clear()
        retryAfterMonotonicMillis.clear()
    }

    fun cancel() {
        prefetchGeneration += 1L
        for (job in prefetchJobs) job.cancel()
        prefetchJobs.clear()
        inFlightRegions.clear()
    }

    fun prefetchAroundIfNeeded(coordinate: GeoCoordinate) {
        prefetchJobs.removeAll { !it.isActive }
        val pending = collectDueTargets(coordinate)
        if (pending.isEmpty()) return
        val previousJob = prefetchJobs.lastOrNull()
        val expectedGeneration = prefetchGeneration
        val job = scope.launch(defaultDispatcher) {
            previousJob?.join()
            runBatch(pending, expectedGeneration)
        }
        prefetchJobs.add(job)
    }

    suspend fun prefetchCorridorWithinBudget(corridor: List<GeoCoordinate>) {
        val targets = TrailGraphCorridor.regionsCovering(
            covering = corridor,
            maxRegions = TrailGraphCorridor.MAXIMUM_GAP_REGIONS
        ).map { it.toTileAddress().centerCoordinate() }
        if (targets.isEmpty()) return
        withTimeoutOrNull(RecordingLiveTrailMatcher.GAP_GRAPH_DOWNLOAD_BUDGET_MILLIS) {
            withContext(defaultDispatcher) {
                for (target in targets) {
                    try {
                        trailGraphProvider.prefetchAround(target, speculative = false)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        // Partial corridor downloads still match whichever squares landed.
                    }
                }
            }
        }
    }

    private fun collectDueTargets(coordinate: GeoCoordinate): List<Pair<TrailGraphRegion, GeoCoordinate>> {
        val nowMillis = runtime.clock.monotonicMillis()
        val pending = ArrayList<Pair<TrailGraphRegion, GeoCoordinate>>()
        val seen = HashSet<TrailGraphRegion>()
        for (target in listOf(coordinate) + TrailGraphSquareGrid.neighboringRegionCenters(coordinate)) {
            val region = TrailGraphSquareGrid.regionContaining(target)
            if (seen.add(region) && isRegionDue(region, nowMillis)) {
                inFlightRegions.add(region)
                pending.add(region to target)
            }
        }
        return pending
    }

    private fun isRegionDue(region: TrailGraphRegion, nowMillis: Long): Boolean {
        val dueAt = retryAfterMonotonicMillis[region] ?: Long.MIN_VALUE
        return region !in cachedRegions && region !in inFlightRegions && nowMillis >= dueAt
    }

    private suspend fun runBatch(pending: List<Pair<TrailGraphRegion, GeoCoordinate>>, expectedGeneration: Long) {
        var completed = 0
        try {
            while (completed < pending.size) {
                val (region, target) = pending[completed]
                val cached = fetchSpeculativeSquare(target)
                recordOutcome(region = region, cached = cached, expectedGeneration = expectedGeneration)
                completed += 1
            }
        } finally {
            if (completed < pending.size) {
                val remaining = pending.subList(completed, pending.size).map { it.first }
                withContext(NonCancellable) {
                    releaseInFlight(remaining, expectedGeneration)
                }
            }
        }
    }

    private suspend fun fetchSpeculativeSquare(target: GeoCoordinate): Boolean = try {
        trailGraphProvider.prefetchAround(target, speculative = true)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        false
    }

    private suspend fun recordOutcome(region: TrailGraphRegion, cached: Boolean, expectedGeneration: Long) {
        engineMutex.withLock {
            if (prefetchGeneration != expectedGeneration) return@withLock
            inFlightRegions.remove(region)
            if (cached) {
                cachedRegions.add(region)
                failedAttempts.remove(region)
                retryAfterMonotonicMillis.remove(region)
            } else {
                val attempts = (failedAttempts[region] ?: 0) + 1
                failedAttempts[region] = attempts
                retryAfterMonotonicMillis[region] = runtime.clock.monotonicMillis() + retryBackoffMillis(attempts)
            }
        }
    }

    private suspend fun releaseInFlight(regions: List<TrailGraphRegion>, expectedGeneration: Long) {
        engineMutex.withLock {
            if (prefetchGeneration != expectedGeneration) return@withLock
            inFlightRegions.removeAll(regions.toSet())
        }
    }

    companion object {
        const val INITIAL_RETRY_BACKOFF_MILLIS = 10_000L
        const val MAX_RETRY_BACKOFF_MILLIS = 60_000L
        private const val MAX_RETRY_BACKOFF_SHIFT = 3

        internal fun retryBackoffMillis(attempts: Int): Long {
            val shift = (attempts - 1).coerceIn(0, MAX_RETRY_BACKOFF_SHIFT)
            return minOf(INITIAL_RETRY_BACKOFF_MILLIS shl shift, MAX_RETRY_BACKOFF_MILLIS)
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
    val joins = previous != null && sharesBoundaryFix(previous, segment.first())
    if (joins) {
        for (i in 1 until segment.size) target.add(segment[i])
    } else {
        target.addAll(segment)
    }
}
