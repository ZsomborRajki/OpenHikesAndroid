package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class CuratedTrailAssemblerTest {
    @Test
    fun assemblesReversedWaysIntoConnectedLoopAndRejectsFragmentedRelations() {
        val way1 = RawTrailWay(
            role = "",
            coordinates = listOf(
                GeoCoordinate(47.6680, 13.0250),
                GeoCoordinate(47.6720, 13.0200)
            )
        )
        val way2Reversed = RawTrailWay(
            role = "forward",
            coordinates = listOf(
                GeoCoordinate(47.6760, 13.0250),
                GeoCoordinate(47.6720, 13.0200)
            )
        )
        val way3Closing = RawTrailWay(
            role = "",
            coordinates = listOf(
                GeoCoordinate(47.6760, 13.0250),
                GeoCoordinate(47.6681, 13.0250)
            )
        )
        val trail = CuratedTrailAssembler.assemble(
            relationId = 500L,
            title = "Gorge Loop",
            tags = emptyMap(),
            ways = listOf(way1, way2Reversed, way3Closing),
            facts = CuratedTrailFacts()
        )
        assertThat(trail).isNotNull()
        assertThat(trail!!.facts.shape).isEqualTo(TrailShape.LOOP)
        assertThat(trail.route).hasSize(4)

        val fragmented = CuratedTrailAssembler.assemble(
            relationId = 501L,
            title = "Broken Trail",
            tags = emptyMap(),
            ways = listOf(
                RawTrailWay("", listOf(GeoCoordinate(47.600, 13.000), GeoCoordinate(47.605, 13.000))),
                RawTrailWay("", listOf(GeoCoordinate(47.620, 13.000), GeoCoordinate(47.625, 13.000))),
                RawTrailWay("", listOf(GeoCoordinate(47.640, 13.000), GeoCoordinate(47.645, 13.000)))
            ),
            facts = CuratedTrailFacts()
        )
        assertThat(fragmented).isNull()
    }

    @Test
    fun segmentIntersectsBoxDetectsCrossThroughWithoutEndpointsInside() {
        val box = CuratedTrailBoundingBox(south = 47.60, west = 13.00, north = 47.70, east = 13.10)
        assertThat(
            CuratedTrailAssembler.segmentIntersectsBox(
                GeoCoordinate(47.55, 12.95),
                GeoCoordinate(47.75, 13.15),
                box
            )
        ).isTrue()
        assertThat(
            CuratedTrailAssembler.segmentIntersectsBox(
                GeoCoordinate(47.55, 12.80),
                GeoCoordinate(47.75, 12.85),
                box
            )
        ).isFalse()
    }

    @Test
    fun segmentIntersectsBoxHandlesAntimeridianCrossingSegments() {
        val eastSplitBox = CuratedTrailBoundingBox(south = -1.0, west = 179.995, north = 1.0, east = 180.0)
        val westSplitBox = CuratedTrailBoundingBox(south = -1.0, west = -180.0, north = 1.0, east = -179.995)
        val farBox = CuratedTrailBoundingBox(south = -1.0, west = 0.0, north = 1.0, east = 10.0)
        val eastPoint = GeoCoordinate(0.0, 179.99)
        val westPoint = GeoCoordinate(0.0, -179.99)

        assertThat(CuratedTrailAssembler.segmentIntersectsBox(eastPoint, westPoint, eastSplitBox)).isTrue()
        assertThat(CuratedTrailAssembler.segmentIntersectsBox(eastPoint, westPoint, westSplitBox)).isTrue()
        assertThat(CuratedTrailAssembler.segmentIntersectsBox(westPoint, eastPoint, eastSplitBox)).isTrue()
        assertThat(CuratedTrailAssembler.segmentIntersectsBox(westPoint, eastPoint, westSplitBox)).isTrue()
        assertThat(CuratedTrailAssembler.segmentIntersectsBox(eastPoint, westPoint, farBox)).isFalse()
    }
}
