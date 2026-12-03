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
}
