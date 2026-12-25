package app.openhikes.core.data

import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.gpx.GpxParseResult
import app.openhikes.core.common.gpx.GpxParser
import app.openhikes.core.common.offline.OfflineCountryDigest
import app.openhikes.core.common.offline.OfflineCountryStore
import app.openhikes.core.common.routing.TrailGraphSquareFile
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeTrailAnalysis
import app.openhikes.core.model.InstalledCountryRecord
import app.openhikes.core.model.OfflineBounds
import app.openhikes.core.model.OfflineCountry
import app.openhikes.core.model.OfflineCountryFile
import app.openhikes.core.model.OfflineFileRole
import app.openhikes.core.model.RouteBoundary
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.model.TrailDifficulty
import app.openhikes.core.model.TrailGraph
import app.openhikes.core.model.TrailGraphRegion
import app.openhikes.core.model.TrailGraphSquareGrid
import app.openhikes.core.model.TrailLegOutage
import app.openhikes.core.model.TrailSurface
import app.openhikes.core.network.RoutingGraphSquareDataSource
import app.openhikes.core.network.RoutingSquareReadResult
import app.openhikes.core.testing.metersFor
import app.openhikes.core.testing.parseSingle
import app.openhikes.core.testing.pmtiles.PMTilesWriter
import com.google.common.truth.Truth.assertThat
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ArchiveTrailGraphProviderTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun usesDownloadedArchiveBeyond24RegionsWithNetworkRefusedForBreakdownAndColoring() = runTest {
        val count = 27
        val regions = consecutiveRegions(count)
        val archivePayloads = regions.mapIndexed { index, region ->
            val isLast = index == regions.lastIndex
            region to squareBytes(
                wayId = 1_000L + index,
                region = region,
                surface = if (isLast) "rock" else "gravel",
                sacScale = if (isLast) "alpine_hiking" else "hiking"
            )
        }.toMap()
        val harness = createHarness(archivePayloads = archivePayloads, refuseNetwork = true)
        val route = routeAcross(regions)

        val assembled = harness.provider.assembledGraphForRuns(
            runs = listOf(route.map { it.coordinate }),
            marginMeters = 25.0
        )
        assertThat(assembled.isComplete).isTrue()
        assertThat(assembled.outage).isNull()
        assertThat(harness.dataSource.networkRequests).isEqualTo(0)
        assertThat(harness.dataSource.readRegionCalls).hasSize(NETWORK_BUDGET)
        assertThat(harness.dataSource.readCachedRegionCalls).hasSize(count - NETWORK_BUDGET)

        val breakdowns = HikeTrailAnalysis.breakdowns(route, harness.provider)
        assertThat(breakdowns.isEmpty).isFalse()
        assertThat(breakdowns.surface?.metersFor(TrailSurface.ROCK)).isGreaterThan(5_000.0)
        assertThat(breakdowns.difficulty?.metersFor(TrailDifficulty.ALPINE_HIKING)).isGreaterThan(5_000.0)

        val onlineRuns = HikeTrailAnalysis.difficultyRuns(route, harness.provider, allowNetwork = true)
        assertThat(onlineRuns.last().category).isEqualTo(TrailDifficulty.ALPINE_HIKING)

        val cachedRuns = HikeTrailAnalysis.difficultyRuns(route, harness.provider, allowNetwork = false)
        assertThat(cachedRuns.last().category).isEqualTo(TrailDifficulty.ALPINE_HIKING)
        assertThat(harness.dataSource.networkRequests).isEqualTo(0)
        harness.archives.close()
    }

    @Test
    fun missingMiddleSquareMarksBreakdownsEmptyWhileStillColoringTailBeyond24() = runTest {
        val count = 27
        val regions = consecutiveRegions(count)
        val missingBeforeBudget = regions[12]
        val archivePayloads = regions.mapIndexedNotNull { index, region ->
            if (region == missingBeforeBudget) {
                null
            } else {
                val isLast = index == regions.lastIndex
                region to squareBytes(
                    wayId = 2_000L + index,
                    region = region,
                    surface = if (isLast) "rock" else "gravel",
                    sacScale = if (isLast) "alpine_hiking" else "hiking"
                )
            }
        }.toMap()
        val harness = createHarness(archivePayloads = archivePayloads, refuseNetwork = true)
        val route = routeAcross(regions)

        val assembled = harness.provider.assembledGraphForRuns(
            runs = listOf(route.map { it.coordinate }),
            marginMeters = 25.0
        )
        assertThat(assembled.isComplete).isFalse()
        assertThat(assembled.outage).isEqualTo(TrailLegOutage.OFFLINE)
        assertThat(HikeTrailAnalysis.breakdowns(route, harness.provider).isEmpty).isTrue()

        val onlineRuns = HikeTrailAnalysis.difficultyRuns(route, harness.provider, allowNetwork = true)
        assertThat(onlineRuns.first().category).isEqualTo(TrailDifficulty.HIKING)
        assertThat(onlineRuns.last().category).isEqualTo(TrailDifficulty.ALPINE_HIKING)

        val cachedRuns = HikeTrailAnalysis.difficultyRuns(route, harness.provider, allowNetwork = false)
        assertThat(cachedRuns.last().category).isEqualTo(TrailDifficulty.ALPINE_HIKING)
        assertThat(harness.dataSource.networkRequests).isEqualTo(0)
        assertThat(harness.dataSource.readRegionCalls.distinct()).hasSize(NETWORK_BUDGET)
        harness.archives.close()
    }

    @Test
    fun missingSquarePastNetworkBudgetNeverFetchesOnlineAndStillColorsRemainder() = runTest {
        val count = 27
        val regions = consecutiveRegions(count)
        val route = routeAcross(regions)
        val missingPastBudget = regions[25]
        val onlinePayloads = regions.mapIndexedNotNull { index, region ->
            if (region == missingPastBudget) {
                null
            } else {
                val isLast = index == regions.lastIndex
                region to squareBytes(
                    wayId = 3_000L + index,
                    region = region,
                    surface = if (isLast) "rock" else "gravel",
                    sacScale = if (isLast) "alpine_hiking" else "hiking"
                )
            }
        }.toMap()
        val onlineHarness = createHarness(archivePayloads = onlinePayloads, refuseNetwork = false)
        val pastCapAssembled = onlineHarness.provider.assembledGraphForRuns(
            runs = listOf(route.map { it.coordinate }),
            marginMeters = 25.0
        )
        assertThat(pastCapAssembled.isComplete).isFalse()
        assertThat(pastCapAssembled.outage).isNull()
        assertThat(onlineHarness.dataSource.networkRequests).isEqualTo(0)
        assertThat(HikeTrailAnalysis.breakdowns(route, onlineHarness.provider).isEmpty).isTrue()
        assertThat(HikeTrailAnalysis.difficultyRuns(route, onlineHarness.provider, allowNetwork = true).last().category)
            .isEqualTo(TrailDifficulty.ALPINE_HIKING)
        onlineHarness.archives.close()
    }

    @Test
    fun skipsPauseAndGpxSegmentGapsAcrossMissingSquaresAndIncludesDownloadedEndBeyond24() = runTest {
        val firstRunRegions = consecutiveRegions(count = 2, offsetX = 0)
        // 30 un-downloaded tiles in between (offsetX = 2..31) skipped across pause / <trkseg>.
        val secondRunRegions = consecutiveRegions(count = 25, offsetX = 32)
        val allCoveredRegions = firstRunRegions + secondRunRegions
        val archivePayloads = allCoveredRegions.mapIndexed { index, region ->
            val isLast = index == allCoveredRegions.lastIndex
            region to squareBytes(
                wayId = 4_000L + index,
                region = region,
                surface = if (isLast) "rock" else "gravel",
                sacScale = if (isLast) "alpine_hiking" else "hiking"
            )
        }.toMap()
        val harness = createHarness(archivePayloads = archivePayloads, refuseNetwork = true)

        val gpx = buildTwoSegmentGpx(firstRunRegions, secondRunRegions)
        val parsed = GpxParser.parseSingle(gpx.encodeToByteArray()) as GpxParseResult.Success
        val route = parsed.value.route
        assertThat(route.any { it.boundary == RouteBoundary.PAUSED }).isTrue()

        val breakdowns = HikeTrailAnalysis.breakdowns(route, harness.provider)
        assertThat(breakdowns.isEmpty).isFalse()
        assertThat(breakdowns.surface?.metersFor(TrailSurface.ROCK)).isGreaterThan(5_000.0)
        assertThat(breakdowns.difficulty?.metersFor(TrailDifficulty.ALPINE_HIKING)).isGreaterThan(5_000.0)
        assertThat(harness.dataSource.networkRequests).isEqualTo(0)
        assertThat(harness.dataSource.readRegionCalls).hasSize(NETWORK_BUDGET)
        assertThat(harness.dataSource.readCachedRegionCalls).hasSize(allCoveredRegions.size - NETWORK_BUDGET)

        val onlineRuns = HikeTrailAnalysis.difficultyRuns(route, harness.provider, allowNetwork = true)
        assertThat(onlineRuns.last().category).isEqualTo(TrailDifficulty.ALPINE_HIKING)
        assertThat(onlineRuns.any { !it.joinsPrevious && it.category == TrailDifficulty.HIKING }).isTrue()

        val cachedRuns = HikeTrailAnalysis.difficultyRuns(route, harness.provider, allowNetwork = false)
        assertThat(cachedRuns.last().category).isEqualTo(TrailDifficulty.ALPINE_HIKING)
        harness.archives.close()
    }

    @Test
    fun capsLocalAssemblyAtLimitMarksTruncatedCoverageIncompleteAndRespects24NetworkLimit() = runTest {
        val overLimitCount = LOCAL_LIMIT + 5
        val regions = consecutiveRegions(overLimitCount)
        val archivePayloads = regions.mapIndexed { index, region ->
            val category = when (index) {
                LOCAL_LIMIT - 1 -> "mountain_hiking"
                overLimitCount - 1 -> "alpine_hiking"
                else -> "hiking"
            }
            region to squareBytes(
                wayId = 5_000L + index,
                region = region,
                surface = "gravel",
                sacScale = category
            )
        }.toMap()
        val offlineHarness = createHarness(archivePayloads = archivePayloads, refuseNetwork = true)
        val route = routeAcross(regions)

        val assembled = offlineHarness.provider.assembledGraphForRuns(
            runs = listOf(route.map { it.coordinate }),
            marginMeters = 25.0
        )
        assertThat(assembled.isComplete).isFalse()
        assertThat(assembled.outage).isNull()
        assertThat(offlineHarness.dataSource.readRegionCalls).hasSize(NETWORK_BUDGET)
        assertThat(offlineHarness.dataSource.readCachedRegionCalls).hasSize(LOCAL_LIMIT - NETWORK_BUDGET)
        assertThat(offlineHarness.dataSource.networkRequests).isEqualTo(0)
        assertThat(HikeTrailAnalysis.breakdowns(route, offlineHarness.provider).isEmpty).isTrue()

        val onlineRuns = HikeTrailAnalysis.difficultyRuns(route, offlineHarness.provider, allowNetwork = true)
        assertThat(onlineRuns.last().category).isEqualTo(TrailDifficulty.MOUNTAIN_HIKING)
        assertThat(onlineRuns.none { it.category == TrailDifficulty.ALPINE_HIKING }).isTrue()

        offlineHarness.dataSource.resetCounts()
        val cachedRuns = HikeTrailAnalysis.difficultyRuns(route, offlineHarness.provider, allowNetwork = false)
        assertThat(cachedRuns.last().category).isEqualTo(TrailDifficulty.MOUNTAIN_HIKING)
        assertThat(cachedRuns.none { it.category == TrailDifficulty.ALPINE_HIKING }).isTrue()
        assertThat(offlineHarness.dataSource.readRegionCalls).isEmpty()
        assertThat(offlineHarness.dataSource.readCachedRegionCalls).hasSize(LOCAL_LIMIT)

        // When online with no local archive, network fetches still stop at 24.
        val onlineEmptyHarness = createHarness(archivePayloads = emptyMap(), refuseNetwork = false)
        val emptyAssembled = onlineEmptyHarness.provider.assembledGraphForRuns(
            runs = listOf(route.map { it.coordinate }),
            marginMeters = 25.0
        )
        assertThat(emptyAssembled.isComplete).isFalse()
        assertThat(onlineEmptyHarness.dataSource.networkRequests).isEqualTo(NETWORK_BUDGET)

        offlineHarness.archives.close()
        onlineEmptyHarness.archives.close()
    }

    @Test
    fun distinguishesSurveyedEmptySquaresFromMissingOrTruncatedCoverage() = runTest {
        val count = 26
        val regions = consecutiveRegions(count)
        val emptyPayloads = regions.associateWith { TrailGraphSquareFile(emptyList()).encode() }
        val allEmptyHarness = createHarness(archivePayloads = emptyPayloads, refuseNetwork = true)
        val route = routeAcross(regions)

        val allEmptyAssembled = allEmptyHarness.provider.assembledGraphForRuns(
            runs = listOf(route.map { it.coordinate }),
            marginMeters = 25.0
        )
        assertThat(allEmptyAssembled.isComplete).isTrue()
        assertThat(allEmptyAssembled.outage).isNull()
        assertThat(allEmptyAssembled.graph).isEqualTo(TrailGraph.Empty)

        // 25 surveyed empty squares + 1 mapped square at the end yields complete breakdowns with UNMAPPED + GRAVEL.
        val lastRegion = regions.last()
        val mixedPayloads = emptyPayloads + (
            lastRegion to squareBytes(
                wayId = 6_000L,
                region = lastRegion,
                surface = "gravel",
                sacScale = "mountain_hiking"
            )
            )
        val mixedHarness = createHarness(archivePayloads = mixedPayloads, refuseNetwork = true)
        val breakdowns = HikeTrailAnalysis.breakdowns(route, mixedHarness.provider)
        assertThat(breakdowns.isEmpty).isFalse()
        assertThat(breakdowns.surface?.metersFor(TrailSurface.UNMAPPED)).isGreaterThan(0.0)
        assertThat(breakdowns.surface?.metersFor(TrailSurface.GRAVEL)).isGreaterThan(5_000.0)
        assertThat(breakdowns.difficulty?.metersFor(TrailDifficulty.MOUNTAIN_HIKING)).isGreaterThan(5_000.0)
        assertThat(mixedHarness.dataSource.networkRequests).isEqualTo(0)

        allEmptyHarness.archives.close()
        mixedHarness.archives.close()
    }

    private fun consecutiveRegions(count: Int, offsetX: Int = 0): List<TrailGraphRegion> {
        val base = TrailGraphSquareGrid.regionContaining(GeoCoordinate(47.70, 8.00))
        return List(count) { step -> TrailGraphRegion(base.zoom, base.x + offsetX + step, base.y) }
    }

    private fun routeAcross(regions: List<TrailGraphRegion>): List<RouteCoordinate> = regions.flatMap { region ->
        val box = region.toGeoBoundingBox()
        val lat = (box.southLat + box.northLat) / 2.0
        listOf(
            RouteCoordinate(lat, box.westLon + EDGE_INSET_DEG),
            RouteCoordinate(lat, box.eastLon - EDGE_INSET_DEG)
        )
    }

    private fun buildTwoSegmentGpx(first: List<TrailGraphRegion>, second: List<TrailGraphRegion>): String =
        buildString {
            append("""<?xml version="1.0" encoding="UTF-8"?>""")
            append("""<gpx version="1.1" creator="OpenHikesTest" xmlns="http://www.topografix.com/GPX/1/1">""")
            append("<trk><name>Long Split Hike</name>")
            appendSegmentXml(routeAcross(first))
            appendSegmentXml(routeAcross(second))
            append("</trk></gpx>")
        }

    private fun StringBuilder.appendSegmentXml(coords: List<RouteCoordinate>) {
        append("<trkseg>")
        for (coord in coords) {
            append(
                String.format(
                    Locale.US,
                    """<trkpt lat="%.6f" lon="%.6f"><ele>800</ele></trkpt>""",
                    coord.latitude,
                    coord.longitude
                )
            )
        }
        append("</trkseg>")
    }

    private fun squareBytes(wayId: Long, region: TrailGraphRegion, surface: String, sacScale: String): ByteArray {
        val box = region.toGeoBoundingBox()
        val lat = ((box.southLat + box.northLat) / 2.0 * MICRODEGREES).roundToInt()
        val westLon = ((box.westLon + EDGE_INSET_DEG) * MICRODEGREES).roundToInt()
        val eastLon = ((box.eastLon - EDGE_INSET_DEG) * MICRODEGREES).roundToInt()
        return TrailGraphSquareFile(
            ways = listOf(
                TrailGraphSquareFile.Way(
                    id = wayId,
                    highway = "path",
                    tags = mapOf(
                        TrailGraphSquareFile.Tag.SURFACE to surface,
                        TrailGraphSquareFile.Tag.SAC_SCALE to sacScale
                    ),
                    nodes = listOf(
                        TrailGraphSquareFile.Node(wayId * 10L + 1L, lat, westLon),
                        TrailGraphSquareFile.Node(wayId * 10L + 2L, lat, eastLon)
                    )
                )
            )
        ).encode()
    }

    private fun TestScope.createHarness(
        archivePayloads: Map<TrailGraphRegion, ByteArray>,
        refuseNetwork: Boolean
    ): TestHarness {
        val dir = tempFolder.newFolder("archive-test-${System.nanoTime()}")
        val store = OfflineCountryStore(dir)
        store.prepare()
        val basemapBytes = PMTilesWriter.buildArchive(
            listOf(PMTilesWriter.TileSpec(z = 14, x = 8500, y = 5700, payload = "z14".encodeToByteArray()))
        )
        val routingBytes = PMTilesWriter.buildArchive(
            archivePayloads.map { (region, payload) ->
                PMTilesWriter.TileSpec(z = region.zoom, x = region.x, y = region.y, payload = payload)
            }
        )
        val basemapFile = OfflineCountryFile(
            role = OfflineFileRole.BASEMAP,
            path = "countries/DE-20261201.pmtiles",
            byteCount = basemapBytes.size.toLong(),
            sha256 = OfflineCountryDigest.sha256Hex(basemapBytes),
            minimumZoom = 0,
            maximumZoom = 14
        )
        val routingFile = OfflineCountryFile(
            role = OfflineFileRole.ROUTING,
            path = "countries/DE-routing-20261201.pmtiles",
            byteCount = routingBytes.size.toLong(),
            sha256 = OfflineCountryDigest.sha256Hex(routingBytes),
            minimumZoom = 12,
            maximumZoom = 12
        )
        store.fileFor(basemapFile).writeBytes(basemapBytes)
        store.fileFor(routingFile).writeBytes(routingBytes)
        val country = OfflineCountry(
            id = "DE",
            build = "20261201",
            schema = 4,
            bounds = OfflineBounds(west = 5.0, south = 45.0, east = 35.0, north = 55.0),
            files = listOf(basemapFile, routingFile)
        )
        val archives = OfflineCountryArchives()
        archives.reopen(listOf(InstalledCountryRecord(country, installedAtEpochMillis = 1L)), store)
        val dataSource = RecordingSquareDataSource(archives, refuseNetwork)
        val provider = ArchiveTrailGraphProvider(
            routingSquareDataSource = dataSource,
            bundledFixtureSource = object : BundledTrailGraphFixtureSource {
                override suspend fun loadFixture(fixtureName: String): TrailGraph? = null
            },
            launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
            offlineArchives = archives,
            defaultDispatcher = StandardTestDispatcher(testScheduler)
        )
        return TestHarness(archives = archives, dataSource = dataSource, provider = provider)
    }

    private class RecordingSquareDataSource(
        private val archives: OfflineCountryArchives,
        private val refuseNetwork: Boolean
    ) : RoutingGraphSquareDataSource {
        val readRegionCalls = mutableListOf<TrailGraphRegion>()
        val readCachedRegionCalls = mutableListOf<TrailGraphRegion>()
        var networkRequests = 0
            private set

        fun resetCounts() {
            readRegionCalls.clear()
            readCachedRegionCalls.clear()
            networkRequests = 0
        }

        override suspend fun readRegion(
            region: TrailGraphRegion,
            purpose: TileNetworkPurpose
        ): RoutingSquareReadResult {
            readRegionCalls += region
            val downloaded = readDownloaded(region)
            return when {
                downloaded != null -> RoutingSquareReadResult.Graph(downloaded)
                refuseNetwork -> RoutingSquareReadResult.Failed(TrailLegOutage.OFFLINE)
                else -> {
                    networkRequests += 1
                    RoutingSquareReadResult.Failed(TrailLegOutage.UNAVAILABLE)
                }
            }
        }

        override suspend fun readCachedRegion(region: TrailGraphRegion): TrailGraph? {
            readCachedRegionCalls += region
            return readDownloaded(region)
        }

        private fun readDownloaded(region: TrailGraphRegion): TrailGraph? = archives.trailGraphSquare(region)
            ?.let { bytes -> runCatching { TrailGraphSquareFile.decode(bytes) }.getOrNull() }
            ?.toTrailGraphCrossing(region.toGeoBoundingBox())
    }

    private data class TestHarness(
        val archives: OfflineCountryArchives,
        val dataSource: RecordingSquareDataSource,
        val provider: ArchiveTrailGraphProvider
    )

    private companion object {
        const val NETWORK_BUDGET = 24
        const val LOCAL_LIMIT = 240
        const val EDGE_INSET_DEG = 0.002
        const val MICRODEGREES = 1_000_000.0
    }
}
