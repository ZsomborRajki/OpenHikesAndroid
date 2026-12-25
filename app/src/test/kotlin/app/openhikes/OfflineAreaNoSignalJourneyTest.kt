package app.openhikes

import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.OfflineCountriesLaunchScenarios
import app.openhikes.core.common.offline.OfflineCountryDigest
import app.openhikes.core.common.offline.OfflineCountryStore
import app.openhikes.core.common.places.PlaceSquareFile
import app.openhikes.core.common.routing.TrailGraphSquareFile
import app.openhikes.core.map.TrailMapRenderer
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.InstalledCountryRecord
import app.openhikes.core.model.OfflineBounds
import app.openhikes.core.model.OfflineCountry
import app.openhikes.core.model.OfflineCountryFile
import app.openhikes.core.model.OfflineFileRole
import app.openhikes.core.model.PlaceSearchBox
import app.openhikes.core.model.PlaceSquareGrid
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.TrailGraphRegion
import app.openhikes.core.model.TrailGraphSquareGrid
import app.openhikes.core.model.TrailLegSnap
import app.openhikes.core.testing.android.FakeTrailMapRenderer
import app.openhikes.core.testing.pmtiles.PMTilesWriter
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.launch.LaunchConfigReader
import app.openhikes.testing.JourneyApplication_Application
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import javax.inject.Inject
import kotlin.math.roundToInt
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * A hiker who downloaded the area around the Thumsee has no signal: the tile server refuses the
 * catalog, every file, and every square. Trail Maker still follows the paths and *Places Around
 * Trail* still finds the hut and the summit, both answered from the area's trail graph and places
 * files alone.
 */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class OfflineAreaNoSignalJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Inject
    lateinit var trailMapRenderer: TrailMapRenderer

    @Inject
    lateinit var offlineCountryStore: OfflineCountryStore

    @Before
    fun setUp() {
        hiltRule.inject()
        seedDownloadedArea()
    }

    @After
    fun tearDown() {
        offlineCountryStore.directory.deleteRecursively()
    }

    @Test
    fun drawsARoutedTrailAndFindsPlacesFromTheDownloadedAreaWithNoSignal() {
        ActivityScenario.launch<MainActivity>(noSignalIntent()).use { _ ->
            val renderer = trailMapRenderer as FakeTrailMapRenderer
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.MAP_TRAIL_MAKER_BUTTON),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_TRAIL_MAKER_BUTTON).performClick()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.TRAIL_MAKER_SCREEN),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )

            // Two stops at either end of the shore path: the leg follows the downloaded trail graph.
            addStopViaMapDrop(renderer, SHORE_PATH.first())
            addStopViaMapDrop(renderer, SHORE_PATH.last())
            // Wait on semantics, which idles the main looper the answer resumes on off the disk read.
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.TRAIL_DRAFT_ROUTE_TIME),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            val leg = requireNotNull(renderer.lastTrailDraftOverlay.value?.legs?.single())
            assertThat(leg.snap).isEqualTo(TrailLegSnap.Snapped)
            for (bend in SHORE_PATH.subList(1, SHORE_PATH.size - 1)) {
                assertThat(leg.coordinates.minOf { RouteGeometry.distanceMeters(it, bend) }).isLessThan(1.0)
            }

            composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_SAVE).assertIsEnabled().performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.TRAIL_DRAFT_NAME))
            composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_NAME).performTextReplacement("Shore Walk")
            composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_NAME_SAVE).performClick()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            composeRule.waitUntilAtLeastOneExists(hasText("Shore Walk"), timeoutMillis = JOURNEY_WAIT_MILLIS)

            // Places Around Trail is answered by the area's places file, with Overpass refused too.
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN).performScrollToKey("places")
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_PLACE_SEARCH).performClick()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.PLACES_AROUND_SCREEN),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.PLACES_AROUND_ON_TRAIL),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            composeRule.waitUntilAtLeastOneExists(hasText("Lakeshore Hut"))
            assertThat(renderer.lastTrailPlacesOverlay.value?.candidates?.map { it.name })
                .containsAtLeast("Lakeshore Hut", "Thumsee Kopf")
        }
    }

    @Test
    fun namesStopsAfterTheDownloadedHutAndPathWithNoSignal() {
        ActivityScenario.launch<MainActivity>(noSignalIntent()).use { _ ->
            val renderer = trailMapRenderer as FakeTrailMapRenderer
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.MAP_TRAIL_MAKER_BUTTON),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_TRAIL_MAKER_BUTTON).performClick()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.TRAIL_MAKER_SCREEN),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )

            // The start stands on the shore path, far from any place; the end beside the hut.
            addStopViaMapDrop(renderer, SHORE_PATH.first())
            addStopViaMapDrop(renderer, SHORE_PATH[2])

            // The geocoder is refused with no signal, so the names come from the downloaded area.
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.trailDraftPoint(2)) and hasText("Lakeshore Hut", substring = true),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.trailDraftPoint(1)) and hasText("Thumsee Shore Path", substring = true),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            // The numbered pins say what the rows say.
            composeRule.waitUntil(timeoutMillis = JOURNEY_WAIT_MILLIS) {
                ShadowLooper.idleMainLooper()
                renderer.lastTrailDraftOverlay.value?.pins?.map { it.label } ==
                    listOf("Thumsee Shore Path, Start", "Lakeshore Hut, Destination")
            }
        }
    }

    private fun addStopViaMapDrop(renderer: FakeTrailMapRenderer, coordinate: GeoCoordinate) {
        composeRule.runOnIdle { renderer.simulateTrailDraftLongPress(coordinate) }
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.TRAIL_PLACE_ADD_STOP))
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_PLACE_ADD_STOP).performClick()
        composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.TRAIL_PLACE_SHEET))
    }

    /** Writes the area into the device's store as a download from an earlier launch left it. */
    private fun seedDownloadedArea() {
        val start = TrailGraphSquareGrid.regionContaining(SHORE_PATH.first())
        val pathSquare = shorePathSquare().encode()
        val routing = PMTilesWriter.buildArchive(
            tiles = neighborhood().map { (dx, dy) ->
                val region = TrailGraphRegion(zoom = start.zoom, x = start.x + dx, y = start.y + dy)
                PMTilesWriter.TileSpec(z = region.zoom, x = region.x, y = region.y, payload = pathSquare)
            }
        )
        val home = PlaceSquareGrid.squaresCovering(PlaceSearchBox(47.72, 12.83, 47.72, 12.83)).single()
        val places = PMTilesWriter.buildArchive(
            tiles = neighborhood().map { (dx, dy) ->
                val payload = if (dx == 0 && dy == 0) thumseePlaces() else PlaceSquareFile(emptyList())
                PMTilesWriter.TileSpec(
                    z = PlaceSquareGrid.ARCHIVE_ZOOM,
                    x = home.column + dx,
                    y = home.row + dy,
                    payload = payload.encode()
                )
            }
        )
        val basemap = PMTilesWriter.buildArchive(
            tiles = listOf(PMTilesWriter.TileSpec(z = 14, x = 8776, y = 5754, payload = "z14".encodeToByteArray()))
        )
        val archives = listOf(
            Triple(OfflineFileRole.BASEMAP, "DE-$BUILD.pmtiles", basemap),
            Triple(OfflineFileRole.ROUTING, "DE-routing-$BUILD.pmtiles", routing),
            Triple(OfflineFileRole.PLACES, "DE-places-$BUILD.pmtiles", places)
        )
        val files = archives.map { (role, name, bytes) ->
            val zooms = when (role) {
                OfflineFileRole.ROUTING -> TrailGraphSquareGrid.REGION_ZOOM..TrailGraphSquareGrid.REGION_ZOOM
                OfflineFileRole.PLACES -> PlaceSquareGrid.ARCHIVE_ZOOM..PlaceSquareGrid.ARCHIVE_ZOOM
                else -> 0..14
            }
            OfflineCountryFile(
                role = role,
                path = "countries/$name",
                byteCount = bytes.size.toLong(),
                sha256 = OfflineCountryDigest.sha256Hex(bytes),
                minimumZoom = zooms.first,
                maximumZoom = zooms.last
            )
        }
        val germany = OfflineCountry(
            id = "DE",
            build = BUILD,
            schema = 4,
            bounds = OfflineBounds(west = 5.8, south = 47.2, east = 15.1, north = 55.1),
            files = files
        )
        offlineCountryStore.prepare()
        files.zip(archives).forEach { (file, archive) -> offlineCountryStore.fileFor(file).writeBytes(archive.third) }
        offlineCountryStore.writeInstalled(listOf(InstalledCountryRecord(germany, installedAtEpochMillis = 1L)))
    }

    private fun neighborhood(): List<Pair<Int, Int>> = (-1..1).flatMap { dx -> (-1..1).map { dy -> dx to dy } }

    private fun shorePathSquare(): TrailGraphSquareFile = TrailGraphSquareFile(
        ways = listOf(
            TrailGraphSquareFile.Way(
                id = 42L,
                highway = "path",
                tags = mapOf(TrailGraphSquareFile.Tag.NAME to "Thumsee Shore Path"),
                nodes = SHORE_PATH.mapIndexed { index, point ->
                    TrailGraphSquareFile.Node(
                        id = 420L + index,
                        latitude = (point.latitude * MICRODEGREES).roundToInt(),
                        longitude = (point.longitude * MICRODEGREES).roundToInt()
                    )
                }
            )
        )
    )

    private fun thumseePlaces(): PlaceSquareFile = PlaceSquareFile(
        places = listOf(
            PlaceSquareFile.Place(
                element = PlaceSquareFile.Element.NODE,
                id = 9_200_001L,
                point = PlaceSquareFile.Point(latitude = 47_722_500, longitude = 12_830_100),
                tags = mapOf("tourism" to "alpine_hut", "name" to "Lakeshore Hut")
            ),
            PlaceSquareFile.Place(
                element = PlaceSquareFile.Element.NODE,
                id = 9_200_002L,
                point = PlaceSquareFile.Point(latitude = 47_721_000, longitude = 12_834_000),
                tags = mapOf("natural" to "peak", "name" to "Thumsee Kopf", "ele" to "712")
            )
        )
    )

    private fun noSignalIntent(): Intent {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return Intent(context, MainActivity::class.java).apply {
            putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
            putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, "true")
            putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
            putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
            putExtra(LaunchConfigReader.EXTRA_OFFLINE_COUNTRIES, OfflineCountriesLaunchScenarios.NO_SIGNAL)
        }
    }

    private companion object {
        const val BUILD = "20261201"
        const val MICRODEGREES = 1_000_000.0

        /** The path along the Thumsee's shore, at whole microdegrees as a square stores it. */
        val SHORE_PATH = listOf(
            GeoCoordinate(latitude = 47.71842, longitude = 12.831774),
            GeoCoordinate(latitude = 47.72, longitude = 12.8312),
            GeoCoordinate(latitude = 47.722, longitude = 12.8302),
            GeoCoordinate(latitude = 47.724008, longitude = 12.829098)
        )
    }
}
