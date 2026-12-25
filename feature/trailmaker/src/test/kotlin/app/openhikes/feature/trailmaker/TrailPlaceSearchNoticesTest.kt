package app.openhikes.feature.trailmaker

import app.openhikes.core.model.PlaceSearchOutage
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class TrailPlaceSearchNoticesTest {
    @Test
    fun placesThatCouldNotBeAskedAreSaidFirstInOpenStreetMapsName() {
        val notice = TrailPlaceSearchNotices.combined(
            places = TrailPlaceSearchNotice.RATE_LIMITED,
            photos = TrailPhotoSearchAnswer.Found,
            placesAsked = true
        )

        assertThat(notice).isEqualTo(TrailPlaceSearchNotice.RATE_LIMITED)
    }

    @Test
    fun photosThatCouldNotBeAskedAreSaidInCommonsNameBesideFoundOrEmptyPlaces() {
        assertThat(
            TrailPlaceSearchNotices.combined(
                places = null,
                photos = TrailPhotoSearchAnswer.Unanswered(PlaceSearchOutage.RATE_LIMITED),
                placesAsked = true
            )
        ).isEqualTo(TrailPlaceSearchNotice.PHOTOS_RATE_LIMITED)
        assertThat(
            TrailPlaceSearchNotices.combined(
                places = TrailPlaceSearchNotice.NOTHING_HERE,
                photos = TrailPhotoSearchAnswer.Unanswered(PlaceSearchOutage.OFFLINE),
                placesAsked = true
            )
        ).isEqualTo(TrailPlaceSearchNotice.PHOTOS_OFFLINE)
        assertThat(
            TrailPlaceSearchNotices.combined(
                places = null,
                photos = TrailPhotoSearchAnswer.Unanswered(PlaceSearchOutage.DATA_SAVER),
                placesAsked = true
            )
        ).isEqualTo(TrailPlaceSearchNotice.PHOTOS_DATA_SAVER)
        assertThat(
            TrailPlaceSearchNotices.combined(
                places = null,
                photos = TrailPhotoSearchAnswer.Unanswered(PlaceSearchOutage.UNAVAILABLE),
                placesAsked = false
            )
        ).isEqualTo(TrailPlaceSearchNotice.PHOTOS_UNAVAILABLE)
    }

    @Test
    fun nothingHereOnlyWhenEverySearchAskedCameBackEmpty() {
        assertThat(
            TrailPlaceSearchNotices.combined(
                places = TrailPlaceSearchNotice.NOTHING_HERE,
                photos = TrailPhotoSearchAnswer.Found,
                placesAsked = true
            )
        ).isNull()
        assertThat(
            TrailPlaceSearchNotices.combined(
                places = TrailPlaceSearchNotice.NOTHING_HERE,
                photos = TrailPhotoSearchAnswer.NoneFound,
                placesAsked = true
            )
        ).isEqualTo(TrailPlaceSearchNotice.NOTHING_HERE)
        assertThat(
            TrailPlaceSearchNotices.combined(
                places = null,
                photos = TrailPhotoSearchAnswer.NoneFound,
                placesAsked = false
            )
        ).isEqualTo(TrailPlaceSearchNotice.NOTHING_HERE)
    }
}
