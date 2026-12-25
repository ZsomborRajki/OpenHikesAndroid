package app.openhikes.feature.places

import app.openhikes.core.map.MapPlacePin
import app.openhikes.core.map.MapTrailPlacesOverlay
import app.openhikes.core.model.TrailPlaceRow

/**
 * The pins a places search (*Places Around Trail*, *Places Nearby*) puts on the map: the hike's own
 * places ([heldRows]), and the ones only found ([candidates]) pale. A long press drops a pin.
 */
internal fun placeSearchOverlay(heldRows: List<TrailPlaceRow>, candidates: List<TrailPlaceRow>): MapTrailPlacesOverlay =
    MapTrailPlacesOverlay(
        pins = heldRows.map { it.toMapPin(isCandidate = false) },
        candidates = candidates.map { it.toMapPin(isCandidate = true) },
        allowLongPressDrop = true
    )

private fun TrailPlaceRow.toMapPin(isCandidate: Boolean): MapPlacePin = MapPlacePin(
    id = id,
    coordinate = place.coordinate,
    symbol = place.symbolKind,
    name = place.name,
    isCandidate = isCandidate
)
