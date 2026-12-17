package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.pow
import org.junit.Test

class WalkShareMapViewTest {
    /** About 4.5 km north and 1.5 km east in the Alps. */
    private val tall = listOf(
        GeoCoordinate(latitude = 47.40, longitude = 11.00),
        GeoCoordinate(latitude = 47.42, longitude = 11.01),
        GeoCoordinate(latitude = 47.44, longitude = 11.02)
    )

    @Test
    fun theTrailStaysBelowTheMapsCreditOnEveryShape() {
        for (format in WalkShareFormat.entries) {
            val view = WalkShareMapView.around(WalkShareMapTrack(lines = listOf(tall), walked = emptyList()), format)!!
            val top = tall.minOf { view.project(it).y }

            assertThat(top).isAtLeast(WalkShareMapView.CREDIT_DEPTH - 1e-6)
            // Where the card is tall enough, the frame is the poster's own.
            val poster = WalkShareMapPoster.trailFrame(view.card)
            if (poster.y >= WalkShareMapView.CREDIT_DEPTH) {
                assertThat(WalkShareMapView.trailFrame(view.card)).isEqualTo(poster)
            }
        }
    }

    @Test
    fun theTrailFillsTheFramesTighterSideAndIsCenteredInIt() {
        for (format in WalkShareFormat.entries) {
            val view = WalkShareMapView.around(WalkShareMapTrack(lines = listOf(tall), walked = emptyList()), format)!!
            val placed = tall.map(view::project)
            val frame = WalkShareMapView.trailFrame(view.card)
            val top = placed.minOf { it.y }
            val bottom = placed.maxOf { it.y }
            val left = placed.minOf { it.x }
            val right = placed.maxOf { it.x }

            // North up, and the trail fills the frame along its tighter side.
            assertThat(placed.last().y).isLessThan(placed.first().y)
            val fillsHeight = abs((bottom - top) - frame.height) < 1e-6
            val fillsWidth = abs((right - left) - frame.width) < 1e-6
            assertThat(fillsHeight || fillsWidth).isTrue()
            assertThat(bottom - top).isAtMost(frame.height + 1e-6)
            assertThat(right - left).isAtMost(frame.width + 1e-6)
            assertThat((left + right) / 2.0).isWithin(1e-6).of(frame.midX)
            assertThat((top + bottom) / 2.0).isWithin(1e-6).of(frame.midY)
        }
    }

    @Test
    fun theCameraPointsAtTheCardsMiddleAtTheMapsOwnScale() {
        val view = WalkShareMapView.around(
            WalkShareMapTrack(lines = listOf(tall), walked = emptyList()),
            WalkShareFormat.STORY
        )!!
        val middle = view.project(view.center)

        assertThat(middle.x).isWithin(1e-6).of(view.card.width / 2.0)
        assertThat(middle.y).isWithin(1e-6).of(view.card.height / 2.0)
        // At that zoom a MapLibre world is exactly as wide as the card's units say it is.
        assertThat(WalkShareMapView.MAPLIBRE_WORLD_UNITS * 2.0.pow(view.zoom) * view.scale).isWithin(1e-9).of(1.0)
    }

    @Test
    fun aShortWalkShowsAtLeastTheLeastGroundAndNoMore() {
        val short = listOf(
            GeoCoordinate(latitude = 47.40, longitude = 11.00),
            GeoCoordinate(latitude = 47.4001, longitude = 11.0001)
        )
        val view = WalkShareMapView.around(
            WalkShareMapTrack(lines = listOf(short), walked = emptyList()),
            WalkShareFormat.SQUARE
        )!!
        val frame = WalkShareMapView.trailFrame(view.card)
        val metersAcrossFrame = minOf(frame.width, frame.height) * view.scale *
            WalkShareMapView.EQUATOR_METERS * cos(Math.toRadians(47.40005))

        assertThat(metersAcrossFrame).isWithin(1.0).of(WalkShareMapView.MINIMUM_SPAN_METERS)
    }

    @Test
    fun aTrailAcrossTheAntimeridianIsTheFewKilometersItCovers() {
        val crossing = listOf(
            GeoCoordinate(latitude = -16.80, longitude = 179.99),
            GeoCoordinate(latitude = -16.81, longitude = -179.99)
        )
        val view = WalkShareMapView.around(
            WalkShareMapTrack(lines = listOf(crossing), walked = emptyList()),
            WalkShareFormat.PORTRAIT
        )!!
        val placed = crossing.map(view::project)
        val frame = WalkShareMapView.trailFrame(view.card)

        // East of the start, inside the frame, not across the whole world.
        assertThat(placed[1].x).isGreaterThan(placed[0].x)
        assertThat(placed[1].x - placed[0].x).isAtMost(frame.width + 1e-6)
        assertThat(abs(view.center.longitude)).isGreaterThan(179.9)
        assertThat(view.zoom).isGreaterThan(10.0)
    }

    @Test
    fun aPauseSplitsTheTrackAndTheWalkedStretchesFollowAnUnchangedRoute() {
        val route = (0..5).map { index ->
            RouteCoordinate(
                latitude = 47.40 + index * 0.002,
                longitude = 11.00 + index * 0.001,
                elevationMeters = 500.0,
                timestampEpochMillis = index * 60_000L,
                boundary = if (index == 3) RouteBoundary.PAUSED else null
            )
        }
        val profile = RouteProfile.from(route)
        val walk = HikeWalk(
            id = "w",
            hikeId = HikeId("h"),
            startedAtEpochMillis = 0L,
            endedAtEpochMillis = 1L,
            distanceMeters = profile.totalDistanceMeters / 2.0,
            durationSeconds = 60.0,
            coveredIntervals = listOf(0.0, profile.totalDistanceMeters / 4.0),
            furthestDistanceMeters = profile.totalDistanceMeters / 4.0,
            routeDistanceMeters = profile.totalDistanceMeters,
            endReason = TrailWalkEndReason.ENDED,
            routeRevision = TrailWalkRecord.routeRevision(route)
        )

        val matched = WalkShareMapTrack.fromProfile(profile, walk, trailMatchesWalk = true)
        val edited = WalkShareMapTrack.fromProfile(profile, walk, trailMatchesWalk = false)

        assertThat(matched.lines.map { it.size }).containsExactly(3, 3).inOrder()
        assertThat(matched.walked).isNotEmpty()
        assertThat(edited.walked).isEmpty()
        assertThat(WalkShareMapTrack.fromProfile(null, walk, trailMatchesWalk = true).isEmpty).isTrue()
    }

    @Test
    fun theMapLookFollowsTheHikersOwnMap() {
        assertThat(WalkShareMapLook.forMapStyle(MapStyleId.OPENHIKES_DARK)).isEqualTo(WalkShareMapLook.DARK)
        assertThat(WalkShareMapLook.forMapStyle(MapStyleId.OPENHIKES_TERRAIN_DARK)).isEqualTo(WalkShareMapLook.DARK)
        assertThat(WalkShareMapLook.forMapStyle(MapStyleId.OPENHIKES)).isEqualTo(WalkShareMapLook.LIGHT)
        assertThat(WalkShareMapLook.forMapStyle(MapStyleId.OSM_RASTER)).isEqualTo(WalkShareMapLook.LIGHT)
    }

    @Test
    fun theSquaresListedAreTheOnesTheCardCovers() {
        val view = WalkShareMapView.around(
            WalkShareMapTrack(lines = listOf(tall), walked = emptyList()),
            WalkShareFormat.STORY
        )!!
        val zoom = floor(view.zoom).toInt()
        val squares = view.squares(zoom)!!
        val count = 1 shl zoom
        val corners = listOf(
            view.originX to view.originY,
            view.originX + view.card.width * view.scale to view.originY + view.card.height * view.scale
        ).map { (x, y) -> TileAddress(zoom, (x * count).toInt(), (y * count).toInt()) }

        assertThat(squares).containsAtLeastElementsIn(corners)
        assertThat(squares.all { it.z == zoom && it.isValid }).isTrue()
        assertThat(squares.size).isEqualTo(
            (corners[1].x - corners[0].x + 1) * (corners[1].y - corners[0].y + 1)
        )
        // A trail across a continent is not listed square by square.
        assertThat(view.squares(zoom + 6)).isNull()
    }

    @Test
    fun squaresAcrossTheAntimeridianWrapRoundTheWorld() {
        val crossing = listOf(
            GeoCoordinate(latitude = -16.80, longitude = 179.99),
            GeoCoordinate(latitude = -16.81, longitude = -179.99)
        )
        val view = WalkShareMapView.around(
            WalkShareMapTrack(lines = listOf(crossing), walked = emptyList()),
            WalkShareFormat.SQUARE
        )!!
        val zoom = floor(view.zoom).toInt()
        val xs = view.squares(zoom)!!.map { it.x }.toSet()

        assertThat(xs).containsAtLeast(0, (1 shl zoom) - 1)
    }

    @Test
    fun noLineMeansNoMap() {
        assertThat(WalkShareMapView.around(WalkShareMapTrack.Empty, WalkShareFormat.STORY)).isNull()
    }
}
