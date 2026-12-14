package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * The hiking-routes squares: which level a zoom draws from, which squares a box needs, and what
 * they are called — the names every installed build asks the tile server for (ported from the iOS
 * app's `RouteSquareGridTests`).
 */
class RouteSquareGridTest {
    @Test
    fun eachZoomDrawsFromItsLevelAndNothingShallowerThanZoomSeven() {
        val expected = mapOf(
            6 to null,
            7 to RouteSquareLevel.OVERVIEW,
            9 to RouteSquareLevel.OVERVIEW,
            10 to RouteSquareLevel.REGION,
            11 to RouteSquareLevel.REGION,
            12 to RouteSquareLevel.AREA,
            13 to RouteSquareLevel.AREA,
            14 to RouteSquareLevel.DETAIL,
            18 to RouteSquareLevel.DETAIL,
            21 to RouteSquareLevel.DETAIL
        )
        for ((zoom, level) in expected) {
            assertThat(RouteSquareLevel.forZoom(zoom)).isEqualTo(level)
        }
    }

    @Test
    fun levelSquaresCoverTheWorldExactly() {
        assertThat(RouteSquareLevel.entries.map { it.squareDegrees }).containsExactly(4.0, 1.0, 0.5, 0.25).inOrder()
        for (level in RouteSquareLevel.entries) {
            assertThat(level.rowCount * level.squareDegrees).isEqualTo(180.0)
            assertThat(level.columnCount * level.squareDegrees).isEqualTo(360.0)
        }
    }

    /** A level's squares are tiles of the `routes` archive at the shallowest zoom that holds them all. */
    @Test
    fun eachLevelIsStoredAtTheShallowestArchiveZoomThatHoldsItsGrid() {
        assertThat(RouteSquareLevel.entries.map { it.archiveZoom }).containsExactly(7, 9, 10, 11).inOrder()
        for (level in RouteSquareLevel.entries) {
            val side = 1 shl level.archiveZoom
            assertThat(side).isAtLeast(maxOf(level.rowCount, level.columnCount))
            assertThat(side / 2).isLessThan(maxOf(level.rowCount, level.columnCount))
            assertThat(RouteSquareLevel.forArchiveZoom(level.archiveZoom)).isEqualTo(level)
        }
    }

    @Test
    fun recordNamesAreGenerationLevelRowAndColumn() {
        val detail = RouteSquareGrid.square(RouteSquareLevel.DETAIL, latitude = 47.55, longitude = 12.98)
        assertThat(RouteSquareGrid.recordName(detail)).isEqualTo("routes1_z14_550_771")
        val overview = RouteSquareGrid.square(RouteSquareLevel.OVERVIEW, latitude = 47.55, longitude = 12.98)
        assertThat(RouteSquareGrid.recordName(overview)).isEqualTo("routes1_z7_34_48")
    }

    @Test
    fun everyLevelsNamesReadBackAsTheSquaresTheyName() {
        val points = listOf(47.55 to 12.98, -33.9 to 151.2, 89.99 to -179.99, -90.0 to 180.0)
        for (level in RouteSquareLevel.entries) {
            for ((latitude, longitude) in points) {
                val square = RouteSquareGrid.square(level, latitude, longitude)
                assertThat(RouteSquareGrid.squareNamed(RouteSquareGrid.recordName(square))).isEqualTo(square)
            }
        }
    }

    @Test
    fun namesThatAreNotThisGenerationsSquaresAreRefused() {
        val foreign = listOf(
            "routes1_manifest",
            "trails1_550_771",
            "routes2_z14_550_771",
            "routes1_z15_550_771",
            "routes1_z14_720_771",
            "routes1_z14_550_1440",
            "routes1_z14_-1_771",
            "routes1_z14_550",
            "routes1_z14_0550_771",
            "../routes1_z14_550_771"
        )
        for (name in foreign) {
            assertThat(RouteSquareGrid.squareNamed(name)).isNull()
        }
    }

    @Test
    fun aBoxNeedsEverySquareItOverlapsAndASquaresBoundsHoldItsOwnCorner() {
        val squares = RouteSquareGrid.squaresCovering(
            RouteSquareLevel.DETAIL,
            south = 47.4,
            west = 12.9,
            north = 47.6,
            east = 13.1
        )
        assertThat(squares.map { it.row }.toSet()).containsExactly(549, 550)
        assertThat(squares.map { it.column }.toSet()).containsExactly(771, 772)
        assertThat(squares).hasSize(4)
        for (square in squares) {
            val bounds = square.bounds
            assertThat(RouteSquareGrid.square(RouteSquareLevel.DETAIL, bounds.southLat, bounds.westLon))
                .isEqualTo(square)
        }
    }

    @Test
    fun aBoxPastTheAntimeridianWrapsToTheSquaresAcrossIt() {
        val squares = RouteSquareGrid.squaresCovering(
            RouteSquareLevel.AREA,
            south = -16.9,
            west = 179.8,
            north = -16.8,
            east = 180.2
        )
        assertThat(squares.map { it.column }).containsExactly(RouteSquareLevel.AREA.columnCount - 1, 0)
    }

    @Test
    fun aBoxThatIsNotOneNeedsNothing() {
        assertThat(RouteSquareGrid.squaresCovering(RouteSquareLevel.AREA, 48.0, 12.0, 47.0, 13.0)).isEmpty()
        assertThat(RouteSquareGrid.squaresCovering(RouteSquareLevel.AREA, Double.NaN, 12.0, 47.0, 13.0)).isEmpty()
    }

    @Test
    fun networksOrderFromLocalToInternationalWithTheUntaggedLeastOfAll() {
        assertThat(RouteNetwork.fromTag("iwn")).isEqualTo(RouteNetwork.INTERNATIONAL)
        assertThat(RouteNetwork.fromTag("nwn")).isEqualTo(RouteNetwork.NATIONAL)
        assertThat(RouteNetwork.fromTag("rwn")).isEqualTo(RouteNetwork.REGIONAL)
        assertThat(RouteNetwork.fromTag("lwn")).isEqualTo(RouteNetwork.LOCAL)
        assertThat(RouteNetwork.fromTag(null)).isEqualTo(RouteNetwork.OTHER)
        assertThat(RouteNetwork.fromTag("Local")).isEqualTo(RouteNetwork.OTHER)
        assertThat(RouteNetwork.entries.map { it.rank }).containsExactly(0, 1, 2, 3, 4).inOrder()
        assertThat(RouteNetwork.fromRank(5)).isNull()
    }

    @Test
    fun aLevelFilesTheNetworksItsZoomsDraw() {
        assertThat(RouteSquareLevel.OVERVIEW.minimumNetwork).isEqualTo(RouteNetwork.NATIONAL)
        assertThat(RouteSquareLevel.REGION.minimumNetwork).isEqualTo(RouteNetwork.REGIONAL)
        assertThat(RouteSquareLevel.AREA.minimumNetwork).isEqualTo(RouteNetwork.OTHER)
        assertThat(RouteSquareLevel.DETAIL.minimumNetwork).isEqualTo(RouteNetwork.OTHER)
    }
}
