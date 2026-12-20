package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class CuratedTrailQueryTest {
    @Test
    fun smallAreaUsesSingleOverpassRequestAndWideAreaRefusesOverpass() {
        val small = CommunitySearchArea(
            center = GeoCoordinate(47.65, 13.0),
            radiusMeters = 5_000.0
        )
        val smallRequest = CuratedTrailQuery.areaRequest(small) as CuratedTrailQuery.AreaRequest.Boxes
        assertThat(smallRequest.singleRequest).isTrue()
        assertThat(smallRequest.allowsOverpass).isTrue()

        val medium = CommunitySearchArea(
            center = GeoCoordinate(47.65, 13.0),
            radiusMeters = 25_000.0
        )
        val mediumRequest = CuratedTrailQuery.areaRequest(medium) as CuratedTrailQuery.AreaRequest.Boxes
        assertThat(mediumRequest.singleRequest).isFalse()
        assertThat(mediumRequest.allowsOverpass).isTrue()

        val wide = CommunitySearchArea(
            center = GeoCoordinate(47.65, 13.0),
            radiusMeters = 75_000.0
        )
        val wideRequest = CuratedTrailQuery.areaRequest(wide) as CuratedTrailQuery.AreaRequest.Boxes
        assertThat(wideRequest.allowsOverpass).isFalse()
        assertThat(CuratedTrailQuery.overpassAreaRequest(wide))
            .isEqualTo(CuratedTrailQuery.AreaRequest.Refused(CuratedTrailSearchRefusal.WIDER_THAN_OVERPASS))

        val tooWide = CommunitySearchArea(
            center = GeoCoordinate(47.65, 13.0),
            radiusMeters = 120_000.0
        )
        assertThat(CuratedTrailQuery.areaRequest(tooWide))
            .isEqualTo(CuratedTrailQuery.AreaRequest.Refused(CuratedTrailSearchRefusal.TOO_WIDE))
    }

    @Test
    fun explicitBoundsAreSearchedAsGivenAndSplitAtTheAntimeridian() {
        // A tilted view reaches farther north than south of its center; the box follows the bounds.
        val tilted = CommunitySearchArea(
            center = GeoCoordinate(47.62, 12.97),
            radiusMeters = 5_000.0,
            bounds = GeoBoundingBox(southLat = 47.60, westLon = 12.93, northLat = 47.70, eastLon = 13.01)
        )
        val box = CuratedTrailQuery.searchBoxes(tilted).single()
        assertThat(
            listOf(box.south, box.west, box.north, box.east)
        ).containsExactly(47.60, 12.93, 47.70, 13.01).inOrder()

        val wrapped = tilted.copy(
            center = GeoCoordinate(-16.8, 179.95),
            bounds = GeoBoundingBox(southLat = -16.9, westLon = 179.9, northLat = -16.7, eastLon = -179.9)
        )
        val halves = CuratedTrailQuery.searchBoxes(wrapped)
        assertThat(halves).hasSize(2)
        assertThat(halves[0].west).isWithin(1e-9).of(179.9)
        assertThat(halves[0].east).isEqualTo(180.0)
        assertThat(halves[1].west).isEqualTo(-180.0)
        assertThat(halves[1].east).isWithin(1e-9).of(-179.9)
    }

    @Test
    fun splitsBoxesAcrossAntimeridianAndFormatsOverpassQueries() {
        val area = CommunitySearchArea(center = GeoCoordinate(-16.8, 179.95), radiusMeters = 15_000.0)
        val boxes = CuratedTrailQuery.searchBoxes(area)
        assertThat(boxes).hasSize(2)
        assertThat(boxes[0].east).isEqualTo(180.0)
        assertThat(boxes[1].west).isEqualTo(-180.0)

        val listing = CuratedTrailQuery.listingQuery(boxes)
        assertThat(listing).contains("out tags bb;")
        val withLines = CuratedTrailQuery.listingWithLinesQuery(boxes)
        assertThat(withLines).contains("out geom;")
        val geom = CuratedTrailQuery.geometryQuery(listOf(42L, 99L, 42L))
        assertThat(geom).contains("rel(id:42,99);")
    }

    @Test
    fun usesVisibleSpanForSearchBoxesAndSingleOverpassRequestShape() {
        val viewport = CommunitySearchArea(
            center = GeoCoordinate(47.65, 13.0),
            radiusMeters = CommunityQueryPolicy.MINIMUM_RADIUS_METERS,
            visibleSpan = CommunityVisibleSpan(latitudeDelta = 0.02, longitudeDelta = 0.04)
        )
        val request = CuratedTrailQuery.areaRequest(viewport) as CuratedTrailQuery.AreaRequest.Boxes
        assertThat(request.boxes).hasSize(1)
        val box = request.boxes.single()
        assertThat(box.north - box.south).isWithin(1e-6).of(0.02)
        assertThat(box.east - box.west).isWithin(1e-6).of(0.04)
        assertThat(request.singleRequest).isTrue()
        assertThat(request.allowsOverpass).isTrue()
    }
}
