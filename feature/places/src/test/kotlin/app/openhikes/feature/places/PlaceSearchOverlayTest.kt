package app.openhikes.feature.places

import app.openhikes.core.map.MapPlacePin
import app.openhikes.core.model.TrailPlaceSymbol
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PlaceSearchOverlayTest {
    @Test
    fun theHikesPlacesAndTheFoundOnesArePinnedApart() {
        val held = hut(1, isAdded = true)
        val found = hut(2)

        val overlay = placeSearchOverlay(heldRows = listOf(held), candidates = listOf(found))

        assertThat(overlay.pins).containsExactly(
            MapPlacePin(
                id = held.id,
                coordinate = held.place.coordinate,
                symbol = TrailPlaceSymbol.SHELTER,
                name = held.place.name,
                isCandidate = false
            )
        )
        assertThat(overlay.candidates).containsExactly(
            MapPlacePin(
                id = found.id,
                coordinate = found.place.coordinate,
                symbol = TrailPlaceSymbol.SHELTER,
                name = found.place.name,
                isCandidate = true
            )
        )
    }

    @Test
    fun aLongPressDropsAPinEvenBeforeAnythingIsFound() {
        val overlay = placeSearchOverlay(heldRows = emptyList(), candidates = emptyList())

        assertThat(overlay.pins).isEmpty()
        assertThat(overlay.candidates).isEmpty()
        assertThat(overlay.allowLongPressDrop).isTrue()
    }
}
