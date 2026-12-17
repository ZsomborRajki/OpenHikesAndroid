package app.openhikes.core.model

import kotlin.math.max

/**
 * Pure-JVM state engine owning all Trail Maker route geometry, stop-slot ordering, leg memoization,
 * alternative selection, travel-time estimation, and pin drag invariants.
 */
@Suppress("TooManyFunctions")
class TrailDraftEngine {
    private var _waypoints: List<TrailWaypoint> = emptyList()
    private var _legs: List<TrailLeg> = emptyList()
    private var _snapsToPaths: Boolean = true
    private var _travelMode: TrailTravelMode = TrailTravelMode.HIKING
    private var _startIsOpen: Boolean = false
    private var _returnsToStart: Boolean = false
    private var _distancesAlongLine: List<Double> = emptyList()
    private var _slots: List<TrailStopSlot> = TrailStopSlot.rows(emptyList(), startIsOpen = false)
    private var _drag: TrailWaypointDrag? = null
    private var _places: List<TrailPoint> = emptyList()
    private val memo = TrailLegMemo()
    private val choices = LinkedHashMap<TrailLegEnds, TrailLegChoice>()

    val waypoints: List<TrailWaypoint>
        get() = _waypoints
    val legs: List<TrailLeg>
        get() = _legs
    val snapsToPaths: Boolean
        get() = _snapsToPaths
    val travelMode: TrailTravelMode
        get() = _travelMode
    val startIsOpen: Boolean
        get() = _startIsOpen

    /**
     * Whether the route goes back to where it began: one leg more, from the last point to the first.
     *
     * A fact about the route rather than one more point on top of the first, so a loop stays closed
     * while points are added to it (each goes in before the way back) and two pins never stand on
     * one spot. Only a route of [FEWEST_POINTS_IN_A_LOOP] points or more can hold it: with two it
     * would be the way out walked twice.
     */
    val returnsToStart: Boolean
        get() = _returnsToStart

    /** The leg that comes back to the start, or `null` for a route that does not return. */
    val returnLeg: TrailLeg?
        get() = if (_returnsToStart) _legs.lastOrNull() else null

    /** Whether the route could go back to its start and does not yet. */
    val offersReturnToStart: Boolean
        get() = !_returnsToStart && _waypoints.size >= FEWEST_POINTS_IN_A_LOOP
    val distancesAlongLine: List<Double>
        get() = _distancesAlongLine
    val slots: List<TrailStopSlot>
        get() = _slots
    val drag: TrailWaypointDrag?
        get() = _drag

    /**
     * The places *Search This Area* found near the drawing, each once, in the order they were
     * found. Offers to plan toward rather than part of the route: a save keeps only the ones the
     * line passes ([placesOnTheLine]), and they never count towards the two points a trail needs.
     */
    val places: List<TrailPoint>
        get() = _places

    val chosenLegs: List<TrailLegChoice>
        get() = _legs.mapNotNull { choices[it.ends] }

    val distanceMeters: Double
        get() = _distancesAlongLine.lastOrNull() ?: 0.0

    val canBeSaved: Boolean
        get() = _slots.none { it.waypointIndex == null }

    val isEmpty: Boolean
        get() = _waypoints.isEmpty()

    val isRouting: Boolean
        get() = _legs.any { it.snap.isRouting }

    val hasRetryableLegs: Boolean
        get() = _legs.any { it.snap.isRetryable }

    val worstLegSnap: TrailLegSnap?
        get() = _legs.firstOrNull { it.snap.isRetryable }?.snap
            ?: _legs.firstOrNull { it.snap.isDegraded }?.snap
            ?: _legs.firstOrNull { it.snap.isRouting }?.snap

    val routeCoordinates: List<RouteCoordinate>
        get() = if (_legs.isEmpty()) _waypoints.map { it.routeCoordinate } else TrailLeg.flattened(_legs)

    val coordinates: List<GeoCoordinate>
        get() = _waypoints.map { it.coordinate }

    val travelTimeSeconds: Double
        get() = _legs.sumOf { travelTimeSecondsOf(it.path) }

    fun travelTimeSeconds(climb: RouteClimb?): Double = travelTimeSeconds * climbFactor(climb)

    fun climbFactor(climb: RouteClimb?): Double {
        val flat = travelTimeSeconds
        return if (_travelMode != TrailTravelMode.HIKING || climb == null || flat <= 0.0) {
            1.0
        } else {
            val climbed = WalkingTimeEstimate.seconds(
                distanceMeters = distanceMeters,
                ascentMeters = climb.gainMeters,
                descentMeters = climb.lossMeters
            )
            max(1.0, climbed / flat)
        }
    }

    fun travelTimeSecondsOf(path: TrailLegPath): Double =
        path.travelTimeSeconds ?: (path.distanceMeters / _travelMode.paceMetersPerSecond)

    fun roleOfWaypointAt(index: Int): TrailStopRole = if (_waypoints.size == 1 && _startIsOpen) {
        TrailStopRole.End
    } else {
        TrailStopRole.of(index, _waypoints.size, _returnsToStart)
    }

    fun distanceAlongLineToWaypointAt(index: Int): Double = _distancesAlongLine.getOrElse(index) { 0.0 }

    fun legArrivingAtWaypointAt(index: Int): TrailLeg? = if (index > 0) _legs.getOrNull(index - 1) else null

    fun toStoredDraft(): StoredTrailDraft = StoredTrailDraft(
        waypoints = _waypoints,
        snapsToPaths = _snapsToPaths,
        travelMode = _travelMode,
        startIsOpen = _startIsOpen,
        chosenLegs = chosenLegs,
        returnsToStart = _returnsToStart,
        places = _places.map(TrailDraftPlace::of)
    )

    fun replace(stored: StoredTrailDraft) {
        _drag = null
        _waypoints = stored.waypoints
        _travelMode = stored.travelMode
        _startIsOpen = stored.waypoints.size == 1 && stored.startIsOpen
        _returnsToStart = stored.returnsToStart
        _places = stored.places.map(TrailDraftPlace::toTrailPoint)
        memo.clear()
        choices.clear()
        for (choice in stored.chosenLegs) choices[choice.ends] = choice
        _legs = emptyList()
        _snapsToPaths = stored.snapsToPaths
        rebuildLegs()
    }

    fun clear() {
        _drag = null
        _places = emptyList()
        memo.clear()
        choices.clear()
        if (isEmpty) return
        _waypoints = emptyList()
        _startIsOpen = false
        rebuildLegs()
    }

    fun append(coordinate: GeoCoordinate, name: String = "") {
        _waypoints = _waypoints + TrailWaypoint.at(coordinate, name = name)
        _startIsOpen = false
        rebuildLegs()
    }

    fun fillOpenField(coordinate: GeoCoordinate, name: String = ""): Boolean {
        val openSlot = _slots.firstOrNull { it is TrailStopSlot.Open } as? TrailStopSlot.Open ?: return false
        fill(openSlot.role, coordinate, name)
        return true
    }

    fun fill(role: TrailStopRole, coordinate: GeoCoordinate, name: String = "") {
        if (!_slots.contains(TrailStopSlot.Open(role))) return
        val point = TrailWaypoint.at(coordinate, name = name)
        _waypoints = if (role == TrailStopRole.Start) {
            listOf(point) + _waypoints
        } else {
            _waypoints + point
        }
        _startIsOpen = _waypoints.size == 1 && role == TrailStopRole.End
        rebuildLegs()
    }

    /** Preview line from the last stop to the first when an open route can close into a loop. */
    val returnPreviewCoordinates: List<GeoCoordinate>
        get() = if (offersReturnToStart && _waypoints.size >= FEWEST_POINTS_IN_A_LOOP) {
            listOf(_waypoints.last().coordinate, _waypoints.first().coordinate)
        } else {
            emptyList()
        }

    fun legIndex(ends: TrailLegEnds?): Int? =
        ends?.let { target -> _legs.indexOfFirst { it.ends == target }.takeIf { it >= 0 } }

    fun placement(
        coordinate: GeoCoordinate,
        preferredLegEnds: TrailLegEnds? = null,
        onLineWithinMeters: Double? = null
    ): TrailStopPlacement {
        val openSlot = _slots.firstOrNull { it is TrailStopSlot.Open } as? TrailStopSlot.Open
        val preferredIndex = legIndex(preferredLegEnds)
        val withinReach = onLineWithinMeters?.let { reach ->
            nearestLeg(coordinate)?.takeIf { it.offRouteMeters <= reach }?.index
        }
        return when {
            openSlot != null -> TrailStopPlacement.Field(openSlot.role)
            preferredIndex != null -> TrailStopPlacement.Leg(preferredIndex)
            withinReach != null -> TrailStopPlacement.Leg(withinReach)
            else -> TrailStopPlacement.End
        }
    }

    fun previewCoordinates(placement: TrailStopPlacement, coordinate: GeoCoordinate): List<GeoCoordinate> =
        when (placement) {
            is TrailStopPlacement.Field -> {
                val other = _waypoints.firstOrNull()?.coordinate
                when {
                    other == null -> emptyList()
                    placement.role == TrailStopRole.Start -> listOf(coordinate, other)
                    else -> listOf(other, coordinate)
                }
            }
            is TrailStopPlacement.Leg -> _legs.getOrNull(placement.index)?.let { leg ->
                listOf(leg.ends.start, coordinate, leg.ends.end)
            }.orEmpty()
            TrailStopPlacement.End -> {
                val last = _waypoints.lastOrNull()?.coordinate
                if (last == null) {
                    emptyList()
                } else {
                    val back = if (_returnsToStart) listOfNotNull(_waypoints.firstOrNull()?.coordinate) else emptyList()
                    listOf(last, coordinate) + back
                }
            }
        }

    fun placementHint(placement: TrailStopPlacement): TrailStopPlacementHint? = when (placement) {
        is TrailStopPlacement.Field -> null
        TrailStopPlacement.End -> TrailStopPlacementHint.End(beforeReturnLeg = _returnsToStart)
        is TrailStopPlacement.Leg -> if (_waypoints.isEmpty() || placement.index !in _legs.indices) {
            null
        } else {
            val fromRole = roleOfWaypointAt(placement.index)
            val toRole = roleOfWaypointAt((placement.index + 1) % _waypoints.size)
            TrailStopPlacementHint.Between(fromRole = fromRole, toRole = toRole)
        }
    }

    fun stopPromise(
        selection: TrailDraftSelection?,
        droppedPin: TrailDraftDroppedPin?,
        onLineWithinMeters: Double? = null
    ): TrailDraftStopPromise? = when (selection) {
        null -> null
        TrailDraftSelection.DroppedPin -> droppedPin?.let { spot ->
            spotPromise(spot.coordinate, spot.legEnds, onLineWithinMeters)
        }
        // A place is split into the leg it stands beside, as iOS does: one within reach of the line
        // is a stop on the way rather than a new end.
        is TrailDraftSelection.Place -> foundPlace(selection.placeId)?.let { place ->
            spotPromise(place.coordinate, legEnds = null, onLineWithinMeters = PLACE_ON_LINE_METERS)
        }
        is TrailDraftSelection.Stop -> _waypoints.indexOfFirst { it.id == selection.waypointId }
            .takeIf { it >= 0 }
            ?.let { index ->
                val closes = index == 0 && offersReturnToStart
                TrailDraftStopPromise(
                    placement = null,
                    hint = null,
                    offersClosingLoop = closes,
                    previewCoordinates = if (closes) returnPreviewCoordinates else emptyList()
                )
            }
    }

    private fun spotPromise(
        coordinate: GeoCoordinate,
        legEnds: TrailLegEnds?,
        onLineWithinMeters: Double?
    ): TrailDraftStopPromise {
        val resolvedPlacement = placement(
            coordinate = coordinate,
            preferredLegEnds = legEnds,
            onLineWithinMeters = onLineWithinMeters
        )
        val closes = closesLoop(coordinate)
        return TrailDraftStopPromise(
            placement = resolvedPlacement,
            hint = placementHint(resolvedPlacement),
            offersClosingLoop = closes,
            previewCoordinates = if (closes) {
                returnPreviewCoordinates
            } else {
                previewCoordinates(resolvedPlacement, coordinate)
            }
        )
    }

    /** The found place [placeId], or `null` for one the drawing does not hold. */
    fun foundPlace(placeId: String): TrailPoint? = _places.firstOrNull { it.id == placeId }

    /**
     * Adds what one search found, keeping each place once: a place already held, by its id or by
     * its OpenStreetMap element, is not added again, so a second search over the same ground, or
     * a stand-in answer from the device after a live one, adds nothing twice. Answers the places
     * that were new.
     */
    fun addPlaces(found: List<TrailPoint>): List<TrailPoint> {
        val ids = _places.mapTo(HashSet()) { it.id }
        val elements = _places.mapNotNullTo(HashSet()) { it.osm?.elementKey }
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
        if (added.isNotEmpty()) _places = _places + added
        return added
    }

    /**
     * The found places the line passes, as it is drawn now: within
     * [TrailPlaceAnchor.TOUCHED_OFF_ROUTE_METERS] of [routeCoordinates], each once, and only of
     * the kinds in [shownSymbols] when given: a kind switched off is left out of the saved trail. A leg still
     * routing, or one that found no path, is measured as the straight line it is drawn and saved
     * as, and the way back of a loop counts like any other leg. Two found places that mark the same
     * spot (within [TrailPlaceHolding.ALREADY_MARKED_METERS]) are kept once, the first found.
     */
    fun placesOnTheLine(shownSymbols: Set<TrailPlaceSymbol>? = null): List<TrailPoint> {
        val shown = if (shownSymbols == null) _places else _places.filter { it.isShownAmong(shownSymbols) }
        val touched = TrailPlaceOrder.touched(shown, routeCoordinates)
        val kept = ArrayList<TrailPoint>(touched.size)
        for (place in touched) {
            if (!TrailPlaceHolding.holds(place, kept)) kept.add(place)
        }
        return kept
    }

    /**
     * The found places the map draws a pin for: of a kind switched on in [shownSymbols], and not
     * where a stop already stands (within [TrailPlaceHolding.ALREADY_MARKED_METERS]), whose pin
     * would otherwise sit under the stop's. Removing that stop brings the place's pin back.
     */
    fun placesShown(shownSymbols: Set<TrailPlaceSymbol>): List<TrailPoint> = _places.filter { place ->
        place.isShownAmong(shownSymbols) &&
            _waypoints.none { stop ->
                RouteGeometry.distanceMeters(stop.coordinate, place.coordinate) <=
                    TrailPlaceHolding.ALREADY_MARKED_METERS
            }
    }

    private fun TrailPoint.isShownAmong(symbols: Set<TrailPlaceSymbol>): Boolean =
        symbolKind?.let { it in symbols } ?: true

    fun addStop(
        coordinate: GeoCoordinate,
        name: String = "",
        preferredLegEnds: TrailLegEnds? = null,
        onLineWithinMeters: Double? = null
    ) {
        when (val target = placement(coordinate, preferredLegEnds, onLineWithinMeters)) {
            is TrailStopPlacement.Field -> fill(target.role, coordinate, name)
            is TrailStopPlacement.Leg -> insert(coordinate, intoLegAt = target.index, name = name)
            TrailStopPlacement.End -> append(coordinate, name = name)
        }
    }

    fun insert(coordinate: GeoCoordinate, intoLegAt: Int, name: String = "") {
        if (intoLegAt !in _legs.indices) return
        val updated = _waypoints.toMutableList()
        updated.add(intoLegAt + 1, TrailWaypoint.at(coordinate, name = name))
        _waypoints = updated
        rebuildLegs()
    }

    fun place(waypointId: String, coordinate: GeoCoordinate, name: String): Boolean {
        val index = _waypoints.indexOfFirst { it.id == waypointId }
        if (index < 0) return false
        return placeAt(index, coordinate, name)
    }

    fun move(waypointAt: Int, to: GeoCoordinate): Boolean = placeAt(waypointAt, to, name = "")

    fun placeAt(index: Int, coordinate: GeoCoordinate, name: String): Boolean {
        val current = _waypoints.getOrNull(index)
        // A height describes where the stop stood, so a stop put somewhere else loses it.
        val moved = current?.copy(
            latitude = coordinate.latitude,
            longitude = coordinate.longitude,
            name = name,
            heightMeters = current.heightMeters.takeIf { current.coordinate == coordinate }
        )
        val changed = moved != null && moved != current
        if (changed) {
            val updated = _waypoints.toMutableList()
            updated[index] = moved
            _waypoints = updated
            rebuildLegs()
        }
        return changed
    }

    fun describe(waypointId: String, expectedCoordinate: GeoCoordinate, name: String): Boolean {
        val index = if (name.isEmpty()) -1 else _waypoints.indexOfFirst { it.id == waypointId }
        val existing = _waypoints.getOrNull(index)
        val canDescribe = existing != null && existing.name.isEmpty() && existing.coordinate == expectedCoordinate
        if (canDescribe) {
            val updated = _waypoints.toMutableList()
            updated[index] = existing.copy(name = name)
            _waypoints = updated
        }
        return canDescribe
    }

    /**
     * Records how high a stop stands. Refused, like [describe], for a stop that has been deleted or
     * moved since [expectedCoordinate] was asked about, and for a height that is not a number.
     */
    fun measure(waypointId: String, expectedCoordinate: GeoCoordinate, heightMeters: Double): Boolean {
        val index = if (heightMeters.isFinite()) _waypoints.indexOfFirst { it.id == waypointId } else -1
        val existing = _waypoints.getOrNull(index)
        val canMeasure = existing != null &&
            existing.coordinate == expectedCoordinate &&
            existing.heightMeters != heightMeters
        if (canMeasure) {
            val updated = _waypoints.toMutableList()
            updated[index] = existing.copy(heightMeters = heightMeters)
            _waypoints = updated
        }
        return canMeasure
    }

    fun removeById(waypointId: String): Boolean {
        val index = _waypoints.indexOfFirst { it.id == waypointId }
        if (index < 0) return false
        return removeAt(index)
    }

    fun removeAt(index: Int): Boolean {
        if (index !in _waypoints.indices) return false
        val kept = _waypoints.mapIndexedNotNull { idx, wp -> if (idx == index) null else idx to wp }
        val wasDestination = kept.size == 1 && roleOfWaypointAt(kept[0].first) == TrailStopRole.End
        _waypoints = kept.map { it.second }
        _startIsOpen = wasDestination
        rebuildLegs()
        return true
    }

    fun arrangeRows(orderIds: List<String>): Boolean {
        val byId = _waypoints.associateBy { it.id }
        val uniqueOrder = LinkedHashSet(orderIds)
        val reordered = uniqueOrder.mapNotNull { byId[it] }
        val loneIsDestination = reordered.size == 1 && orderIds.firstOrNull() != reordered[0].id
        val changed = reordered.size == _waypoints.size &&
            (reordered != _waypoints || loneIsDestination != _startIsOpen)
        if (changed) {
            _waypoints = reordered
            _startIsOpen = loneIsDestination
            rebuildLegs()
        }
        return changed
    }

    fun moveWaypoint(fromIndex: Int, toIndex: Int): Boolean {
        if (fromIndex !in _waypoints.indices || toIndex !in _waypoints.indices || fromIndex == toIndex) return false
        val updated = _waypoints.toMutableList()
        val item = updated.removeAt(fromIndex)
        updated.add(toIndex, item)
        _waypoints = updated
        rebuildLegs()
        return true
    }

    /**
     * Closes the route into a loop, or opens it again. Refused for a route too short to be one.
     * The way back is a leg like any other, so closing asks the router one question and opening
     * asks none.
     */
    fun setReturnsToStart(returns: Boolean): Boolean {
        val wanted = returns && _waypoints.size >= FEWEST_POINTS_IN_A_LOOP
        if (_returnsToStart == wanted) return false
        _returnsToStart = wanted
        rebuildLegs()
        return true
    }

    /**
     * Whether a spot is where an open route would close into a loop: beside its first point, within
     * the gap [RouteShape] lets the two ends of a loop leave.
     */
    fun closesLoop(coordinate: GeoCoordinate): Boolean {
        val start = _waypoints.firstOrNull()
        return offersReturnToStart &&
            start != null &&
            RouteGeometry.distanceMeters(start.coordinate, coordinate) <= RouteShape.CLOSING_TOLERANCE_METERS
    }

    fun setSnapsToPaths(snapping: Boolean): Boolean {
        if (_snapsToPaths == snapping) return false
        _snapsToPaths = snapping
        if (!snapping) straightenLegs()
        return true
    }

    fun setTravelMode(mode: TrailTravelMode): Boolean {
        if (_travelMode == mode) return false
        _drag = null
        _travelMode = mode
        memo.clear()
        choices.clear()
        straightenLegs()
        return true
    }

    fun chooseAlternative(legIndex: Int, alternativeIndex: Int): Boolean {
        val chosen = _legs.getOrNull(legIndex)?.choosing(alternativeIndex)
        if (chosen != null) {
            choices[chosen.ends] = TrailLegChoice.fromLeg(chosen)
            val updated = _legs.toMutableList()
            updated[legIndex] = chosen
            publish(updated)
        }
        return chosen != null
    }

    fun legsAwaitingRoutes(retryingRefusals: Boolean): List<TrailLegEnds> {
        if (!_snapsToPaths) return emptyList()
        return _legs.mapNotNull { leg ->
            when (leg.snap) {
                TrailLegSnap.Freehand -> leg.ends
                is TrailLegSnap.Refused -> if (retryingRefusals) leg.ends else null
                TrailLegSnap.Routing, TrailLegSnap.Snapped, is TrailLegSnap.Unmapped -> null
            }
        }
    }

    fun beginRouting(pending: List<TrailLegEnds>) {
        if (pending.isEmpty()) return
        val wanted = pending.toHashSet()
        publish(
            _legs.map { leg ->
                if (wanted.contains(leg.ends)) leg.copy(snap = TrailLegSnap.Routing) else leg
            }
        )
    }

    fun applyRoute(ends: TrailLegEnds, route: TrailLegRoute) {
        val chosen = if (route.snap.offersWays) choices[ends] else null
        publish(
            _legs.map { leg ->
                if (leg.ends != ends || !leg.snap.isRouting) {
                    leg
                } else {
                    val base = leg.copy(
                        coordinates = route.coordinates,
                        distanceMeters = route.distanceMeters,
                        snap = route.snap,
                        travelTimeSeconds = route.travelTimeSeconds,
                        alternatives = route.alternatives
                    )
                    if (chosen != null) {
                        val applied = base.taking(chosen)
                        choices[ends] = TrailLegChoice.fromLeg(applied)
                        applied
                    } else {
                        base
                    }
                }
            }
        )
    }

    /**
     * Legs drawn without the trail graph's say: a straight line the router found no path for, or
     * one it could not read the graph for. An area downloaded since may hold the path, so these
     * may be asked again. A leg the hiker chose a way for, a leg too long to route, a mode the
     * graph cannot carry, a leg still being asked, and every leg of a drawing that does not follow
     * paths keep what they have.
     */
    fun legsDrawnWithoutGraph(): List<TrailLegEnds> {
        if (!_snapsToPaths || _travelMode.trailGraphNetwork == null) return emptyList()
        return _legs.mapNotNull { leg -> leg.ends.takeIf { leg.isDrawnWithoutGraph() } }
    }

    /**
     * Lands an answer asked again for a leg drawn without the graph, see [legsDrawnWithoutGraph].
     * Refused for a leg that has since gone, been moved, been asked anew, or been answered another
     * way, so nothing the hiker did meanwhile is undone, for an answer that changes nothing, and
     * for a refusal: a leg it would land on keeps the answer it has, and *Try Again* still asks.
     */
    fun refreshRoute(ends: TrailLegEnds, route: TrailLegRoute): Boolean {
        // A refusal says nothing new about the ground, so it never replaces a settled answer.
        val lands = !route.snap.isRouting &&
            !route.snap.isRetryable &&
            _snapsToPaths &&
            _travelMode.trailGraphNetwork != null
        var refreshes = false
        val updated = _legs.map { leg ->
            val replaces = lands &&
                leg.ends == ends &&
                leg.isDrawnWithoutGraph() &&
                (leg.coordinates != route.coordinates || leg.snap != route.snap)
            if (replaces) {
                refreshes = true
                leg.copy(
                    coordinates = route.coordinates,
                    distanceMeters = route.distanceMeters,
                    snap = route.snap,
                    travelTimeSeconds = route.travelTimeSeconds,
                    alternatives = route.alternatives
                )
            } else {
                leg
            }
        }
        if (refreshes) publish(updated)
        return refreshes
    }

    /**
     * Forgets the remembered straight lines the router found no path for, so a leg put back
     * between the same two spots after an area was downloaded is asked again rather than drawn
     * from an answer the old graph gave.
     */
    fun forgetLegsDrawnWithoutGraph() {
        memo.forget { it.snap == TrailLegSnap.Unmapped(TrailLegGap.NO_PATH_BETWEEN) }
    }

    private fun TrailLeg.isDrawnWithoutGraph(): Boolean = !choices.containsKey(ends) &&
        (snap == TrailLegSnap.Unmapped(TrailLegGap.NO_PATH_BETWEEN) || snap is TrailLegSnap.Refused)

    fun abandonRouting(ends: TrailLegEnds) {
        publish(
            _legs.map { leg ->
                if (leg.ends == ends && leg.snap.isRouting) leg.copy(snap = TrailLegSnap.Freehand) else leg
            }
        )
    }

    fun stopRouting() {
        publish(
            _legs.map { leg ->
                if (leg.snap.isRouting) leg.copy(snap = TrailLegSnap.Freehand) else leg
            }
        )
    }

    fun beginDrag(waypointIndex: Int): Boolean {
        val wp = _waypoints.getOrNull(waypointIndex) ?: return false
        _drag = TrailWaypointDrag(index = waypointIndex, coordinate = wp.coordinate)
        return true
    }

    fun moveDrag(to: GeoCoordinate): Boolean {
        val current = _drag
        val moved = current != null && current.coordinate != to
        if (moved) {
            _drag = current.copy(coordinate = to)
        }
        return moved
    }

    fun endDrag(): Boolean {
        val finished = _drag
        _drag = null
        val before = finished?.let { _waypoints.getOrNull(it.index) }
        val shouldMove = finished != null && before != null && before.coordinate != finished.coordinate
        if (shouldMove) {
            move(finished.index, finished.coordinate)
        }
        return shouldMove
    }

    fun cancelDrag(): Boolean {
        if (_drag == null) return false
        _drag = null
        return true
    }

    fun nearestLeg(coordinate: GeoCoordinate): NearestTrailLeg? {
        var best: NearestTrailLeg? = null
        _legs.forEachIndexed { index, leg ->
            val shape = if (leg.coordinates.size > 1) leg.coordinates else leg.ends.straightCoordinates
            for (i in 0 until shape.lastIndex) {
                val projection = RouteGeometry.project(coordinate, shape[i], shape[i + 1])
                if (best == null || projection.offRouteMeters < best.offRouteMeters) {
                    best = NearestTrailLeg(index = index, offRouteMeters = projection.offRouteMeters)
                }
            }
        }
        return best
    }

    fun nearestLegIndex(coordinate: GeoCoordinate): Int? = nearestLeg(coordinate)?.index

    /**
     * One leg per adjacent pair, and for a loop one more from the last point back to the first,
     * built and kept exactly as the others are. It arrives at the first point, so it carries that
     * point's id, which no other leg does.
     */
    private fun rebuildLegs() {
        if (_returnsToStart && _waypoints.size < FEWEST_POINTS_IN_A_LOOP) _returnsToStart = false
        val resolved = _legs.associateBy { it.ends }
        val outward = _waypoints.zipWithNext()
        val pairs = if (_returnsToStart) outward + (_waypoints.last() to _waypoints.first()) else outward
        val rebuilt = ArrayList<TrailLeg>(pairs.size)
        for ((prev, next) in pairs) {
            val ends = TrailLegEnds.between(prev, next)
            val existing = resolved[ends]
            val remembered = if (_snapsToPaths) memo.leg(ends, arrivingAtId = next.id) else null
            rebuilt.add(
                when {
                    existing != null -> existing.copy(id = next.id)
                    remembered != null -> remembered
                    else -> TrailLeg.straight(arrivingAtId = next.id, along = ends)
                }
            )
        }
        _slots = TrailStopSlot.rows(_waypoints, _startIsOpen)
        publish(rebuilt)
    }

    private fun straightenLegs() {
        publish(
            _legs.map { leg ->
                leg.copy(
                    coordinates = leg.ends.straightCoordinates,
                    distanceMeters = leg.ends.straightDistanceMeters,
                    snap = TrailLegSnap.Freehand,
                    travelTimeSeconds = null,
                    alternatives = emptyList()
                )
            }
        )
    }

    private fun publish(rebuilt: List<TrailLeg>) {
        memo.rememberAll(rebuilt)
        _legs = rebuilt
        _distancesAlongLine = computeDistances(rebuilt, _waypoints.size)
    }

    private fun computeDistances(legs: List<TrailLeg>, pointCount: Int): List<Double> {
        if (pointCount <= 0) return emptyList()
        val totals = ArrayList<Double>(pointCount)
        var running = 0.0
        totals.add(0.0)
        for (leg in legs) {
            running += leg.distanceMeters
            totals.add(running)
        }
        return totals
    }

    companion object {
        /** See [returnsToStart]. */
        const val FEWEST_POINTS_IN_A_LOOP = 3

        /**
         * How near a leg a found place stands and is a stop on it rather than a new end: the reach
         * at which the line is said to pass the place, as on iOS.
         */
        const val PLACE_ON_LINE_METERS = TrailPlaceAnchor.TOUCHED_OFF_ROUTE_METERS
    }
}
