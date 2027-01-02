package app.openhikes.feature.places

import app.openhikes.core.model.TrailPlaceRow
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.drawnAmong

internal data class PlaceSearchMerge(val rows: List<TrailPlaceRow>, val answeredIds: Set<String>)

/**
 * Keep each row's position and id for the open card, Add and the trail's area exceptions.
 * A live answer replaces the whole projected row. A cached answer can only fill gaps, such as the
 * kinds of a place first read from a copy that kept only one of them.
 */
internal fun mergePlaceSearch(
    previous: List<TrailPlaceRow>,
    incoming: List<TrailPlaceRow>,
    isLive: (TrailPlaceRow) -> Boolean
): PlaceSearchMerge {
    val rows = previous.toMutableList()
    val byId = HashMap<String, Int>()
    val byElement = HashMap<String, Int>()
    previous.forEachIndexed { index, row ->
        byId[row.id] = index
        row.place.osm?.let { byElement[it.elementKey] = index }
    }
    val answered = mutableSetOf<String>()
    for (row in incoming) {
        val key = row.place.osm?.elementKey
        val index = byId[row.id] ?: key?.let(byElement::get) ?: rows.size
        if (index == rows.size) {
            rows.add(row)
            byId[row.id] = index
            if (key != null) byElement[key] = index
        } else if (!isLive(row)) {
            rows[index] = rows[index].withKindsOf(row)
        } else {
            val old = rows[index]
            old.place.osm?.let { byElement.remove(it.elementKey) }
            rows[index] = row.copy(place = row.place.copy(id = old.id))
            if (key != null) byElement[key] = index
        }
        answered.add(rows[index].id)
    }
    return PlaceSearchMerge(rows, answered)
}

private fun TrailPlaceRow.withKindsOf(later: TrailPlaceRow): TrailPlaceRow =
    if (place.kinds.isNotEmpty() || later.place.kinds.isEmpty()) {
        this
    } else {
        copy(place = place.copy(symbol = later.place.symbol, kinds = later.place.kinds))
    }

/** This row with its place as a switched-on kind, or `null` where every kind it is has been switched off. */
internal fun TrailPlaceRow.drawnAmong(symbols: Set<TrailPlaceSymbol>): TrailPlaceRow? {
    val drawn = place.drawnAmong(symbols) ?: return null
    return if (drawn === place) this else copy(place = drawn)
}
