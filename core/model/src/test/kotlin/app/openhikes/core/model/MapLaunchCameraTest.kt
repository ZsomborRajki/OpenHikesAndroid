package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class MapLaunchCameraTest {
    @Test
    fun aNamedStartOutranksTheHikerAndTheSavedSpotAndSpendsTheGlide() {
        val opening = MapLaunchCamera.opening(
            namedStart = THUMSEE,
            namedStartZoom = 11.0,
            hikerCoordinate = SEEBICHL,
            saved = SAVED
        )

        assertThat(opening).isEqualTo(MapLaunchOpening(MapViewpoint(THUMSEE, 11.0), isOnHiker = true))
    }

    @Test
    fun theHikersKnownPositionOutranksWhereTheMapWasLeft() {
        val opening = MapLaunchCamera.opening(
            namedStart = null,
            namedStartZoom = 11.0,
            hikerCoordinate = SEEBICHL,
            saved = SAVED
        )

        assertThat(opening.viewpoint).isEqualTo(MapViewpoint(SEEBICHL, MapLaunchCamera.HIKER_ZOOM))
        assertThat(opening.isOnHiker).isTrue()
    }

    @Test
    fun withoutAPositionTheMapOpensWhereItWasLeftOrOnTheDefaultSpot() {
        assertThat(MapLaunchCamera.opening(null, 11.0, hikerCoordinate = null, saved = SAVED))
            .isEqualTo(MapLaunchOpening(SAVED, isOnHiker = false))
        assertThat(MapLaunchCamera.opening(null, 11.0, hikerCoordinate = null, saved = null))
            .isEqualTo(MapLaunchOpening(null, isOnHiker = false))
    }

    @Test
    fun theFirstFixMovesTheMapOnlyWhileNothingElseHasClaimedIt() {
        val waiting = MapLaunchOpening(SAVED, isOnHiker = false)

        assertThat(glide(waiting)).isTrue()
        assertThat(glide(MapLaunchOpening(SAVED, isOnHiker = true))).isFalse()
        assertThat(glide(waiting, moved = true)).isFalse()
        assertThat(glide(waiting, framed = true)).isFalse()
        assertThat(glide(waiting, following = true)).isFalse()
    }

    private fun glide(
        opening: MapLaunchOpening,
        moved: Boolean = false,
        framed: Boolean = false,
        following: Boolean = false
    ): Boolean = MapLaunchCamera.mayGlideToFirstFix(
        opening = opening,
        hasHikerMovedMap = moved,
        hasFramedSomething = framed,
        isFollowingHiker = following
    )

    private companion object {
        val THUMSEE = GeoCoordinate(latitude = 47.71842, longitude = 12.83177)
        val SEEBICHL = GeoCoordinate(latitude = 47.7201, longitude = 12.8362)
        val SAVED = MapViewpoint(GeoCoordinate(latitude = 46.5, longitude = 11.3), zoom = 9.0)
    }
}
