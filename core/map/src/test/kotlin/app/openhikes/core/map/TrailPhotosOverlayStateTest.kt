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
    fun showingAMissingSiblingBorrowsTheWholeGalleryGroupEvenWhenItsIdMatches() {
        val state = TrailPhotosOverlayState()
        val third = summitPhoto.copy(id = "p4", capturedAtEpochMillis = 4_000L)
        val place = claim("place", summitPhoto, lakePhoto, third)
        state.setClaim(place)
        val galleryPin = pinItems(summitPhoto, summitSecond, third).single().copy(
            spokenLabel = "3 photos taken here",
            subtitle = "First of 3 photos",
            previewAccessibilityLabel = "Open first of 3 photos"
        )

        assertThat(state.openPhotoPin("place", summitSecond.id, galleryPin)).isTrue()

        val overlay = requireNotNull(state.claimFor("place")).overlay
        assertThat(overlay.pins).containsExactly(galleryPin, pinItems(lakePhoto).single()).inOrder()
        assertThat(overlay.selectedPin?.pin?.photoIds).containsExactly("p1", "p2", "p4").inOrder()

        state.setPins("place", place.overlay.pins, object : TrailPhotosMapInteractionHandler {})
        val restored = requireNotNull(state.claimFor("place")).overlay
        assertThat(restored.pins).isEqualTo(place.overlay.pins)
        assertThat(restored.selectedPin).isEqualTo(place.overlay.pins.first())
    }

    @Test
    fun showingAnEarlierPhotoReplacesThePlaceGroupAtThatSpotInsteadOfAddingASecondPin() {
        val state = TrailPhotosOverlayState()
        val place = claim("place", summitSecond)
        state.setClaim(place)
        val galleryPin = pinItems(summitPhoto, summitSecond).single()

        assertThat(state.openPhotoPin("place", summitPhoto.id, galleryPin)).isTrue()

        val overlay = requireNotNull(state.claimFor("place")).overlay
        assertThat(overlay.pins).containsExactly(galleryPin)
        assertThat(overlay.selectedPinId).isEqualTo(summitPhoto.id)

        state.setClaim(place)
        assertThat(state.claimFor("place")?.overlay).isEqualTo(place.overlay)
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

    @Test
    fun aTapOnAPinOpensItMovesToAnotherAndClosesTheOneThatIsOpen() {
        val overlayState = TrailPhotosOverlayState()
        overlayState.setClaim(claim("hike", summitPhoto, summitSecond, lakePhoto))

        overlayState.togglePin("hike", photoId = "p1")
        assertThat(overlayState.openPinId("hike")).isEqualTo("p1")

        overlayState.togglePin("hike", photoId = "p3")
        assertThat(overlayState.openPinId("hike")).isEqualTo("p3")

        overlayState.togglePin("hike", photoId = "p3")
        assertThat(overlayState.openPinId("hike")).isNull()

        // The pin is known by any of its photos: another may lead it by the time the tap arrives.
        overlayState.togglePin("hike", photoId = "p1")
        overlayState.togglePin("hike", photoId = "p2")
        assertThat(overlayState.openPinId("hike")).isNull()
    }

    @Test
    fun closeCalloutAnswersOnceAndOnlyForTheScreenWithAnOpenCallout() {
        val overlayState = TrailPhotosOverlayState()
        overlayState.setClaim(claim("hike", summitPhoto))
        overlayState.setClaim(claim("place", lakePhoto))
        overlayState.togglePin("hike", photoId = "p1")

        assertThat(overlayState.closeCallout("place")).isFalse()
        assertThat(overlayState.closeCallout("no-photos")).isFalse()
        assertThat(overlayState.closeCallout(null)).isFalse()
        assertThat(overlayState.openPinId("hike")).isEqualTo("p1")

        assertThat(overlayState.closeCallout("hike")).isTrue()
        assertThat(overlayState.closeCallout("hike")).isFalse()
        assertThat(overlayState.claimFor("hike")?.overlay?.pins).hasSize(1)
    }

    @Test
    fun aCalloutWhosePhotoIsDeletedLeavesNothingToClose() {
        val overlayState = TrailPhotosOverlayState()
        overlayState.setClaim(claim("hike", summitPhoto, lakePhoto))
        overlayState.togglePin("hike", photoId = "p3")

        overlayState.setPins("hike", pinItems(summitPhoto), object : TrailPhotosMapInteractionHandler {})

        assertThat(overlayState.closeCallout("hike")).isFalse()
    }

    private fun TrailPhotosOverlayState.openPinId(routeKey: String): String? =
        claimFor(routeKey)?.overlay?.selectedPinId

    private fun claim(routeKey: String, vararg photos: HikePhoto): TrailPhotosClaim =
        TrailPhotosClaim(routeKey = routeKey, overlay = MapTrailPhotosOverlay(pins = pinItems(*photos)))

    private fun pinItems(vararg photos: HikePhoto): List<MapPhotoPinItem> = PhotoMapPin.pinsFor(photos.toList()).map {
        MapPhotoPinItem(pin = it, tintHex = "#2E7D32", spokenLabel = "Photo")
    }
}
