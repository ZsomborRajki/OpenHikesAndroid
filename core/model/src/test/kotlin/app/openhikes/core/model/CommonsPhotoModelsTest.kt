package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class CommonsPhotoModelsTest {
    @Test
    fun trailPhotosSnapWithinCorridorSpreadAlongRouteAndRespectPerAuthorBudget() {
        val route = listOf(
            RouteCoordinate(47.6000, 13.0000),
            RouteCoordinate(47.6100, 13.0000),
            RouteCoordinate(47.6200, 13.0000),
            RouteCoordinate(47.6300, 13.0000)
        )
        val profile = RouteProfile.from(route)
        val candidates = listOf(
            CommonsPhotoCandidate(1, GeoCoordinate(47.6010, 13.0001)),
            CommonsPhotoCandidate(2, GeoCoordinate(47.6050, 13.0001)),
            CommonsPhotoCandidate(3, GeoCoordinate(47.6120, 13.0001)),
            CommonsPhotoCandidate(4, GeoCoordinate(47.6180, 13.0001)),
            CommonsPhotoCandidate(5, GeoCoordinate(47.6240, 13.0001)),
            CommonsPhotoCandidate(6, GeoCoordinate(47.6240, 13.0002)),
            CommonsPhotoCandidate(7, GeoCoordinate(47.6200, 13.0500)) // far off-route
        )
        val placed = CommonsTrailPhotos.placed(candidates, profile)
        assertThat(placed.map { it.pageId }).doesNotContain(7)

        val authors = mapOf(
            1 to "Alice",
            2 to "Alice",
            3 to "Alice",
            4 to "Alice",
            5 to "Alice",
            6 to "Bob"
        )
        val chosen = CommonsTrailPhotos.chosen(
            placed = placed,
            authors = authors,
            limit = 4,
            routeLengthMeters = profile.totalDistanceMeters
        )
        assertThat(chosen.map { it.pageId }).contains(6)
        assertThat(chosen).isInOrder(compareBy<CommonsTrailPhotos.Placed> { it.distanceAlongRouteMeters })
    }

    @Test
    fun areaPhotosClipToVisibleSpanAndGroupNearbyPins() {
        val area = CommunitySearchArea(
            center = GeoCoordinate(47.6500, 13.0000),
            radiusMeters = 5_000.0,
            visibleSpan = CommunityVisibleSpan(latitudeDelta = 0.04, longitudeDelta = 0.04)
        )
        val asked = CommonsAreaPhotos.asked(area)
        assertThat(asked.radiusMeters).isLessThan(CommonsTrailPhotos.MAXIMUM_RADIUS_METERS)
        val inside = CommonsPhotoCandidate(10, GeoCoordinate(47.6510, 13.0010))
        val outside = CommonsPhotoCandidate(11, GeoCoordinate(47.7000, 13.0010))
        val selected = CommonsAreaPhotos.spread(listOf(inside, outside), area = asked, limit = 16)
        assertThat(selected.map { it.pageId }).containsExactly(10)

        val credit = CommonsPhotoCredit(
            author = "Tester",
            license = CommonsPhotoLicense("CC BY 4.0", null, "https://commons.wikimedia.org/wiki/File:A.jpg")
        )
        val photos = listOf(
            CommonsTrailPhoto(
                "commons:1",
                1,
                GeoCoordinate(47.6500, 13.0000),
                1L,
                "https://upload.wikimedia.org/a.jpg",
                credit
            ),
            CommonsTrailPhoto(
                "commons:2",
                2,
                GeoCoordinate(47.65005, 13.00005),
                2L,
                "https://upload.wikimedia.org/b.jpg",
                credit
            ),
            CommonsTrailPhoto(
                "commons:3",
                3,
                GeoCoordinate(47.6550, 13.0050),
                3L,
                "https://upload.wikimedia.org/c.jpg",
                credit
            )
        )
        val groups = CommonsAreaPhotos.groupNearby(photos)
        assertThat(groups).hasSize(2)
        assertThat(groups[0].count).isEqualTo(2)
        assertThat(groups[1].count).isEqualTo(1)
    }
}
