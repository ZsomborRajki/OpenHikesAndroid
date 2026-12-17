package app.openhikes.core.model

/**
 * The places *Search This Area* found near a Trail Maker drawing ([TrailDraftEngine.places]): which
 * are new to it, which the line passes and a save keeps, and which the map draws a pin for.
 */
object TrailDraftFoundPlaces {
    /**
     * The places in [found] that [held] does not have yet, each once: a place already held, by its
     * id or by its OpenStreetMap element, is not new, so a second search over the same ground, or a
     * stand-in answer from the device after a live one, adds nothing twice.
     */
    fun unknown(held: List<TrailPoint>, found: List<TrailPoint>): List<TrailPoint> {
        val ids = held.mapTo(HashSet()) { it.id }
        val elements = held.mapNotNullTo(HashSet()) { it.osm?.elementKey }
        val added = ArrayList<TrailPoint>()
        for (place in found) {
            val element = place.osm?.elementKey
            val known = place.id in ids || (element != null && element in elements)
            if (!known) {
                added.add(place)
                ids.add(place.id)
                if (element != null) elements.add(element)
            }
        }
        return added
    }

    /** Whether [place] is of a kind in [symbols]; one of no known kind is always shown. */
    fun isShownAmong(place: TrailPoint, symbols: Set<TrailPlaceSymbol>): Boolean =
        place.symbolKind?.let { it in symbols } ?: true
}

/**
 * The found places the line passes, as it is drawn now: within
 * [TrailPlaceAnchor.TOUCHED_OFF_ROUTE_METERS] of [TrailDraftEngine.routeCoordinates], each once, and
 * only of the kinds in [shownSymbols] when given: a kind switched off is left out of the saved trail.
 * A leg still routing, or one that found no path, is measured as the straight line it is drawn and
 * saved as, and the way back of a loop counts like any other leg. Two found places that mark the
 * same spot (within [TrailPlaceHolding.ALREADY_MARKED_METERS]) are kept once, the first found.
 */
fun TrailDraftEngine.placesOnTheLine(shownSymbols: Set<TrailPlaceSymbol>? = null): List<TrailPoint> {
    val shown = if (shownSymbols == null) {
        places
    } else {
        places.filter { TrailDraftFoundPlaces.isShownAmong(it, shownSymbols) }
    }
    val touched = TrailPlaceOrder.touched(shown, routeCoordinates)
    val kept = ArrayList<TrailPoint>(touched.size)
    for (place in touched) {
        if (!TrailPlaceHolding.holds(place, kept)) kept.add(place)
    }
    return kept
}

/**
 * The found places the map draws a pin for: of a kind switched on in [shownSymbols], and not where
 * a stop already stands (within [TrailPlaceHolding.ALREADY_MARKED_METERS]), whose pin would
 * otherwise sit under the stop's. Removing that stop brings the place's pin back.
 */
fun TrailDraftEngine.placesShown(shownSymbols: Set<TrailPlaceSymbol>): List<TrailPoint> = places.filter { place ->
    TrailDraftFoundPlaces.isShownAmong(place, shownSymbols) &&
        waypoints.none { stop ->
            RouteGeometry.distanceMeters(stop.coordinate, place.coordinate) <= TrailPlaceHolding.ALREADY_MARKED_METERS
        }
}
