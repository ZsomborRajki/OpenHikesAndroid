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

    /**
     * The places in [places] the line passes, which a save keeps: within
     * [TrailPlaceAnchor.TOUCHED_OFF_ROUTE_METERS] of the line [anchors] were measured on
     * ([TrailPlaceOrder.anchors], too much work for the main thread along a long one), each once. A
     * leg still routing, or one that found no path, is measured as the straight line it is drawn and
     * saved as, and the way back of a loop counts like any other leg. What counts as the same place is
     * [TrailPlaceHolding.holds], the rule a search offers by, so nothing offered is dropped here.
     */
    fun onTheLine(places: List<TrailPoint>, anchors: Map<String, TrailPlaceAnchor>): List<TrailPoint> {
        val kept = ArrayList<TrailPoint>()
        for (place in TrailPlaceOrder.touched(places, anchors)) {
            if (!TrailPlaceHolding.holds(place, kept)) kept.add(place)
        }
        return kept
    }
}

/**
 * The found places [among] these that the map draws a pin for: of a kind switched on in
 * [shownSymbols], and not where a stop already stands (within
 * [TrailPlaceHolding.ALREADY_MARKED_METERS]), whose pin would otherwise sit under the stop's.
 * Removing that stop brings the place's pin back.
 */
fun TrailDraftEngine.placesShown(
    shownSymbols: Set<TrailPlaceSymbol>,
    among: List<TrailPoint> = places
): List<TrailPoint> = among.filter { place ->
    TrailDraftFoundPlaces.isShownAmong(place, shownSymbols) &&
        waypoints.none { stop ->
            RouteGeometry.distanceMeters(stop.coordinate, place.coordinate) <= TrailPlaceHolding.ALREADY_MARKED_METERS
        }
}
