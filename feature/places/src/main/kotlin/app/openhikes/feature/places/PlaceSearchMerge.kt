package app.openhikes.feature.places

import app.openhikes.core.model.TrailPlaceRow

internal data class PlaceSearchMerge(val rows: List<TrailPlaceRow>, val answeredIds: Set<String>)

/**
 * Keep each row's position and id for the open card, Add and the trail's area exceptions.
 * A live answer replaces the whole projected row. A cached answer can only fill gaps.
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
        } else if (isLive(row)) {
            val old = rows[index]
            old.place.osm?.let { byElement.remove(it.elementKey) }
            rows[index] = row.copy(place = row.place.copy(id = old.id))
            if (key != null) byElement[key] = index
        }
        answered.add(rows[index].id)
    }
    return PlaceSearchMerge(rows, answered)
}
