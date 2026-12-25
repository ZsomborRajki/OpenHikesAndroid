package app.openhikes

import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.offline.OfflineCountryDigest
import app.openhikes.core.common.offline.OfflineCountryStore
import app.openhikes.core.common.routing.TrailGraphSquareFile
import app.openhikes.core.data.OfflineCountryArchives
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeTrailAnalysis
import app.openhikes.core.model.InstalledCountryRecord
import app.openhikes.core.model.OfflineBounds
import app.openhikes.core.model.OfflineCountry
import app.openhikes.core.model.OfflineCountryFile
import app.openhikes.core.model.OfflineFileRole
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.TrailDifficulty
import app.openhikes.core.model.TrailGraphProvider
import app.openhikes.core.model.TrailGraphRegion
import app.openhikes.core.model.TrailGraphSquareGrid
import app.openhikes.core.model.TrailSurface
import app.openhikes.core.testing.metersFor
import app.openhikes.core.testing.pmtiles.PMTilesWriter
import app.openhikes.testing.JourneyApplication_Application
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import javax.inject.Inject
import kotlin.math.roundToInt
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = JourneyApplication_Application::class)
class OfflineAreaLongRouteAnalysisTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    @Inject
    lateinit var trailGraphProvider: TrailGraphProvider

    @Inject
    lateinit var offlineCountryStore: OfflineCountryStore

    @Inject
    lateinit var offlineCountryArchives: OfflineCountryArchives

    @Inject
    lateinit var launchConfigHolder: LaunchConfigHolder

    @Before
    fun setUp() {
        hiltRule.inject()
        launchConfigHolder.mergeWith { LaunchConfig.Production.copy(simulatesOffline = true) }
    }

    @After
    fun tearDown() {
        offlineCountryArchives.close()
        offlineCountryStore.directory.deleteRecursively()
    }

    @Test
    fun analyzesAndColorsLongRouteBeyond24RegionsFromInstalledOfflineRoutingArchive() = runTest {
        val base = TrailGraphSquareGrid.regionContaining(GeoCoordinate(47.70, 8.00))
        val regions = List(27) { step -> TrailGraphRegion(base.zoom, base.x + step, base.y) }
        seedRoutingArchive(regions)
        val route = regions.flatMap { region ->
            val box = region.toGeoBoundingBox()
            val lat = (box.southLat + box.northLat) / 2.0
            listOf(
                RouteCoordinate(lat, box.westLon + EDGE_INSET_DEG),
                RouteCoordinate(lat, box.eastLon - EDGE_INSET_DEG)
            )
        }

        val breakdowns = HikeTrailAnalysis.breakdowns(route, trailGraphProvider)
        assertThat(breakdowns.isEmpty).isFalse()
        assertThat(breakdowns.surface?.metersFor(TrailSurface.ROCK)).isGreaterThan(5_000.0)
        assertThat(breakdowns.difficulty?.metersFor(TrailDifficulty.ALPINE_HIKING)).isGreaterThan(5_000.0)

        val onlineColored = HikeTrailAnalysis.difficultyRuns(route, trailGraphProvider, allowNetwork = true)
        assertThat(onlineColored.last().category).isEqualTo(TrailDifficulty.ALPINE_HIKING)

        val cachedColored = HikeTrailAnalysis.difficultyRuns(route, trailGraphProvider, allowNetwork = false)
        assertThat(cachedColored.last().category).isEqualTo(TrailDifficulty.ALPINE_HIKING)
    }

    private fun seedRoutingArchive(regions: List<TrailGraphRegion>) {
        val basemap = PMTilesWriter.buildArchive(
            listOf(PMTilesWriter.TileSpec(z = 14, x = 8500, y = 5700, payload = "z14".encodeToByteArray()))
        )
        val routing = PMTilesWriter.buildArchive(
            regions.mapIndexed { index, region ->
                val isLast = index == regions.lastIndex
                val box = region.toGeoBoundingBox()
                val lat = ((box.southLat + box.northLat) / 2.0 * MICRODEGREES).roundToInt()
                val westLon = ((box.westLon + EDGE_INSET_DEG) * MICRODEGREES).roundToInt()
                val eastLon = ((box.eastLon - EDGE_INSET_DEG) * MICRODEGREES).roundToInt()
                val square = TrailGraphSquareFile(
                    ways = listOf(
                        TrailGraphSquareFile.Way(
                            id = 8_000L + index,
                            highway = "path",
                            tags = mapOf(
                                TrailGraphSquareFile.Tag.SURFACE to if (isLast) "rock" else "gravel",
                                TrailGraphSquareFile.Tag.SAC_SCALE to if (isLast) "alpine_hiking" else "hiking"
                            ),
                            nodes = listOf(
                                TrailGraphSquareFile.Node(index * 10L + 1L, lat, westLon),
                                TrailGraphSquareFile.Node(index * 10L + 2L, lat, eastLon)
                            )
                        )
                    )
                ).encode()
                PMTilesWriter.TileSpec(z = region.zoom, x = region.x, y = region.y, payload = square)
            }
        )
        val basemapFile = OfflineCountryFile(
            role = OfflineFileRole.BASEMAP,
            path = "countries/DE-20261201.pmtiles",
            byteCount = basemap.size.toLong(),
            sha256 = OfflineCountryDigest.sha256Hex(basemap),
            minimumZoom = 0,
            maximumZoom = 14
        )
        val routingFile = OfflineCountryFile(
            role = OfflineFileRole.ROUTING,
            path = "countries/DE-routing-20261201.pmtiles",
            byteCount = routing.size.toLong(),
            sha256 = OfflineCountryDigest.sha256Hex(routing),
            minimumZoom = 12,
            maximumZoom = 12
        )
        val country = OfflineCountry(
            id = "DE",
            build = "20261201",
            schema = 4,
            bounds = OfflineBounds(west = 5.0, south = 45.0, east = 35.0, north = 55.0),
            files = listOf(basemapFile, routingFile)
        )
        offlineCountryStore.prepare()
        offlineCountryStore.fileFor(basemapFile).writeBytes(basemap)
        offlineCountryStore.fileFor(routingFile).writeBytes(routing)
        offlineCountryStore.writeInstalled(listOf(InstalledCountryRecord(country, installedAtEpochMillis = 1L)))
    }

    private companion object {
        const val EDGE_INSET_DEG = 0.002
        const val MICRODEGREES = 1_000_000.0
    }
}
