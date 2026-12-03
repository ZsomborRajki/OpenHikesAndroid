package app.openhikes.core.data

import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.community.TrailCellFile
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
import app.openhikes.core.model.CuratedTrailOutage
import app.openhikes.core.model.CuratedTrailOutcome
import app.openhikes.core.model.CuratedTrailQuery
import app.openhikes.core.model.CuratedTrailSource
import app.openhikes.core.model.GeoCoordinate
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
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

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
    private val trailsById = ConcurrentHashMap<Long, CuratedTrail>()

    @Volatile
    private var lastAreaTrails: List<CuratedTrail> = emptyList()

    override suspend fun trails(area: CommunitySearchArea, limit: Int): CuratedTrailOutcome = when {
        limit <= 0 -> CuratedTrailOutcome.Trails(emptyList())
        else -> when (val request = CuratedTrailQuery.areaRequest(area)) {
            !is CuratedTrailQuery.AreaRequest.Boxes -> CuratedTrailOutcome.Failed(CuratedTrailOutage.UNAVAILABLE)
            else -> resolveAreaBoxes(area, request, limit)
        }
    }

    private suspend fun resolveAreaBoxes(
        area: CommunitySearchArea,
        boxes: CuratedTrailQuery.AreaRequest.Boxes,
        limit: Int
    ): CuratedTrailOutcome = when (val cellResult = queryFromCells(boxes.boxes, area.center, limit)) {
        is CellSearchResult.Complete -> {
            rememberAreaTrails(cellResult.trails)
            overpassSource.cacheTrails(cellResult.trails)
            CuratedTrailOutcome.Trails(trails = cellResult.trails, isComplete = true)
        }
        is CellSearchResult.Partial -> fallbackOrKeepPartial(area, boxes.allowsOverpass, limit, cellResult)
        is CellSearchResult.Fallback -> fallbackOrFail(area, boxes.allowsOverpass, limit, cellResult.outage)
    }

    override suspend fun trail(relationId: Long): CuratedTrail? = if (relationId <= 0L) {
        null
    } else {
        trailsById[relationId] ?: overpassSource.fetchTrail(relationId)?.also { trailsById[it.relationId] = it }
    }

    override suspend fun trailsMatching(query: String, limit: Int): List<CuratedTrail> {
        val needle = query.trim().lowercase()
        if (needle.isEmpty() || limit <= 0) return emptyList()
        return lastAreaTrails
            .filter { it.title.lowercase().contains(needle) }
            .take(limit)
    }

    override suspend fun cachedTrails(area: CommunitySearchArea, limit: Int): List<CuratedTrail> =
        overpassSource.readCachedTrails(area, limit)

    private suspend fun queryFromCells(
        boxes: List<CuratedTrailBoundingBox>,
        center: GeoCoordinate,
        limit: Int
    ): CellSearchResult {
        val cells = boxes.flatMap(TrailCellGrid::cellsReaching).distinct()
        if (cells.isEmpty() || cells.size > MAX_CELLS_PER_SEARCH) {
            return CellSearchResult.Fallback(CuratedTrailOutage.UNAVAILABLE)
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
        val outage = fetchRemainingCellsInBatches(missing, held)
        val assembled = if (held.isNotEmpty()) {
            withContext(defaultDispatcher) {
                val candidates = TrailCellFile.candidatesIn(held.values, boxes, center)
                CuratedTrailAssembler.drawn(candidates, limit)
            }
        } else {
            emptyList()
        }
        return when {
            outage == null && held.size == cells.size -> CellSearchResult.Complete(assembled)
            held.isNotEmpty() -> CellSearchResult.Partial(assembled, outage ?: CuratedTrailOutage.UNAVAILABLE)
            else -> CellSearchResult.Fallback(outage ?: CuratedTrailOutage.UNAVAILABLE)
        }
    }

    private suspend fun fetchRemainingCellsInBatches(
        missing: List<TrailCell>,
        held: MutableMap<TrailCell, TrailCellFile>
    ): CuratedTrailOutage? {
        var firstOutage: CuratedTrailOutage? = null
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
                TrailCellsBatchAnswer.Uncovered -> CuratedTrailOutage.UNAVAILABLE
                is TrailCellsBatchAnswer.Unreachable -> answer.outage
            }
            if (stopOutage != null) {
                if (firstOutage == null) firstOutage = stopOutage
                break
            }
        }
        return firstOutage
    }

    private suspend fun fallbackOrKeepPartial(
        area: CommunitySearchArea,
        allowsOverpass: Boolean,
        limit: Int,
        partial: CellSearchResult.Partial
    ): CuratedTrailOutcome {
        if (allowsOverpass) {
            val overpass = overpassSource.queryTrails(area, limit)
            if (overpass is CuratedTrailOutcome.Trails && overpass.isComplete) {
                rememberAreaTrails(overpass.trails)
                return overpass
            }
        }
        rememberAreaTrails(partial.trails)
        return CuratedTrailOutcome.Trails(
            trails = partial.trails,
            isComplete = false,
            outage = partial.outage
        )
    }

    private suspend fun fallbackOrFail(
        area: CommunitySearchArea,
        allowsOverpass: Boolean,
        limit: Int,
        cellOutage: CuratedTrailOutage
    ): CuratedTrailOutcome {
        val outcome = if (allowsOverpass) {
            overpassSource.queryTrails(area, limit)
        } else {
            CuratedTrailOutcome.Failed(cellOutage)
        }
        return when (outcome) {
            is CuratedTrailOutcome.Trails -> {
                rememberAreaTrails(outcome.trails)
                outcome
            }
            is CuratedTrailOutcome.Failed -> {
                val cached = overpassSource.readCachedTrails(area, limit)
                if (cached.isNotEmpty()) {
                    rememberAreaTrails(cached)
                    CuratedTrailOutcome.Trails(trails = cached, isComplete = false, outage = outcome.outage)
                } else {
                    lastAreaTrails = emptyList()
                    outcome
                }
            }
        }
    }

    private fun rememberAreaTrails(trails: List<CuratedTrail>) {
        lastAreaTrails = trails
        for (trail in trails) {
            trailsById[trail.relationId] = trail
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

    override suspend fun trail(relationId: Long): CuratedTrail? {
        val config = launchConfigHolder.current.value
        return when (config.communityScenarioName) {
            CommunityScenarios.CURATED, CommunityScenarios.COMMONS, CommunityScenarios.PARTIAL ->
                SEEDED_TRAILS.firstOrNull { it.relationId == relationId }
            null -> if (config.isUiTesting) null else liveSource.trail(relationId)
            else -> null
        }
    }

    override suspend fun trailsMatching(query: String, limit: Int): List<CuratedTrail> {
        val config = launchConfigHolder.current.value
        val needle = query.trim().lowercase()
        if (needle.isEmpty() || limit <= 0) return emptyList()
        return when (config.communityScenarioName) {
            CommunityScenarios.CURATED, CommunityScenarios.COMMONS ->
                SEEDED_TRAILS.filter { it.title.lowercase().contains(needle) }.take(limit)
            CommunityScenarios.PARTIAL ->
                listOf(SEEDED_LOOP).filter { it.title.lowercase().contains(needle) }.take(limit)
            null -> if (config.isUiTesting) emptyList() else liveSource.trailsMatching(query, limit)
            else -> emptyList()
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
            config.communityScenarioName == CommunityScenarios.COMMONS ->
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
        onProgress(CommonsRouteProgress.Picked(seeded.size))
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
