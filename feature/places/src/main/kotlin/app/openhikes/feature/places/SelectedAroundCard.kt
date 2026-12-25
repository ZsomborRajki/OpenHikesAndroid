package app.openhikes.feature.places

import androidx.compose.runtime.Immutable
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.OrderedHikePhotos
import app.openhikes.core.model.TrailPlaceHolding
import app.openhikes.core.model.TrailPlaceRow
import app.openhikes.core.model.WikidataPlace

/** The place card open over *Places Around Trail* or *Places Nearby*. */
@Immutable
data class SelectedAroundCard(
    val row: TrailPlaceRow,
    val isOnHike: Boolean,
    val wikidataPlace: WikidataPlace? = null,
    val photos: List<HikePhoto> = emptyList()
) {
    companion object {
        /**
         * The card of the place [selectedId], or `null` when neither the hike's places ([heldRows]) nor
         * the search's ([foundRows]) have it. A found place the hike already holds opens as the hike's
         * own, with the photos taken there. [wikidata] is what was loaded last, shown only when it is
         * about this place.
         */
        fun of(
            selectedId: String?,
            heldRows: List<TrailPlaceRow>,
            foundRows: List<TrailPlaceRow>,
            wikidata: WikidataPlace?,
            hikePhotos: List<HikePhoto>
        ): SelectedAroundCard? {
            val pair = selectedId?.let { id ->
                heldRows.firstOrNull { it.id == id }?.let { it to true }
                    ?: foundRows.firstOrNull { it.id == id }?.let { candidate ->
                        val heldMatch = heldRows.firstOrNull { held ->
                            TrailPlaceHolding.holds(candidate.place, listOf(held.place))
                        }
                        if (heldMatch != null) heldMatch to true else candidate to false
                    }
            }
            return pair?.let { (row, isOnHike) ->
                val item = row.place.osm?.wikidata
                val cardPhotos = if (isOnHike) {
                    OrderedHikePhotos.from(hikePhotos.filter { it.placeId == row.id }).photos
                } else {
                    emptyList()
                }
                SelectedAroundCard(
                    row = row,
                    isOnHike = isOnHike,
                    wikidataPlace = item?.let { wikidata?.takeIf { loaded -> loaded.item == it } },
                    photos = cardPhotos
                )
            }
        }
    }
}
