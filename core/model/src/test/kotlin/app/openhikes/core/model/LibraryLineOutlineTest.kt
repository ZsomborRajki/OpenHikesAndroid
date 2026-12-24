package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import java.security.MessageDigest
import java.util.HexFormat
import java.util.Random
import kotlin.math.sin
import org.junit.Test

class LibraryLineOutlineTest {
    @Test
    fun dropsDenseWalkingFixesPreservesEndpointsAndRespectsMaximumPointBudget() {
        val denseSwitchbacks = (0..1_200).map { step ->
            val lat = 47.60 + step * 0.00008
            val lon = 12.90 + sin(step / 25.0) * 0.004
            RouteCoordinate(latitude = lat, longitude = lon)
        }
        val runs = LibraryLineOutline.runs(denseSwitchbacks)
        assertThat(runs).hasSize(1)
        val outline = runs.single()
        assertThat(outline.size).isAtMost(LibraryLineOutline.MAXIMUM_POINTS)
        assertThat(outline.first()).isEqualTo(denseSwitchbacks.first().coordinate)
        assertThat(outline.last()).isEqualTo(denseSwitchbacks.last().coordinate)
    }

    @Test
    fun preservesOutAndBackTurnaroundPoint() {
        val start = RouteCoordinate(47.600, 12.900)
        val turnaround = RouteCoordinate(47.610, 12.900)
        val end = RouteCoordinate(47.600, 12.900)
        val runs = LibraryLineOutline.runs(listOf(start, turnaround, end), maximumPoints = 3)
        assertThat(runs.single()).containsExactly(start.coordinate, turnaround.coordinate, end.coordinate).inOrder()
    }

    @Test
    fun omitsExcessShortPiecesWithoutBridgingPauseBoundaries() {
        val route = buildList {
            for (segment in 0 until 34) {
                val baseLat = 47.0 + segment * 0.002
                val pieceSpan = if (segment == 33) 0.0001 else 0.001
                val boundary = if (segment == 0) null else RouteBoundary.PAUSED
                add(RouteCoordinate(baseLat, 12.0, boundary = boundary))
                add(RouteCoordinate(baseLat + pieceSpan, 12.0))
            }
        }
        val runs = LibraryLineOutline.runs(route, maximumPoints = 256, pauseBudget = 32)
        assertThat(runs).hasSize(33)
        assertThat(runs.sumOf { it.size }).isAtMost(256)

        // Midpoint of the 33rd (~111 m) pause gap must NOT be hittable.
        val line = LibraryLine(HikeId("gpx-33-pauses"), RouteTint.DEFAULT_HEX, runs)
        val droppedGapMidpoint = GeoCoordinate(47.0 + 32 * 0.002 + 0.0015, 12.0)
        assertThat(LibraryLineHitTest.nearestHikeId(droppedGapMidpoint, zoom = 16.0, lines = listOf(line))).isNull()

        // Even with pauseBudget = 0, a pause is never bridged (only the piece the hike began on is kept).
        val singlePiece = LibraryLineOutline.runs(route, maximumPoints = 256, pauseBudget = 0)
        assertThat(singlePiece).hasSize(1)
        assertThat(singlePiece.single()).hasSize(2)
        assertThat(singlePiece.single().first().latitude).isEqualTo(47.0)
    }

    @Test
    fun keepsTheShortFirstPieceSoTheOutlineStillStartsWhereTheHikeDid() {
        val route = buildList {
            for (segment in 0 until 34) {
                val baseLat = 47.0 + segment * 0.002
                val pieceSpan = if (segment == 0) 0.0001 else 0.001
                val boundary = if (segment == 0) null else RouteBoundary.PAUSED
                add(RouteCoordinate(baseLat, 12.0, boundary = boundary))
                add(RouteCoordinate(baseLat + pieceSpan, 12.0))
            }
        }

        val runs = LibraryLineOutline.runs(route, maximumPoints = 256, pauseBudget = 32)

        assertThat(runs).hasSize(33)
        assertThat(runs.first().first()).isEqualTo(GeoCoordinate(47.0, 12.0))
        assertThat(HikeLineSketch.fit(runs)?.runs).hasSize(33)
    }

    @Test
    fun skipsPointsOffTheGlobeInsteadOfFailingOnThem() {
        // A route from elsewhere with broken points, in more pieces than the budget keeps.
        val route = listOf(
            RouteCoordinate(latitude = 47.0, longitude = 12.0),
            RouteCoordinate(latitude = Double.NaN, longitude = 12.0),
            RouteCoordinate(latitude = 47.001, longitude = 12.0),
            RouteCoordinate(latitude = 47.002, longitude = 12.0, boundary = RouteBoundary.PAUSED),
            RouteCoordinate(latitude = 200.0, longitude = 12.0),
            RouteCoordinate(latitude = 47.003, longitude = Double.POSITIVE_INFINITY),
            RouteCoordinate(latitude = 47.004, longitude = 12.0, boundary = RouteBoundary.PAUSED),
            RouteCoordinate(latitude = 47.01, longitude = 12.0)
        )

        val runs = LibraryLineOutline.runs(route, pauseBudget = 1)

        assertThat(runs).containsExactly(
            listOf(GeoCoordinate(47.0, 12.0), GeoCoordinate(47.001, 12.0)),
            listOf(GeoCoordinate(47.004, 12.0), GeoCoordinate(47.01, 12.0))
        ).inOrder()
    }

    /**
     * Outlines are kept from one launch to the next, under [LibraryLineOutline.RULE_VERSION]. If this
     * fails, the rule answers something else than it did: raise the version, or hikers go on seeing
     * the old outlines, and put the new digest beside it.
     */
    @Test
    fun theOutlineOfARouteChangesOnlyWithTheRuleVersion() {
        val random = Random(793)
        var latitude = 47.0
        var longitude = 179.99
        // More pieces than the pause budget keeps, over the antimeridian, with fixes on top of each other.
        val route = List(4_000) { index ->
            latitude += (random.nextDouble() - 0.45) * 0.0001
            longitude += (random.nextDouble() - 0.4) * 0.0001
            if (longitude > 180.0) longitude -= 360.0
            RouteCoordinate(latitude, longitude, boundary = if (index % 90 == 89) RouteBoundary.PAUSED else null)
        }

        val digest = MessageDigest.getInstance("SHA-256")
        LibraryLineOutline.runs(route).forEach { run -> digest.update(run.joinToString().toByteArray()) }

        assertThat(LibraryLineOutline.RULE_VERSION to HexFormat.of().formatHex(digest.digest()))
            .isEqualTo(1 to "7266a45f68f73984476e58858a49efe36dcf89d7bf98b156b49afd7a8caea6b7")
    }

    @Test
    fun hitTestMatchesAntimeridianCrossingSegmentAtZoom16() {
        val seamLine = LibraryLine(
            hikeId = HikeId("seam"),
            tintHex = RouteTint.DEFAULT_HEX,
            runs = listOf(listOf(GeoCoordinate(0.0, 179.999), GeoCoordinate(0.0, -179.999)))
        )

        assertThat(LibraryLineHitTest.nearestHikeId(GeoCoordinate(0.0, 180.0), zoom = 16.0, lines = listOf(seamLine)))
            .isEqualTo(HikeId("seam"))
        assertThat(LibraryLineHitTest.nearestHikeId(GeoCoordinate(0.0, -180.0), zoom = 16.0, lines = listOf(seamLine)))
            .isEqualTo(HikeId("seam"))
        assertThat(LibraryLineHitTest.nearestHikeId(GeoCoordinate(0.0, 0.0), zoom = 16.0, lines = listOf(seamLine)))
            .isNull()
    }

    @Test
    fun hitTestPicksNearestLineWithinZoomToleranceAndPrefersNewestOnTie() {
        val newerLine = LibraryLine(
            hikeId = HikeId("newer"),
            tintHex = RouteTint.DEFAULT_HEX,
            runs = listOf(listOf(GeoCoordinate(47.600, 12.900), GeoCoordinate(47.600, 12.910)))
        )
        val olderLine = LibraryLine(
            hikeId = HikeId("older"),
            tintHex = RouteTint.palette[1],
            runs = listOf(listOf(GeoCoordinate(47.605, 12.900), GeoCoordinate(47.605, 12.910)))
        )
        val lines = listOf(newerLine, olderLine)

        assertThat(LibraryLineHitTest.nearestHikeId(GeoCoordinate(47.6001, 12.905), zoom = 14.0, lines = lines))
            .isEqualTo(HikeId("newer"))
        assertThat(LibraryLineHitTest.nearestHikeId(GeoCoordinate(47.6051, 12.905), zoom = 14.0, lines = lines))
            .isEqualTo(HikeId("older"))
        assertThat(LibraryLineHitTest.nearestHikeId(GeoCoordinate(47.700, 12.905), zoom = 14.0, lines = lines))
            .isNull()

        val overlappingOlder = newerLine.copy(hikeId = HikeId("older-same"))
        assertThat(
            LibraryLineHitTest.nearestHikeId(
                GeoCoordinate(47.600, 12.905),
                zoom = 14.0,
                lines = listOf(newerLine, overlappingOlder)
            )
        ).isEqualTo(HikeId("newer"))
    }
}
