package app.openhikes.core.data

import android.content.Context
import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.model.AssembledTrailGraph
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.LineForks
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.RouteStretchRouter
import app.openhikes.core.model.RoutedStretchWay
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.model.TrailForks
import app.openhikes.core.model.TrailGraph
import app.openhikes.core.model.TrailGraphCorridor
import app.openhikes.core.model.TrailGraphIndex
import app.openhikes.core.model.TrailGraphLegRouter
import app.openhikes.core.model.TrailGraphProvider
import app.openhikes.core.model.TrailGraphRegion
import app.openhikes.core.model.TrailGraphSquareGrid
import app.openhikes.core.model.TrailLegAnswerCache
import app.openhikes.core.model.TrailLegEnds
import app.openhikes.core.model.TrailLegGap
import app.openhikes.core.model.TrailLegOutage
import app.openhikes.core.model.TrailLegRoute
import app.openhikes.core.model.TrailLegRouter
import app.openhikes.core.model.TrailLegSnap
import app.openhikes.core.model.TrailTravelMode
import app.openhikes.core.network.RoutingGraphSquareDataSource
import app.openhikes.core.network.RoutingSquareReadResult
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

/**
 * Loads bundled JSON [TrailGraph] fixtures from `assets/fixtures/` during debug UI tests.
 */
interface BundledTrailGraphFixtureSource {
    suspend fun loadFixture(fixtureName: String): TrailGraph?
}

@Singleton
internal class AssetBundledTrailGraphFixtureSource @Inject constructor(
    @ApplicationContext private val context: Context,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) : BundledTrailGraphFixtureSource {
    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun loadFixture(fixtureName: String): TrailGraph? = withContext(ioDispatcher) {
        val sanitized = fixtureName.trim()
        val hasUnsafePath = sanitized.contains("..") || sanitized.any { it == '/' || it == '\\' }
        if (sanitized.isEmpty() || hasUnsafePath) return@withContext null
        runCatching {
            val raw = context.assets.open("fixtures/$sanitized.json").use { it.readBytes().decodeToString() }
            json.decodeFromString(TrailGraph.serializer(), raw)
        }.getOrNull()
    }
}

/**
 * Assembles OSM trail graphs covering a corridor from either a bundled test fixture or pre-built
 * z12 routing squares, read from downloaded offline areas before the cache and `tiles.openhikes.app`.
 *
 * Merging the squares is switched to [defaultDispatcher] here, so a caller may ask from the main
 * thread: twelve squares around Berchtesgaden hold 185,000 nodes and 190,000 edges, each put in a map
 * and then sorted. Every call merges into a builder of its own, so legs asked for at the same time
 * share nothing that changes. A caller that leaves ends its merge at the next square, and gets a
 * cancellation, never a graph.
 */
@Singleton
internal class ArchiveTrailGraphProvider @Inject constructor(
    private val routingSquareDataSource: RoutingGraphSquareDataSource,
    private val bundledFixtureSource: BundledTrailGraphFixtureSource,
    private val launchConfigHolder: LaunchConfigHolder,
    private val offlineArchives: OfflineTileArchiveSource,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher
) : TrailGraphProvider {
    /** Downloaded areas answer before the cache and the server, so their changes change the graph. */
    override val coverageRevision: Long
        get() = offlineArchives.archiveRevision.value

    private val fixtureMutex = Mutex()
    private var cachedFixtureName: String? = null
    private var cachedFixtureGraph: TrailGraph? = null

    override val isAvailable: Boolean
        get() {
            val config = launchConfigHolder.current.value
            return !config.keepsTrailGraphDormant || config.trailGraphFixtureName != null
        }

    override suspend fun assembledGraph(covering: List<GeoCoordinate>): AssembledTrailGraph =
        assembledGraphForRuns(runs = listOf(covering), marginMeters = 0.0)

    override suspend fun assembledGraphForRuns(
        runs: List<List<GeoCoordinate>>,
        marginMeters: Double
    ): AssembledTrailGraph {
        val config = launchConfigHolder.current.value
        val fixtureName = config.trailGraphFixtureName
        return when {
            fixtureName != null -> AssembledTrailGraph(
                graph = loadFixture(fixtureName),
                outage = null,
                isComplete = true
            )
            config.keepsTrailGraphDormant -> AssembledTrailGraph(graph = null, outage = null, isComplete = false)
            else -> assembleFromNetworkSquares(runs, marginMeters)
        }
    }

    override suspend fun cachedGraphOnly(covering: List<GeoCoordinate>): TrailGraph? =
        cachedGraphOnlyForRuns(runs = listOf(covering), marginMeters = 0.0)

    override suspend fun cachedGraphOnlyForRuns(runs: List<List<GeoCoordinate>>, marginMeters: Double): TrailGraph? {
        val config = launchConfigHolder.current.value
        val fixtureName = config.trailGraphFixtureName
        return when {
            fixtureName != null -> loadFixture(fixtureName)
            config.keepsTrailGraphDormant -> null
            else -> assembleCachedOnly(runs, marginMeters)
        }
    }

    override suspend fun prefetchAround(coordinate: GeoCoordinate, speculative: Boolean): Boolean {
        val config = launchConfigHolder.current.value
        return when {
            config.trailGraphFixtureName != null -> true
            config.keepsTrailGraphDormant -> false
            else -> {
                val region = TrailGraphSquareGrid.regionContaining(coordinate)
                val cached = routingSquareDataSource.readCachedRegion(region) != null
                val purpose = if (speculative) TileNetworkPurpose.SPECULATIVE else TileNetworkPurpose.INTERACTIVE
                cached || routingSquareDataSource.readRegion(region, purpose) is RoutingSquareReadResult.Graph
            }
        }
    }

    private suspend fun assembleFromNetworkSquares(
        runs: List<List<GeoCoordinate>>,
        marginMeters: Double
    ): AssembledTrailGraph = withContext(defaultDispatcher) {
        val rawRegions = TrailGraphCorridor.regionsCoveringRuns(
            runs = runs,
            marginMeters = marginMeters,
            maxRegions = TrailGraphProvider.MAX_ASSEMBLED_REGIONS + 1
        )
        val truncated = rawRegions.size > TrailGraphProvider.MAX_ASSEMBLED_REGIONS
        val regions = if (truncated) rawRegions.take(TrailGraphProvider.MAX_ASSEMBLED_REGIONS) else rawRegions
        val builder = TrailGraph.Builder()
        var readAnyRegion = false
        var firstOutage: TrailLegOutage? = null
        val missingRegions = LinkedHashSet<TrailGraphRegion>()
        for ((index, region) in regions.withIndex()) {
            ensureActive()
            if (index < TrailGraphProvider.MAX_NETWORK_REGIONS) {
                when (val answer = routingSquareDataSource.readRegion(region)) {
                    is RoutingSquareReadResult.Graph -> {
                        readAnyRegion = true
                        builder.add(answer.graph)
                    }
                    is RoutingSquareReadResult.Failed -> {
                        missingRegions.add(region)
                        if (firstOutage == null) firstOutage = answer.outage
                    }
                }
            } else {
                val cached = routingSquareDataSource.readCachedRegion(region)
                if (cached == null) {
                    missingRegions.add(region)
                } else {
                    readAnyRegion = true
                    builder.add(cached)
                }
            }
        }
        ensureActive()
        val combined = builder.build()
        AssembledTrailGraph(
            graph = when {
                !combined.isEmpty -> combined
                readAnyRegion -> TrailGraph.Empty
                else -> null
            },
            outage = firstOutage,
            isComplete = firstOutage == null && missingRegions.isEmpty() && !truncated,
            missingRegions = missingRegions
        )
    }

    private suspend fun assembleCachedOnly(runs: List<List<GeoCoordinate>>, marginMeters: Double): TrailGraph? =
        withContext(defaultDispatcher) {
            val regions = TrailGraphCorridor.regionsCoveringRuns(
                runs = runs,
                marginMeters = marginMeters,
                maxRegions = TrailGraphProvider.MAX_ASSEMBLED_REGIONS
            )
            val builder = TrailGraph.Builder()
            for (region in regions) {
                ensureActive()
                routingSquareDataSource.readCachedRegion(region)?.let(builder::add)
            }
            ensureActive()
            builder.build().takeUnless { it.isEmpty }
        }

    private suspend fun loadFixture(name: String): TrailGraph? = fixtureMutex.withLock {
        if (cachedFixtureName != name) {
            val loaded = bundledFixtureSource.loadFixture(name)
            if (loaded != null) {
                cachedFixtureName = name
                cachedFixtureGraph = loaded
            }
            loaded
        } else {
            cachedFixtureGraph
        }
    }

    /**
     * UI tests leave the graph dormant unless they bundle a fixture or run the no-signal scenario,
     * whose live path is answered by the downloaded areas a test wrote, the network being refused.
     */
    private val LaunchConfig.keepsTrailGraphDormant: Boolean
        get() = isUiTesting && !readsDownloadedAreasWithNoSignal
}

/**
 * Production [TrailLegRouter] routing Hiking and Walking legs over [TrailGraphProvider], each mode
 * over its own [TrailTravelMode.trailGraphNetwork], with a cached spatial index per network and a
 * bounded oldest-first answer cache per mode.
 *
 * Cycling and Driving have no network in the graph (see [TrailTravelMode.trailGraphNetwork]), so
 * Trail Maker does not offer them and this router has no answer for them: it never reads the graph
 * for them, and no coordinate leaves the device for any mode beyond the routing squares Hiking and
 * Walking read.
 */
@Singleton
internal class OsmTrailLegRouter @Inject constructor(
    private val graphProvider: TrailGraphProvider,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher
) : TrailLegRouter {
    private val stateMutex = Mutex()
    private val caches = HashMap<TrailTravelMode, TrailLegAnswerCache>()
    private var cacheRevision = 0L
    private var builtGraph: TrailGraph? = null
    private val builtIndexes = HashMap<TrailGraphIndex.Network, TrailGraphIndex>()

    override fun supportsMode(mode: TrailTravelMode): Boolean =
        mode.trailGraphNetwork != null && graphProvider.isAvailable

    override suspend fun route(ends: TrailLegEnds, mode: TrailTravelMode): TrailLegRoute? {
        val network = mode.trailGraphNetwork
        return if (network != null && graphProvider.isAvailable) routeOverGraph(ends, mode, network) else null
    }

    private suspend fun routeOverGraph(
        ends: TrailLegEnds,
        mode: TrailTravelMode,
        network: TrailGraphIndex.Network
    ): TrailLegRoute {
        val revision = graphProvider.coverageRevision
        val cached = stateMutex.withLock {
            // An area installed, updated, or removed since these answers can route the same stops
            // differently, or at all, so answers from an older graph are not reused.
            if (revision != cacheRevision) {
                caches.clear()
                cacheRevision = revision
            }
            caches[mode]?.get(ends)
        }
        if (cached != null) return cached

        val finalRoute = if (ends.straightDistanceMeters > TrailGraphLegRouter.MAXIMUM_LEG_METERS) {
            TrailLegRoute.straight(ends, TrailLegSnap.Unmapped(TrailLegGap.TOO_FAR_APART))
        } else {
            val assembled = graphProvider.assembledGraph(TrailGraphCorridor.corridorAlong(ends))
            val graph = assembled.graph
            val routed = if (graph != null && !graph.isEmpty) {
                resolveOverGraph(ends, graph, network)
            } else {
                TrailLegRoute.straight(ends, TrailLegSnap.Unmapped(TrailLegGap.NO_PATH_BETWEEN))
            }
            val outage = assembled.outage
            if (routed.snap != TrailLegSnap.Snapped && outage != null) {
                TrailLegRoute.straight(ends, TrailLegSnap.Refused(outage))
            } else {
                routed
            }
        }

        if (!finalRoute.snap.isRetryable) {
            stateMutex.withLock {
                // Coverage that changed while this leg was routed may already have outdated it.
                if (cacheRevision == revision &&
                    graphProvider.coverageRevision == revision
                ) {
                    caches.getOrPut(mode) { TrailLegAnswerCache() }.store(ends, finalRoute)
                }
            }
        }
        return finalRoute
    }

    private suspend fun resolveOverGraph(
        ends: TrailLegEnds,
        graph: TrailGraph,
        network: TrailGraphIndex.Network
    ): TrailLegRoute = withContext(defaultDispatcher) {
        stateMutex.withLock {
            if (builtGraph != graph) {
                builtGraph = graph
                builtIndexes.clear()
            }
            val index = builtIndexes.getOrPut(network) { TrailGraphIndex(graph, network) }
            TrailGraphLegRouter.route(ends, index)
        }
    }
}

/**
 * Bridges [TrailLegRouter] into Edit Route's [RouteStretchRouter] so *Follow Trails*, *Close Loop*,
 * and map line pulls snap to real OSM paths whenever the routing graph is available.
 */
@Singleton
internal class TrailGraphRouteStretchRouter @Inject constructor(
    private val trailLegRouter: TrailLegRouter,
    private val graphProvider: TrailGraphProvider,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher
) : RouteStretchRouter {
    override val supportsMappedRouting: Boolean
        get() = trailLegRouter.supportsMode(TrailTravelMode.HIKING)

    override suspend fun routeWay(from: GeoCoordinate, to: GeoCoordinate, through: GeoCoordinate?): RoutedStretchWay? =
        when {
            !supportsMappedRouting -> RoutedStretchWay(
                coordinates = listOfNotNull(from, through, to),
                isMapped = false
            )
            through == null -> trailLegRouter.route(TrailLegEnds(from, to), TrailTravelMode.HIKING)?.let { routed ->
                RoutedStretchWay(coordinates = routed.coordinates, isMapped = routed.snap == TrailLegSnap.Snapped)
            }
            else -> routeThroughWaypoint(from, to, through)
        }

    /**
     * Reads the graph over the walked runs alone, never across a pause, from downloaded areas and the
     * cache before the network. A line crossing more regions than one graph is assembled from gets
     * none: which of its ground went unread would be unknown.
     *
     * Finding the regions and looking for forks both go over the whole line, on [defaultDispatcher].
     */
    override suspend fun forksAlong(profile: RouteProfile): LineForks? {
        val runs = if (graphProvider.isAvailable) {
            withContext(defaultDispatcher) { runsOneGraphCovers(profile) }
        } else {
            null
        }
        if (runs == null) return null
        val assembled = graphProvider.assembledGraphForRuns(runs, marginMeters = TrailForks.NODE_REACH_METERS)
        return withContext(defaultDispatcher) { TrailForks.along(profile, assembled) }
    }

    /** The walked runs of [profile], or `null` where there are none or they cross too many regions for one graph. */
    private fun runsOneGraphCovers(profile: RouteProfile): List<List<GeoCoordinate>>? {
        val runs = profile.trailRuns.walkedRuns.map { run -> profile.coordinates.subList(run.first, run.last + 1) }
        val regions = TrailGraphCorridor.regionsCoveringRuns(
            runs = runs,
            marginMeters = TrailForks.NODE_REACH_METERS,
            maxRegions = TrailGraphProvider.MAX_ASSEMBLED_REGIONS + 1
        )
        return runs.takeIf { it.isNotEmpty() && regions.size <= TrailGraphProvider.MAX_ASSEMBLED_REGIONS }
    }

    /**
     * A pull is two legs asked one after the other. The way is mapped only when both legs snap:
     * one straight leg is still a stretch drawn off the mapped trails, which Edit Route flags.
     */
    private suspend fun routeThroughWaypoint(
        from: GeoCoordinate,
        to: GeoCoordinate,
        through: GeoCoordinate
    ): RoutedStretchWay? {
        val first = trailLegRouter.route(TrailLegEnds(from, through), TrailTravelMode.HIKING)
        val second = first?.let { trailLegRouter.route(TrailLegEnds(through, to), TrailTravelMode.HIKING) }
        return if (first != null && second != null) {
            RoutedStretchWay(
                coordinates = first.coordinates + second.coordinates.drop(1),
                isMapped = first.snap == TrailLegSnap.Snapped && second.snap == TrailLegSnap.Snapped
            )
        } else {
            null
        }
    }
}
