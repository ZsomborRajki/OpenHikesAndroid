package app.openhikes.feature.places

import app.openhikes.core.model.TrailPlaceRow
import app.openhikes.core.model.TrailPlaceSymbol
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PlaceSearchMergeTest {
    private val bothKinds = listOf(TrailPlaceSymbol.SUMMIT, TrailPlaceSymbol.VIEWPOINT)

    /** A copy kept from an earlier answer, which names only the kind it was drawn as. */
    private val kept = hut(1).let { it.copy(place = it.place.copy(symbol = TrailPlaceSymbol.SUMMIT.rawValue)) }

    /** The same element read off its tags. */
    private val read = kept.copy(
        place = kept.place.copy(id = "square", name = "Read", symbol = "Viewpoint", kinds = bothKinds)
    )

    @Test
    fun aCachedAnswerOnlyAddsTheKindsARowDoesNotKnow() {
        val merged = mergeCached(previous = kept, incoming = read)

        assertThat(merged).isEqualTo(kept.copy(place = kept.place.copy(symbol = "Viewpoint", kinds = bothKinds)))
    }

    @Test
    fun aCopyWithoutKindsTakesNoneFromARowThatHasThem() {
        assertThat(mergeCached(previous = read, incoming = kept)).isEqualTo(read)
    }

    private fun mergeCached(previous: TrailPlaceRow, incoming: TrailPlaceRow): TrailPlaceRow =
        mergePlaceSearch(listOf(previous), listOf(incoming)) { false }.rows.single()
}
