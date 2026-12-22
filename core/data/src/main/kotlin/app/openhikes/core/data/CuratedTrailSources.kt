package app.openhikes.core.data

import androidx.collection.LruCache
import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.community.TrailCellFile
import app.openhikes.core.model.CommonsAreaPhotoAnswer
import app.openhikes.core.model.CommonsPhotoCredit
import app.openhikes.core.model.CommonsPhotoLicense
import app.openhikes.core.model.CommonsPhotoSource
import app.openhikes.core.model.CommonsRouteProgress
import app.openhikes.core.model.CommonsTrailPhoto
import app.openhikes.core.model.CommunitySearchArea
import app.openhikes.core.model.CuratedTrail
import app.openhikes.core.model.CuratedTrailAssembler
import app.openhikes.core.model.CuratedTrailBoundingBox
import app.openhikes.core.model.CuratedTrailFacts
import app.openhikes.core.model.CuratedTrailLookup
import app.openhikes.core.model.CuratedTrailOutage
import app.openhikes.core.model.CuratedTrailOutcome
import app.openhikes.core.model.CuratedTrailQuery
import app.openhikes.core.model.CuratedTrailSource
import app.openhikes.core.model.CuratedTrailTitleAnswer
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeNameMatch
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.TrailCell
import app.openhikes.core.model.TrailCellGrid
import app.openhikes.core.model.TrailShape
import app.openhikes.core.model.TrailWaymark
import app.openhikes.core.model.WaymarkColor
import app.openhikes.core.network.HttpCommonsPhotoSource
import app.openhikes.core.network.OverpassCuratedTrailDataSource
import app.openhikes.core.network.TrailCellDataSource
import app.openhikes.core.network.TrailCellsBatchAnswer
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

private fun matchByName(trails: List<CuratedTrail>, query: String, limit: Int): List<CuratedTrail> {
    val queryKey = HikeNameMatch.key(query.trim())
    if (queryKey.isEmpty() || limit <= 0 || trails.isEmpty()) return emptyList()
    return trails
        .filter { trail -> HikeNameMatch.rank(nameKey = HikeNameMatch.key(trail.title), queryKey = queryKey) != null }
        .take(limit)
}

/**
 * Deterministic UI-test scenario names parsed from `ui_test_community` launch extras.
 */
object CommunityScenarios {
    const val CURATED = "curated"
    const val COMMONS = "commons"
    const val EMPTY = "empty"
    const val OFFLINE = "offline"
    const val RATE_LIMITED = "rate_limited"
    const val UNAVAILABLE = "unavailable"
    const val PARTIAL = "partial"
}

/**
 * Offline-first curated OSM hiking trail source:
 * 1. Reads quarter-degree `OHTC` v1 cells from downloaded offline countries first (works offline).
 * 2. Fills missing cells from disk-cached and remote `trails-<build>/11/<col>/<row>.bin` squares.
 * 3. Falls back to Overpass only when squares are uncovered/incomplete and radius <= 40 km.
 * 4. Serves partial downloaded/cached coverage with an explicit outage notice when live data fails.
 */
@Singleton
@Suppress("TooManyFunctions")
internal class OfflineFirstCuratedTrailSource @Inject constructor(
    private val downloadedTrailCells: DownloadedTrailCells,
    private val trailCellDataSource: TrailCellDataSource,
    private val overpassSource: OverpassCuratedTrailDataSource,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher
) : CuratedTrailSource {
    private val areaSearchGeneration = AtomicLong(0L)

    // Serializes each generation check with the write it guards, so a superseded search that passed
    // its check can never land after the newer search's answer.
    private val areaPublicationLock = Any()

    /**
     * Bounded, thread-safe LRU cache keyed by OSM relation ID. Cost is measured in weighted
     * route-point units ([cacheWeight]) so both entry count (at most 100) and retained geometry
     * (strictly under [MAX_CACHED_TRAIL_WEIGHT] points) stay bounded across browsing sessions.
     */
    private val trailsCache = object : LruCache<Long, CuratedTrail>(MAX_CACHED_TRAIL_WEIGHT) {
        override fun sizeOf(key: Long, value: CuratedTrail): Int = cacheWeight(value)
    }

    @Volatile
    private var lastAreaTrails: List<CuratedTrail> = emptyList()

    @Volatile
    private var lastArea: CommunitySearchArea? = null

    /**
     * The latest title answer, held whole (at most the caller's limit) so every ID it returned
     * still opens offline even when its own matches evicted each other from [trailsCache].
     * The next title query replaces it, so it never grows past one answer.
     */
    @Volatile
    private var lastTitleTrails: List<CuratedTrail> = emptyList()

    override suspend fun trails(area: CommunitySearchArea, limit: Int): CuratedTrailOutcome {
        val generation = synchronized(areaPublicationLock) { areaSearchGeneration.incrementAndGet() }
        if (lastArea != area) forgetLastAreaTrails(generation)
        return when {
            limit <= 0 -> {
                forgetLastAreaTrails(generation)
                CuratedTrailOutcome.Trails(emptyList())
            }
            else -> when (val request = CuratedTrailQuery.areaRequest(area)) {
                !is CuratedTrailQuery.AreaRequest.Boxes -> {
                    forgetLastAreaTrails(generation)
                    CuratedTrailOutcome.Failed(CuratedTrailOutage.UNAVAILABLE)
                }
                else -> resolveAreaBoxes(area, request, limit, generation)
            }
        }
    }

    private suspend fun resolveAreaBoxes(
        area: CommunitySearchArea,
        boxes: CuratedTrailQuery.AreaRequest.Boxes,
        limit: Int,
        generation: Long
    ): CuratedTrailOutcome = when (val cellResult = queryFromCells(boxes.boxes, area.center, limit)) {
        is CellSearchResult.Complete -> {
            currentCoroutineContext().ensureActive()
            rememberAreaTrails(area, cellResult.trails, generation)
            overpassSource.cacheTrails(cellResult.trails)
            CuratedTrailOutcome.Trails(trails = cellResult.trails, isComplete = true)
        }
        is CellSearchResult.Partial -> fallbackOrKeepPartial(area, boxes.allowsOverpass, limit, cellResult, generation)
        is CellSearchResult.Fallback -> fallbackOrFail(area, boxes.allowsOverpass, limit, cellResult.outage, generation)
    }

    override suspend fun trail(relationId: Long): CuratedTrailLookup = when {
        relationId <= 0L -> CuratedTrailLookup.NotFound
        else -> cachedOrActiveTrail(relationId)?.let(CuratedTrailLookup::Found)
            ?: resolveTrail(relationId)
    }

    private suspend fun resolveTrail(relationId: Long): CuratedTrailLookup {
        val lookup = overpassSource.fetchTrail(relationId)
        val found = lookup.trailOrNull
        return when {
            found != null && found.hasRoute -> {
                cacheTrail(found)
                lookup
            }
            lookup is CuratedTrailLookup.Failed -> lookup
            else -> {
                // Overpass answered and confirmed nothing drawable: stop offering the listed-only row.
                forgetListedOnly(relationId)
                CuratedTrailLookup.NotFound
            }
        }
    }

    private fun forgetListedOnly(relationId: Long) {
        synchronized(areaPublicationLock) {
            val current = lastAreaTrails
            if (current.any { it.relationId == relationId && !it.hasRoute }) {
                lastAreaTrails = current.filterNot { it.relationId == relationId && !it.hasRoute }
            }
        }
    }

    private fun cachedOrActiveTrail(relationId: Long): CuratedTrail? = trailsCache[relationId]
        ?: (
            lastAreaTrails.firstOrNull { it.relationId == relationId && it.hasRoute }
                ?: lastTitleTrails.firstOrNull { it.relationId == relationId && it.hasRoute }
            )?.also(::cacheTrail)

    override suspend fun trailsMatching(
        query: String,
        area: CommunitySearchArea?,
        limit: Int
    ): CuratedTrailTitleAnswer {
        // Read the last area answer before suspending on squares so a concurrent area browse
        // cannot blend another valley's rows into this answer.
        val offered = matchByName(lastAreaTrails, query, limit)
        val trimmed = query.trim()
        val boxes = area?.let(CuratedTrailQuery::searchBoxes).orEmpty()
        val answer = when {
            trimmed.isEmpty() || limit <= 0 -> CuratedTrailTitleAnswer(emptyList())
            area == null || boxes.isEmpty() -> CuratedTrailTitleAnswer(offered)
            else -> searchNamedInCells(trimmed, area, boxes, offered, limit)
        }
        lastTitleTrails = answer.trails
        return answer
    }

    override suspend fun cachedTrails(area: CommunitySearchArea, limit: Int): List<CuratedTrail> =
        overpassSource.readCachedTrails(area, limit)

    private suspend fun searchNamedInCells(
        query: String,
        area: CommunitySearchArea,
        boxes: List<CuratedTrailBoundingBox>,
        offered: List<CuratedTrail>,
        limit: Int
    ): CuratedTrailTitleAnswer = when (val read = readCellsForBoxes(boxes)) {
        CellReadOutcome.Uncovered -> CuratedTrailTitleAnswer(trails = offered, isMissingSquares = false)
        is CellReadOutcome.Read -> {
            val found = if (read.held.isNotEmpty()) {
                withContext(defaultDispatcher) {
                    val ranked = TrailCellFile.namedCandidatesIn(read.held.values, query, area, boxes)
                    CuratedTrailAssembler.drawnInOrder(ranked.map { it.candidate }, limit)
                }
            } else {
                emptyList()
            }
            for (trail in found) {
                cacheTrail(trail)
            }
            val foundIds = found.mapTo(HashSet(found.size)) { it.relationId }
            val merged = (found + offered.filter { it.relationId !in foundIds }).take(limit)
            CuratedTrailTitleAnswer(
                trails = merged,
                isMissingSquares = !read.isWhole
            )
        }
    }

    private suspend fun queryFromCells(
        boxes: List<CuratedTrailBoundingBox>,
        center: GeoCoordinate,
        limit: Int
    ): CellSearchResult = when (val read = readCellsForBoxes(boxes)) {
        CellReadOutcome.Uncovered -> CellSearchResult.Fallback(CuratedTrailOutage.UNAVAILABLE)
        is CellReadOutcome.Read -> {
            val assembled = if (read.held.isNotEmpty()) {
                withContext(defaultDispatcher) {
                    val candidates = TrailCellFile.candidatesIn(read.held.values, boxes, center)
                    CuratedTrailAssembler.drawn(candidates, limit)
                }
            } else {
                emptyList()
            }
            when {
                read.isWhole -> CellSearchResult.Complete(assembled)
                read.held.isNotEmpty() -> CellSearchResult.Partial(
                    assembled,
                    read.outage ?: CuratedTrailOutage.UNAVAILABLE
                )
                else -> CellSearchResult.Fallback(read.outage ?: CuratedTrailOutage.UNAVAILABLE)
            }
        }
    }

    private suspend fun readCellsForBoxes(boxes: List<CuratedTrailBoundingBox>): CellReadOutcome {
        val cells = boxes.flatMap(TrailCellGrid::cellsReaching).distinct()
        if (cells.isEmpty() || cells.size > MAX_CELLS_PER_SEARCH) {
            return CellReadOutcome.Uncovered
        }
        val held = LinkedHashMap<TrailCell, TrailCellFile>(cells.size)
        val downloaded = downloadedTrailCells.trailCells(cells)
        for ((cell, bytes) in downloaded) {
            val decoded = runCatching { TrailCellFile.decode(bytes) }.getOrNull()
            if (decoded != null) held[cell] = decoded
        }
        val afterCountries = cells.filter { it !in held }
        if (afterCountries.isNotEmpty()) {
            held.putAll(trailCellDataSource.readCachedCells(afterCountries))
        }
        val missing = afterCountries.filter { it !in held }
        val fetchOutcome = fetchRemainingCellsInBatches(missing, held)
        return if (held.isEmpty() && fetchOutcome.wasUncovered) {
            CellReadOutcome.Uncovered
        } else {
            CellReadOutcome.Read(
                held = held,
                neededCount = cells.size,
                outage = fetchOutcome.outage
            )
        }
    }

    private suspend fun fetchRemainingCellsInBatches(
        missing: List<TrailCell>,
        held: MutableMap<TrailCell, TrailCellFile>
    ): BatchFetchOutcome {
        var firstOutage: CuratedTrailOutage? = null
        var wasUncovered = false
        for (batch in missing.chunked(MAX_CELLS_PER_REQUEST)) {
            currentCoroutineContext().ensureActive()
            val stopOutage = when (val answer = trailCellDataSource.readCells(batch)) {
                is TrailCellsBatchAnswer.Complete -> {
                    held.putAll(answer.cells)
                    null
                }
                is TrailCellsBatchAnswer.Partial -> {
                    held.putAll(answer.cells)
                    if (firstOutage == null) firstOutage = answer.outage
                    null
                }
                TrailCellsBatchAnswer.Uncovered -> {
                    wasUncovered = true
                    CuratedTrailOutage.UNAVAILABLE
                }
                is TrailCellsBatchAnswer.Unreachable -> answer.outage
            }
            if (stopOutage != null) {
                if (firstOutage == null) firstOutage = stopOutage
                break
            }
        }
        return BatchFetchOutcome(outage = firstOutage, wasUncovered = wasUncovered)
    }

    private suspend fun fallbackOrKeepPartial(
        area: CommunitySearchArea,
        allowsOverpass: Boolean,
        limit: Int,
        partial: CellSearchResult.Partial,
        generation: Long
    ): CuratedTrailOutcome {
        val overpass = if (allowsOverpass) overpassSource.queryTrails(area, limit) else null
        currentCoroutineContext().ensureActive()
        val outcome = when {
            overpass is CuratedTrailOutcome.Trails && overpass.isComplete -> overpass
            overpass is CuratedTrailOutcome.Trails && overpass.trails.isNotEmpty() ->
                CuratedTrailOutcome.Trails(
                    trails = mergePartialCoverage(partial.trails, overpass.trails, limit),
                    isComplete = false,
                    outage = overpass.outage ?: partial.outage
                )
            else -> CuratedTrailOutcome.Trails(
                trails = partial.trails,
                isComplete = false,
                outage = partial.outage
            )
        }
        rememberAreaTrails(area, outcome.trails, generation)
        return outcome
    }

    private fun mergePartialCoverage(
        downloaded: List<CuratedTrail>,
        overpass: List<CuratedTrail>,
        limit: Int
    ): List<CuratedTrail> {
        val downloadedById = downloaded.associateBy { it.relationId }
        val overpassIds = HashSet<Long>(overpass.size)
        val merged = ArrayList<CuratedTrail>(overpass.size + downloaded.size)
        for (trail in overpass) {
            overpassIds.add(trail.relationId)
            merged.add(if (trail.hasRoute) trail else downloadedById[trail.relationId] ?: trail)
        }
        for (trail in downloaded) {
            if (trail.relationId !in overpassIds) {
                merged.add(trail)
            }
        }
        if (merged.size <= limit) return merged
        // A full page gives drawable rows priority over listed-only ones, so a refused second pass
        // never pushes downloaded routes off the map; kept rows stay in their merged order.
        val drawableKept = minOf(merged.count { it.hasRoute }, limit)
        var drawableLeft = drawableKept
        var listedOnlyLeft = limit - drawableKept
        return merged.filter { trail ->
            if (trail.hasRoute) {
                (drawableLeft > 0).also { kept -> if (kept) drawableLeft-- }
            } else {
                (listedOnlyLeft > 0).also { kept -> if (kept) listedOnlyLeft-- }
            }
        }
    }

    private suspend fun fallbackOrFail(
        area: CommunitySearchArea,
        allowsOverpass: Boolean,
        limit: Int,
        cellOutage: CuratedTrailOutage,
        generation: Long
    ): CuratedTrailOutcome {
        val outcome = if (allowsOverpass) {
            overpassSource.queryTrails(area, limit)
        } else {
            CuratedTrailOutcome.Failed(cellOutage)
        }
        currentCoroutineContext().ensureActive()
        return when (outcome) {
            is CuratedTrailOutcome.Trails -> {
                rememberAreaTrails(area, outcome.trails, generation)
                outcome
            }
            is CuratedTrailOutcome.Failed -> {
                val cached = overpassSource.readCachedTrails(area, limit)
                if (cached.isNotEmpty()) {
                    rememberAreaTrails(area, cached, generation)
                    CuratedTrailOutcome.Trails(trails = cached, isComplete = false, outage = outcome.outage)
                } else {
                    forgetLastAreaTrails(generation)
                    outcome
                }
            }
        }
    }

    private fun rememberAreaTrails(area: CommunitySearchArea, trails: List<CuratedTrail>, generation: Long) {
        synchronized(areaPublicationLock) {
            if (areaSearchGeneration.get() == generation) {
                lastArea = area
                lastAreaTrails = trails.toList()
            }
        }
        for (trail in trails) {
            if (trail.hasRoute) {
                cacheTrail(trail)
            }
        }
    }

    private fun forgetLastAreaTrails(generation: Long) {
        synchronized(areaPublicationLock) {
            if (areaSearchGeneration.get() == generation) {
                lastArea = null
                lastAreaTrails = emptyList()
            }
        }
    }

    private fun cacheTrail(trail: CuratedTrail) {
        if (trail.route.size > MAX_CACHED_TRAIL_POINTS) {
            trailsCache.remove(trail.relationId)
            return
        }
        trailsCache.put(trail.relationId, trail)
    }

    private data class BatchFetchOutcome(val outage: CuratedTrailOutage?, val wasUncovered: Boolean)

    private sealed interface CellReadOutcome {
        data object Uncovered : CellReadOutcome

        data class Read(
            val held: Map<TrailCell, TrailCellFile>,
            val neededCount: Int,
            val outage: CuratedTrailOutage?
        ) : CellReadOutcome {
            val isWhole: Boolean
                get() = outage == null && held.size == neededCount
        }
    }

    private sealed interface CellSearchResult {
        data class Complete(val trails: List<CuratedTrail>) : CellSearchResult

        data class Partial(val trails: List<CuratedTrail>, val outage: CuratedTrailOutage) : CellSearchResult

        data class Fallback(val outage: CuratedTrailOutage) : CellSearchResult
    }

    companion object {
        const val MAX_CELLS_PER_SEARCH = 480
        const val MAX_CELLS_PER_REQUEST = 35

        /**
         * In-memory LRU budget in weighted route-point units. Each cached trail pays
         * [TRAIL_BASE_WEIGHT] plus its route point count, capping retained entries at 100
         * (matching iOS) and retained route geometry strictly below 50,000 points.
         */
        const val MAX_CACHED_TRAIL_WEIGHT = 50_000
        const val TRAIL_BASE_WEIGHT = 500
        const val MAX_CACHED_TRAIL_POINTS = MAX_CACHED_TRAIL_WEIGHT - TRAIL_BASE_WEIGHT

        internal fun cacheWeight(trail: CuratedTrail): Int =
            TRAIL_BASE_WEIGHT + trail.route.size.coerceAtMost(MAX_CACHED_TRAIL_POINTS)
    }
}

/**
 * Production and launch-aware [CuratedTrailSource] returning deterministic Bavarian trail fixtures
 * during debug UI tests without touching Overpass or the tile server.
 */
@Singleton
internal class LaunchAwareCuratedTrailSource @Inject constructor(
    private val liveSource: OfflineFirstCuratedTrailSource,
    private val launchConfigHolder: LaunchConfigHolder
) : CuratedTrailSource {
    override suspend fun trails(area: CommunitySearchArea, limit: Int): CuratedTrailOutcome {
        val config = launchConfigHolder.current.value
        return when (config.communityScenarioName) {
            CommunityScenarios.CURATED, CommunityScenarios.COMMONS ->
                CuratedTrailOutcome.Trails(SEEDED_TRAILS.take(limit.coerceAtLeast(0)), isComplete = true)
            CommunityScenarios.EMPTY -> CuratedTrailOutcome.Trails(emptyList(), isComplete = true)
            CommunityScenarios.OFFLINE -> CuratedTrailOutcome.Failed(CuratedTrailOutage.OFFLINE)
            CommunityScenarios.RATE_LIMITED -> CuratedTrailOutcome.Failed(CuratedTrailOutage.RATE_LIMITED)
            CommunityScenarios.UNAVAILABLE -> CuratedTrailOutcome.Failed(CuratedTrailOutage.UNAVAILABLE)
            CommunityScenarios.PARTIAL -> CuratedTrailOutcome.Trails(
                trails = listOf(SEEDED_LOOP).take(limit.coerceAtLeast(0)),
                isComplete = false,
                outage = CuratedTrailOutage.OFFLINE
            )
            null -> if (config.isUiTesting) {
                CuratedTrailOutcome.Trails(emptyList(), isComplete = true)
            } else {
                liveSource.trails(area, limit)
            }
            else -> CuratedTrailOutcome.Trails(emptyList(), isComplete = true)
        }
    }

    override suspend fun trail(relationId: Long): CuratedTrailLookup {
        val config = launchConfigHolder.current.value
        return when (config.communityScenarioName) {
            CommunityScenarios.CURATED, CommunityScenarios.COMMONS, CommunityScenarios.PARTIAL ->
                SEEDED_TRAILS.firstOrNull { it.relationId == relationId }
                    ?.let(CuratedTrailLookup::Found)
                    ?: CuratedTrailLookup.NotFound
            null -> if (config.isUiTesting) CuratedTrailLookup.NotFound else liveSource.trail(relationId)
            else -> CuratedTrailLookup.NotFound
        }
    }

    override suspend fun trailsMatching(
        query: String,
        area: CommunitySearchArea?,
        limit: Int
    ): CuratedTrailTitleAnswer {
        val config = launchConfigHolder.current.value
        val trimmed = query.trim()
        if (trimmed.isEmpty() || limit <= 0) return CuratedTrailTitleAnswer(emptyList())
        return when (config.communityScenarioName) {
            CommunityScenarios.CURATED, CommunityScenarios.COMMONS -> CuratedTrailTitleAnswer(
                trails = matchByName(SEEDED_TRAILS, trimmed, limit),
                isMissingSquares = false
            )
            CommunityScenarios.PARTIAL -> CuratedTrailTitleAnswer(
                trails = matchByName(listOf(SEEDED_LOOP), trimmed, limit),
                isMissingSquares = true
            )
            null -> if (config.isUiTesting) {
                CuratedTrailTitleAnswer(emptyList())
            } else {
                liveSource.trailsMatching(query, area, limit)
            }
            else -> CuratedTrailTitleAnswer(emptyList())
        }
    }

    override suspend fun cachedTrails(area: CommunitySearchArea, limit: Int): List<CuratedTrail> {
        val config = launchConfigHolder.current.value
        return if (config.isUiTesting || config.communityScenarioName != null) {
            emptyList()
        } else {
            liveSource.cachedTrails(area, limit)
        }
    }

    companion object {
        const val SEEDED_LOOP_RELATION_ID = 4_811_001L
        const val SEEDED_RIDGE_RELATION_ID = 4_811_002L
        private const val BASE_LAT = 47.7215
        private const val BASE_LON = 12.8250
        private const val LOOP_STEP = 0.006

        val SEEDED_LOOP: CuratedTrail = buildSeededLoop()
        val SEEDED_RIDGE: CuratedTrail = buildSeededRidge()
        val SEEDED_TRAILS: List<CuratedTrail> = listOf(SEEDED_LOOP, SEEDED_RIDGE)

        private fun buildSeededLoop(): CuratedTrail {
            val points = listOf(
                RouteCoordinate(BASE_LAT, BASE_LON),
                RouteCoordinate(BASE_LAT + LOOP_STEP, BASE_LON),
                RouteCoordinate(BASE_LAT + LOOP_STEP, BASE_LON + LOOP_STEP),
                RouteCoordinate(BASE_LAT, BASE_LON + LOOP_STEP),
                RouteCoordinate(BASE_LAT, BASE_LON)
            )
            val coords = points.map { it.coordinate }
            return CuratedTrail(
                relationId = SEEDED_LOOP_RELATION_ID,
                title = "Lattenberg Rundweg",
                route = points,
                distanceMeters = RouteGeometry.routeLengthMeters(points),
                trailhead = coords.first(),
                bounds = requireNotNull(CuratedTrailBoundingBox.from(coords)),
                facts = CuratedTrailFacts(
                    waymark = TrailWaymark(color = WaymarkColor.RED, ref = "7"),
                    shape = TrailShape.LOOP,
                    from = "Schwarzbachwacht",
                    to = "Schwarzbachwacht",
                    via = "Steinerne Agnes",
                    operatorName = "Deutscher Alpenverein",
                    websiteUrl = "https://example.org/lattenberg-rundweg"
                ),
                notes = "Schwarzbachwacht – Steinerne Agnes – Schwarzbachwacht"
            )
        }

        private fun buildSeededRidge(): CuratedTrail {
            val points = listOf(
                RouteCoordinate(BASE_LAT - 0.01, BASE_LON + 0.01),
                RouteCoordinate(BASE_LAT - 0.004, BASE_LON + 0.016),
                RouteCoordinate(BASE_LAT + 0.002, BASE_LON + 0.022),
                RouteCoordinate(BASE_LAT + 0.008, BASE_LON + 0.028)
            )
            val coords = points.map { it.coordinate }
            return CuratedTrail(
                relationId = SEEDED_RIDGE_RELATION_ID,
                title = "Schwarzbach Steig",
                route = points,
                distanceMeters = RouteGeometry.routeLengthMeters(points),
                trailhead = coords.first(),
                bounds = requireNotNull(CuratedTrailBoundingBox.from(coords)),
                facts = CuratedTrailFacts(shape = TrailShape.POINT_TO_POINT)
            )
        }
    }
}

/**
 * Production and launch-aware [CommonsPhotoSource] returning deterministic local JPEG fixtures
 * under `communityScenarioName = "commons"` without touching Wikimedia during tests.
 */
@Singleton
internal class LaunchAwareCommonsPhotoSource @Inject constructor(
    private val httpSource: HttpCommonsPhotoSource,
    private val launchConfigHolder: LaunchConfigHolder,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) : CommonsPhotoSource {
    override suspend fun photosAlongRoute(
        route: List<RouteCoordinate>,
        stagingDirectoryPath: String
    ): List<CommonsTrailPhoto> = photosAlongRoute(route, stagingDirectoryPath) {}

    override suspend fun photosAlongRoute(
        route: List<RouteCoordinate>,
        stagingDirectoryPath: String,
        onProgress: suspend (CommonsRouteProgress) -> Unit
    ): List<CommonsTrailPhoto> {
        val config = launchConfigHolder.current.value
        return when {
            config.communityScenarioName == CommunityScenarios.COMMONS || config.seedsHikeCommonsPhotos ->
                seedRoutePhotos(route, File(stagingDirectoryPath), onProgress)
            config.isUiTesting || config.communityScenarioName != null -> emptyList()
            else -> httpSource.photosAlongRoute(route, stagingDirectoryPath, onProgress)
        }
    }

    override suspend fun photosInArea(
        area: CommunitySearchArea,
        stagingDirectoryPath: String
    ): List<CommonsTrailPhoto> {
        val config = launchConfigHolder.current.value
        return when {
            config.communityScenarioName == CommunityScenarios.COMMONS ->
                seedAreaPhotos(area, File(stagingDirectoryPath))
            config.isUiTesting || config.communityScenarioName != null -> emptyList()
            else -> httpSource.photosInArea(area, stagingDirectoryPath)
        }
    }

    override val searchesAreas: Boolean
        get() = launchConfigHolder.current.value.let {
            it.communityScenarioName == CommunityScenarios.COMMONS ||
                (!it.isUiTesting && it.communityScenarioName == null)
        }

    override suspend fun areaPhotos(area: CommunitySearchArea, stagingDirectoryPath: String): CommonsAreaPhotoAnswer {
        val config = launchConfigHolder.current.value
        return when {
            config.communityScenarioName == CommunityScenarios.COMMONS ->
                CommonsAreaPhotoAnswer.Photos(seedAreaPhotos(area, File(stagingDirectoryPath)))
            config.isUiTesting || config.communityScenarioName != null -> CommonsAreaPhotoAnswer.Photos(emptyList())
            else -> httpSource.areaPhotos(area, stagingDirectoryPath)
        }
    }

    override suspend fun downloadPhoto(photo: CommonsTrailPhoto, stagingDirectoryPath: String): CommonsTrailPhoto? {
        val config = launchConfigHolder.current.value
        return when {
            config.communityScenarioName == CommunityScenarios.COMMONS -> withContext(ioDispatcher) {
                val file = writeSeedJpeg(File(stagingDirectoryPath), photo.pageId)
                photo.copy(localFilePath = file.absolutePath)
            }
            config.isUiTesting || config.communityScenarioName != null -> null
            else -> httpSource.downloadPhoto(photo, stagingDirectoryPath)
        }
    }

    private suspend fun seedRoutePhotos(
        route: List<RouteCoordinate>,
        stagingDir: File,
        onProgress: suspend (CommonsRouteProgress) -> Unit
    ): List<CommonsTrailPhoto> {
        if (route.size < 2) return emptyList()
        val seeded = withContext(ioDispatcher) {
            val midIndex = route.size / 2
            val spots = listOf(
                route.first().coordinate,
                route[midIndex].coordinate,
                route.last().coordinate
            )
            spots.mapIndexed { index, coord ->
                val pageId = ROUTE_PAGE_ID_START + index
                val file = writeSeedJpeg(stagingDir, pageId)
                CommonsTrailPhoto(
                    id = CommonsTrailPhoto.idForPage(pageId),
                    pageId = pageId,
                    coordinate = coord,
                    capturedAtEpochMillis = SEED_CAPTURED_MILLIS + index * DAY_MILLIS,
                    thumbnailUrl = "https://upload.wikimedia.org/wikipedia/commons/thumb/seed_$pageId.jpg",
                    credit = CommonsPhotoCredit(
                        author = SEED_AUTHORS[index % SEED_AUTHORS.size],
                        license = CommonsPhotoLicense(
                            name = SEED_LICENSE,
                            url = "https://creativecommons.org/licenses/by-sa/4.0/",
                            sourceUrl = "https://commons.wikimedia.org/wiki/File:Seed_Trail_$pageId.jpg",
                            fileSha1 = "seedsha1_$pageId"
                        )
                    ),
                    localFilePath = file.absolutePath,
                    distanceAlongRouteMeters = index * 500.0
                )
            }
        }
        onProgress(CommonsRouteProgress.Picked(seeded.map { it.copy(localFilePath = null) }))
        for (photo in seeded) {
            onProgress(CommonsRouteProgress.Landed(photo))
        }
        return seeded
    }

    private suspend fun seedAreaPhotos(area: CommunitySearchArea, stagingDir: File): List<CommonsTrailPhoto> =
        withContext(ioDispatcher) {
            val standaloneCoord = GeoCoordinate(
                latitude = area.center.latitude + 0.004,
                longitude = area.center.longitude + 0.004
            )
            val clusterCoord = GeoCoordinate(
                latitude = area.center.latitude - 0.004,
                longitude = area.center.longitude - 0.002
            )
            val specs = listOf(
                Triple(AREA_STANDALONE_PAGE_ID, standaloneCoord, SEED_CAPTURED_MILLIS + 3 * DAY_MILLIS),
                Triple(AREA_CLUSTER_PAGE_ID_START, clusterCoord, SEED_CAPTURED_MILLIS + 2 * DAY_MILLIS),
                Triple(
                    AREA_CLUSTER_PAGE_ID_START + 1,
                    GeoCoordinate(clusterCoord.latitude + 0.00001, clusterCoord.longitude),
                    SEED_CAPTURED_MILLIS + DAY_MILLIS
                ),
                Triple(
                    AREA_CLUSTER_PAGE_ID_START + 2,
                    GeoCoordinate(clusterCoord.latitude, clusterCoord.longitude + 0.00001),
                    SEED_CAPTURED_MILLIS
                )
            )
            specs.mapIndexed { index, (pageId, coord, capturedAt) ->
                val file = writeSeedJpeg(stagingDir, pageId)
                CommonsTrailPhoto(
                    id = CommonsTrailPhoto.idForPage(pageId),
                    pageId = pageId,
                    coordinate = coord,
                    capturedAtEpochMillis = capturedAt,
                    thumbnailUrl = "https://upload.wikimedia.org/wikipedia/commons/thumb/area_$pageId.jpg",
                    credit = CommonsPhotoCredit(
                        author = SEED_AUTHORS[index % SEED_AUTHORS.size],
                        license = CommonsPhotoLicense(
                            name = SEED_LICENSE,
                            url = "https://creativecommons.org/licenses/by-sa/4.0/",
                            sourceUrl = "https://commons.wikimedia.org/wiki/File:Seed_Area_$pageId.jpg",
                            fileSha1 = "areasha1_$pageId"
                        )
                    ),
                    localFilePath = file.absolutePath
                )
            }
        }

    private fun writeSeedJpeg(stagingDir: File, pageId: Int): File {
        if (!stagingDir.exists()) stagingDir.mkdirs()
        val target = File(stagingDir, "commons_$pageId.jpg")
        target.writeBytes(SeededPhotoGenerator.generateJpeg(pageId))
        return target
    }

    companion object {
        const val SEED_FIRST_AUTHOR = "Clara Berg"
        const val SEED_LICENSE = "CC BY-SA 4.0"
        const val AREA_STANDALONE_PAGE_ID = 91_001
        const val AREA_CLUSTER_PAGE_ID_START = 91_100
        private const val ROUTE_PAGE_ID_START = 90_100
        private const val SEED_CAPTURED_MILLIS = 1_720_000_000_000L
        private const val DAY_MILLIS = 86_400_000L
        private val SEED_AUTHORS = listOf("Clara Berg", "Lukas Weber", "Hannah Moser", "Stefan Huber")
    }
}
