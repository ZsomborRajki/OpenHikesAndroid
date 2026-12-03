package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class CommunityQueryPolicyTest {
    @Test
    fun clampsMinimumRadiusRefusesOverCeilingAndOffersAfterMoveOrZoom() {
        val tight = CommunityMapRegion(
            center = GeoCoordinate(47.65, 13.0),
            latitudeDelta = 0.02,
            longitudeDelta = 0.02
        )
        val area = CommunityQueryPolicy.searchArea(tight)
        assertThat(area).isNotNull()
        assertThat(area!!.radiusMeters).isEqualTo(CommunityQueryPolicy.MINIMUM_RADIUS_METERS)
        assertThat(CommunityQueryPolicy.resultLimit(area)).isEqualTo(CommunityQueryPolicy.RESULT_LIMIT)

        val tooWide = CommunityMapRegion(
            center = GeoCoordinate(47.65, 13.0),
            latitudeDelta = 4.0,
            longitudeDelta = 4.0
        )
        assertThat(CommunityQueryPolicy.searchArea(tooWide)).isNull()
        assertThat(CommunityQueryPolicy.onSearchThisArea(tooWide)).isEqualTo(CommunityQueryAction.ZoomIn)

        val wideRegion = CommunityMapRegion(
            center = GeoCoordinate(47.65, 13.0),
            latitudeDelta = 1.0,
            longitudeDelta = 1.0
        )
        val wideArea = CommunityQueryPolicy.searchArea(wideRegion)!!
        assertThat(CommunityQueryPolicy.resultLimit(wideArea)).isEqualTo(CommunityQueryPolicy.WIDE_RESULT_LIMIT)

        val smallMove = tight.copy(center = GeoCoordinate(47.655, 13.0))
        assertThat(CommunityQueryPolicy.shouldOfferSearch(smallMove, area)).isFalse()

        val bigMove = tight.copy(center = GeoCoordinate(47.72, 13.0))
        assertThat(CommunityQueryPolicy.shouldOfferSearch(bigMove, area)).isTrue()

        assertThat(CommunityQueryPolicy.onBrowseOpened(tight, searchedArea = area))
            .isEqualTo(CommunityQueryAction.Stay)
        assertThat(CommunityQueryPolicy.onBrowseOpened(tight, searchedArea = null))
            .isEqualTo(CommunityQueryAction.Fetch(area))
    }
}
