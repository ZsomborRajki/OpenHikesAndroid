package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

class WatchTrailMapTest {
    /** A point [north] and [east] meters from 46° N 8° E. */
    private fun at(north: Double, east: Double) = GeoCoordinate(
        latitude = 46.0 + north / METERS_PER_DEGREE,
        longitude = 8.0 + east / (METERS_PER_DEGREE * COSINE_46)
    )

    private fun trail(points: List<GeoCoordinate>, pauseIndices: List<Int> = emptyList()) = WatchTrail(
        hikeId = "hike",
        title = "Ridge",
        points = points,
        pauseIndices = pauseIndices,
        junctions = emptyList(),
        lengthMeters = 1_000.0,
        toleranceMeters = 2.0,
        sentAtEpochMillis = 1L
    )

    private fun straight(meters: Double) = trail(listOf(at(0.0, 0.0), at(0.0, meters)))

    @Test
    fun aDayHikeIsDrawnAtTheFinestLevelInAFewDozenPictures() {
        val map = WatchTrailMap(straight(8_000.0))

        assertThat(map.detailZoom).isEqualTo(WatchTrailMap.FINEST_ZOOM)
        assertThat(map.detail.size).isIn(30..80)
        assertThat(map.overview.size).isAtMost(9)
        assertThat(map.overviewZoom).isLessThan(map.detailZoom)
        // The overview first: a map half sent shows where the trail goes.
        assertThat(map.squares.take(map.overview.size)).isEqualTo(map.overview)
        assertThat(map.squares).containsNoDuplicates()
    }

    @Test
    fun aLongerTrailIsDrawnCoarserRatherThanInMorePictures() {
        val zooms = listOf(8_000.0, 60_000.0, 250_000.0).map { meters ->
            val map = WatchTrailMap(straight(meters))
            assertWithMessage("$meters m").that(map.detail.size).isAtMost(WatchTrailMap.DETAIL_BUDGET)
            assertWithMessage("$meters m").that(map.detail).isNotEmpty()
            map.detailZoom
        }

        assertThat(zooms).isInStrictOrder(reverseOrder<Int>())
    }

    /** Wherever on the trail the hiker stands, there is a picture under every part of the round screen. */
    @Test
    fun aScreenCenteredOnTheTrailIsAlwaysCovered() {
        val corners = listOf(at(0.0, 0.0), at(900.0, 700.0), at(300.0, 1_900.0), at(-800.0, 1_500.0))
        val map = WatchTrailMap(trail(corners))
        val needed = map.detail.toSet()

        for ((from, to) in map.points.zipWithNext()) {
            for (step in 0..40) {
                val center = WatchMapPoint(from.x + (to.x - from.x) * step / 40, from.y + (to.y - from.y) * step / 40)
                val shown = map.placementsIn(WatchMapWindow(center, map.closeUpRadius), isCloseUp = true)
                assertThat(needed).containsAtLeastElementsIn(shown.map { it.square })
            }
        }
    }

    @Test
    fun theWholeTrailFitsTheOverviewAndItsPicturesCoverTheScreen() {
        val map = WatchTrailMap(trail(listOf(at(0.0, 0.0), at(4_000.0, 1_000.0), at(500.0, 3_000.0))))
        val window = map.overviewWindow

        map.points.forEach { assertThat(it.distanceTo(window.center)).isLessThan(window.radius) }
        assertThat(map.placementsIn(window, isCloseUp = false).map { it.square }).isEqualTo(map.overview)
    }

    /** 5 km ridden by train in a pause: no pictures of the ground between, which is not trail. */
    @Test
    fun groundCrossedInAPauseGetsNoCloseUpPictures() {
        val points = listOf(at(0.0, 0.0), at(0.0, 500.0), at(0.0, 5_500.0), at(0.0, 6_000.0))
        val paused = WatchTrailMap(trail(points, pauseIndices = listOf(2)))
        val walked = WatchTrailMap(trail(points))

        assertThat(paused.walkedRuns).containsExactly(0..1, 2..3).inOrder()
        assertThat(paused.pausedStretches).containsExactly(1..2)
        assertThat(paused.detail.size).isLessThan(walked.detail.size / 2)
        assertThat(walked.detail).containsAtLeastElementsIn(paused.detail)
    }

    @Test
    fun aTrailAcrossTheAntimeridianStaysInOnePiece() {
        val map = WatchTrailMap(trail(listOf(GeoCoordinate(-17.0, 179.99), GeoCoordinate(-17.0, -179.99))))

        val (start, end) = map.points
        assertThat(end.x - start.x).isWithin(1e-9).of(0.02 / 360)
        assertThat(map.squares.all { it.isValid }).isTrue()
        // Both sides of the seam, placed side by side.
        val edge = 1 shl map.detailZoom
        assertThat(map.detail.map { it.x }.toSet()).containsAtLeast(edge - 1, 0)
        val placed = map.placementsIn(WatchMapWindow(WatchMapPoint(1.0, start.y), map.closeUpRadius), isCloseUp = true)
        assertThat(placed.map { it.left }.distinct()).hasSize(2)
        assertThat(placed.maxOf { it.left } - placed.minOf { it.left }).isWithin(1e-12).of(1.0 / edge)
    }

    /** A stroll round one field: the overview is then as near as the close-up, never nearer. */
    @Test
    fun aVeryShortTrailIsNotBlownUp() {
        val map = WatchTrailMap(straight(60.0))

        assertThat(map.overviewZoom).isEqualTo(WatchTrailMap.FINEST_ZOOM)
        assertThat(map.overviewWindow.radius).isWithin(1e-12).of(map.closeUpRadius)
        assertThat(map.squares.size).isAtMost(9)
    }

    /** What the watch keeps came over the wire: it must work out the squares the phone did. */
    @Test
    fun onlyTheLineDecidesThePictures() {
        val sent = trail(listOf(at(0.0, 0.0), at(900.0, 700.0), at(300.0, 1_900.0)), pauseIndices = listOf(2))
        val packedAgain = sent.copy(
            title = "Renamed",
            junctions = listOf(TrailJunction(400.0, JunctionManeuver.KEEP_LEFT, null)),
            sentAtEpochMillis = 99L,
            distanceUnit = DistanceUnit.IMPERIAL
        )

        assertThat(WatchTrailMap(packedAgain).squares).isEqualTo(WatchTrailMap(sent).squares)
    }

    private companion object {
        const val METERS_PER_DEGREE = 111_195.08
        const val COSINE_46 = 0.6947
    }
}
