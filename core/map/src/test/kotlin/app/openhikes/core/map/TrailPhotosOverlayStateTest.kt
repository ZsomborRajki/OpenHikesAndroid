package app.openhikes.core.map

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.PhotoMapPin
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class TrailPhotosOverlayStateTest {
    private val hikeId = HikeId("hike-1")
    private val summit = GeoCoordinate(47.7185, 12.8318)
    private val lake = GeoCoordinate(47.7210, 12.8330)
    private val summitPhoto = HikePhoto(id = "p1", hikeId = hikeId, capturedAtEpochMillis = 1_000L, coordinate = summit)
    private val summitSecond =
        HikePhoto(id = "p2", hikeId = hikeId, capturedAtEpochMillis = 2_000L, coordinate = summit)
    private val lakePhoto = HikePhoto(id = "p3", hikeId = hikeId, capturedAtEpochMillis = 3_000L, coordinate = lake)

    @Test
    fun openPhotoPinOpensThePinHoldingThePhotoOnTheScreenBeneath() {
        val overlayState = TrailPhotosOverlayState()
        overlayState.setClaim(claim("hike", summitPhoto, summitSecond, lakePhoto))
        overlayState.setClaim(claim("other", lakePhoto))
        val tokenBefore = overlayState.claimFor("hike")?.overlay?.selectionToken

        assertThat(overlayState.openPhotoPin("hike", photoId = "p2", pin = null)).isTrue()

        val overlay = requireNotNull(overlayState.claimFor("hike")).overlay
        assertThat(overlay.selectedPinId).isEqualTo("p1")
        assertThat(overlay.pins).hasSize(2)
        assertThat(overlay.selectionToken).isNotEqualTo(tokenBefore)
        // Only the screen asked for opens a pin.
        assertThat(overlayState.claimFor("other")?.overlay?.selectedPinId).isNull()
    }

    @Test
    fun openPhotoPinAddsThePhotosPinToAScreenThatLeavesItOut() {
        val overlayState = TrailPhotosOverlayState()
        overlayState.setClaim(claim("place", summitPhoto))
        val lakePin = pinItems(lakePhoto).single()

        assertThat(overlayState.openPhotoPin("place", photoId = "p3", pin = lakePin)).isTrue()

        val overlay = requireNotNull(overlayState.claimFor("place")).overlay
        assertThat(overlay.pins.map { it.id }).containsExactly("p1", "p3").inOrder()
        assertThat(overlay.selectedPinId).isEqualTo("p3")

        // The screen publishing its own pins again takes the borrowed one away.
        overlayState.setClaim(claim("place", summitPhoto))
        assertThat(overlayState.claimFor("place")?.overlay?.pins?.map { it.id }).containsExactly("p1")
    }

    @Test
    fun openPhotoPinOpensNothingOnAScreenWithoutPinsOrForAPinOfAnotherPhoto() {
        val overlayState = TrailPhotosOverlayState()
        val lakePin = pinItems(lakePhoto).single()

        assertThat(overlayState.openPhotoPin("places-around", photoId = "p3", pin = lakePin)).isFalse()
        assertThat(overlayState.claims.value).isEmpty()

        overlayState.setClaim(claim("place", summitPhoto))
        assertThat(overlayState.openPhotoPin("place", photoId = "p2", pin = lakePin)).isFalse()
        assertThat(overlayState.claimFor("place")?.overlay?.selectedPinId).isNull()
    }

    private fun claim(routeKey: String, vararg photos: HikePhoto): TrailPhotosClaim =
        TrailPhotosClaim(routeKey = routeKey, overlay = MapTrailPhotosOverlay(pins = pinItems(*photos)))

    private fun pinItems(vararg photos: HikePhoto): List<MapPhotoPinItem> = PhotoMapPin.pinsFor(photos.toList()).map {
        MapPhotoPinItem(pin = it, tintHex = "#2E7D32", spokenLabel = "Photo")
    }
}
