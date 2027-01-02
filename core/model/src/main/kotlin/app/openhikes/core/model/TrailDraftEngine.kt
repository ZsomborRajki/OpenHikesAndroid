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
    private var waypointDistances: List<Double> = emptyList()
    private var _slots: List<TrailStopSlot> = TrailStopSlot.rows(emptyList(), startIsOpen = false)
    private var _drag: TrailWaypointDrag? = null
    private var _places: List<TrailPoint> = emptyList()
    private val memo = TrailLegMemo()
    private val choices = LinkedHashMap<TrailLegVisit, TrailLegChoice>()
    private val heldLines = TrailHeldLines()
    private val heldWays get() = heldLines.waiting

    val waypoints: List<TrailWaypoint>
        get() = _waypoints
    val legs: List<TrailLeg>
        get() = _legs
    val snapsToPaths: Boolean
        get() = _snapsToPaths

    /**
     * The drawing's travel mode, always one Trail Maker offers ([TrailTravelMode.isOffered]): a
     * mode set or restored that is not offered is drawn in its [TrailTravelMode.offeredMode], so
     * the selector always shows the mode the line was routed in and the hiker can change it.
     */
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
    val slots: List<TrailStopSlot>
        get() = _slots
    val drag: TrailWaypointDrag?
        get() = _drag

    /**
     * The places *Search This Area* found near the drawing, each once, in the order they were
     * found. Offers to plan toward rather than part of the route: a save keeps only the ones the
     * line passes ([TrailDraftFoundPlaces.onTheLine]), and they never count towards the two points a trail needs.
     */
    val places: List<TrailPoint>
        get() = _places

    val chosenLegs: List<TrailLegChoice>
        get() = _legs.mapNotNull { heldWays[it.id]?.way ?: choices[it.visit] }

    val distanceMeters: Double
        get() = waypointDistances.lastOrNull() ?: 0.0

    val canBeSaved: Boolean
        get() = _slots.none { it.waypointIndex == null }

    val isEmpty: Boolean
        get() = StoredTrailDraft.isEmpty(_waypoints, _places)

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

    fun distanceAlongLineToWaypointAt(index: Int): Double = waypointDistances.getOrElse(index) { 0.0 }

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
        _travelMode = stored.travelMode.offeredMode
        _startIsOpen = stored.waypoints.size == 1 && stored.startIsOpen
        _returnsToStart = stored.returnsToStart
        heldLines.clear()
        _places = stored.places.map(TrailDraftPlace::toTrailPoint)
        memo.clear()
        choices.clear()
        // Ways chosen in a mode the drawing no longer has were offered for that mode, so they go
        // with it, as on a change of mode.
        if (_travelMode == stored.travelMode) {
            choices.putAll(stored.choicesByVisit())
        }
        _legs = emptyList()
        _snapsToPaths = stored.snapsToPaths
        rebuildLegs()
    }

    fun clear() {
        heldLines.clear()
        _drag = null
        _places = emptyList()
        memo.clear()
        choices.clear()
        if (isEmpty) return
        _waypoints = emptyList()
        _startIsOpen = false
        rebuildLegs()
    }

    internal fun addTrace(addition: TrailAddition, waiting: Boolean) {
        _waypoints = if (addition.prepend) addition.points + _waypoints else _waypoints + addition.points
        _startIsOpen = false
        if (addition.closes) _returnsToStart = true
        _legs = heldLines.lay(addition, waiting, _legs, choices, memo)
        if (!waiting) addition.ways.forEach(::choose)
        rebuildLegs()
    }

    private fun choose(way: TrailLegChoice) {
        val leg = way.asLeg(checkNotNull(way.arrivingAtId))
        choices[leg.visit] = way
        memo.remember(leg, chosen = true)
    }

    /**
     * Takes a held line off the route to lay it down again, and answers its own stops. A loop the
     * line did not close stays one, with the way back it had before. Changes nothing and answers
     * `null` once the hiker has changed the line or gone on from it.
     */
    internal fun liftTrace(addition: TrailAddition): List<TrailWaypoint>? {
        val current = addition.takeIf(heldLines::hasWhole)?.unchangedPoints(this) ?: return null
        heldLines.drop(addition)?.giveBack(choices, memo)
        _waypoints = if (addition.prepend) _waypoints.drop(current.size) else _waypoints.dropLast(current.size)
        if (addition.closes) _returnsToStart = false
        _startIsOpen = _waypoints.size == 1 && addition.startWasOpen
        rebuildLegs()
        return current
    }

    /** Whether [addition] can still run along the route, now or after another edit. */
    internal fun holds(addition: TrailAddition) = heldLines.has(addition)

    /** Whether anything on the route still depends on the paths of [addition]. */
    internal fun awaitsPaths(addition: TrailAddition) = heldWays.values.any { it.line.addition === addition } ||
        heldLines.hasWhole(addition) &&
        addition.unchangedPoints(this) != null

    /**
     * Lands what was found for a held line where it stands, since taking it off the route would undo
     * an edit. No stop moves. Each leg left of the line follows its part of [trace], or stays as it
     * was drawn, and is then asked of the router only for ways to offer beside it. While the drawing
     * does not follow paths, which draws every leg straight, the line's bends become stops instead.
     */
    internal fun settleHeldWays(addition: TrailAddition, trace: TrailTrace) {
        if (_snapsToPaths) {
            heldLines.settle(addition, trace)
        } else {
            _waypoints = heldWays.values.filter { it.line.addition === addition }.withBends(_waypoints)
            heldLines.drop(addition)
        }
        rebuildLegs()
    }

    /**
     * Flags the legs of strokes still held for matching as refused, each keeping the shape it was
     * drawn in as the way chosen for it, so asking again offers a path and never straightens it.
     */
    internal fun refuseHeldWays(outage: TrailLegOutage) {
        val refused = heldWays.keys
        heldLines.refuse()
        rebuildLegs()
        publish(_legs.map { leg -> if (leg.id in refused) leg.copy(snap = TrailLegSnap.Refused(outage)) else leg })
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
        get() = if (offersReturnToStart) {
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

    /** The found place [placeId], or `null` for one the drawing does not hold. */
    fun foundPlace(placeId: String): TrailPoint? = _places.firstOrNull { it.id == placeId }

    /**
     * Adds what one search found, keeping each place once ([TrailDraftFoundPlaces.unknown]).
     * Answers the places that were new.
     */
    fun addPlaces(found: List<TrailPoint>): List<TrailPoint> {
        val added = TrailDraftFoundPlaces.unknown(held = _places, found = found)
        if (added.isNotEmpty()) _places = _places + added
        return added
    }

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
        val leg = _legs.getOrNull(intoLegAt) ?: return
        val stop = TrailWaypoint.at(coordinate, name = name)
        heldWays[leg.id]?.let { it.line.put(stop, into = it) }
        val updated = _waypoints.toMutableList()
        updated.add(intoLegAt + 1, stop)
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
        heldLines.keepOnly(_waypoints)
        rebuildLegs()
        return true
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

    /** Draws the route in [mode], or in its [TrailTravelMode.offeredMode] when it is not offered. */
    fun setTravelMode(mode: TrailTravelMode): Boolean {
        val offered = mode.offeredMode
        if (_travelMode == offered) return false
        _drag = null
        _travelMode = offered
        memo.clear()
        choices.clear()
        heldLines.forgetAnswers()
        // A leg released from a chosen alternative may now run along a waiting line.
        _legs = emptyList()
        rebuildLegs()
        return true
    }

    fun chooseAlternative(legIndex: Int, alternativeIndex: Int): Boolean {
        val chosen = _legs.getOrNull(legIndex)?.choosing(alternativeIndex)
        if (chosen != null) {
            choices[chosen.visit] = TrailLegChoice.fromLeg(chosen)
            val updated = _legs.toMutableList()
            updated[legIndex] = chosen
            publish(updated)
            // Another leg may have the part of a drawn line that this one leaves.
            if (heldLines.leave(chosen.visit)) rebuildLegs()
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

    /** Whether a leg between [ends] waits for the router, and not for the paths of a line drawn there since. */
    fun awaitsRouter(ends: TrailLegEnds) = _legs.any { it.ends == ends && it.snap.isRouting && it.id !in heldWays }

    fun applyRoute(ends: TrailLegEnds, route: TrailLegRoute) {
        publish(
            _legs.map { leg ->
                val chosen = choices[leg.visit]
                when {
                    leg.ends != ends || !leg.snap.isRouting || leg.id in heldWays -> leg
                    chosen == null -> leg.along(route)
                    // Nobody vouches for this way, so the leg says why, and may be asked about again.
                    chosen.hasUncheckedAccess && !route.snap.offersWays ->
                        chosen.asLeg(leg.id).copy(snap = route.snap)
                    else -> {
                        val offered = leg.along(route)
                        val applied = if (route.snap.offersWays) offered.taking(chosen) else chosen.asLeg(leg.id)
                        choices[leg.visit] = TrailLegChoice.fromLeg(applied)
                        applied
                    }
                }
            }
        )
    }

    /**
     * Legs drawn without the trail graph's say: a straight line the router found no path for, or
     * one it could not read the graph for. An area downloaded since may hold the path, so these
     * may be asked again. A leg the hiker chose a way for, a leg too long to route, a leg still
     * being asked, and every leg of a drawing that does not follow paths keep what they have.
     */
    fun legsDrawnWithoutGraph(): List<TrailLegEnds> {
        if (!_snapsToPaths) return emptyList()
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
        val lands = !route.snap.isRouting && !route.snap.isRetryable && _snapsToPaths
        var refreshes = false
        val updated = _legs.map { leg ->
            val replaces = lands &&
                leg.ends == ends &&
                leg.isDrawnWithoutGraph() &&
                (leg.coordinates != route.coordinates || leg.snap != route.snap)
            if (replaces) {
                refreshes = true
                leg.along(route)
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

    private fun TrailLeg.isDrawnWithoutGraph(): Boolean = !choices.containsKey(visit) &&
        (snap == TrailLegSnap.Unmapped(TrailLegGap.NO_PATH_BETWEEN) || snap is TrailLegSnap.Refused)

    fun abandonRouting(ends: TrailLegEnds) {
        publish(
            _legs.map { leg ->
                val isAsked = leg.ends == ends && leg.snap.isRouting && leg.id !in heldWays
                if (isAsked) leg.copy(snap = TrailLegSnap.Freehand) else leg
            }
        )
    }

    fun stopRouting() {
        publish(
            _legs.map { leg ->
                if (leg.snap.isRouting && leg.id !in heldWays) leg.copy(snap = TrailLegSnap.Freehand) else leg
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

    /**
     * One leg per adjacent pair, and for a loop one more from the last point back to the first,
     * built and kept exactly as the others are. It arrives at the first point, so it carries that
     * point's id, which no other leg does.
     */
    private fun rebuildLegs() {
        if (_returnsToStart && _waypoints.size < FEWEST_POINTS_IN_A_LOOP) _returnsToStart = false
        val pairs = _waypoints.legPairs(_returnsToStart)
        // What a leg was while its line waited, or before it got or lost its part of one, is no answer now.
        val before = _legs.filterNot { it.id in heldWays }
        val changed = heldLines.follow(pairs, choices, memo)
        val resolved = before.filterNot { it.visit in changed }.associateBy { it.visit }
        val rebuilt = ArrayList<TrailLeg>(pairs.size)
        for ((prev, next) in pairs) {
            val visit = TrailLegVisit.between(prev, next)
            val ends = visit.ends
            val existing = resolved[visit]
            val remembered = if (_snapsToPaths) memo.leg(ends, arrivingAtId = next.id) else null
            val held = heldWays[next.id]
            val chosen = choices[visit].takeIf { _snapsToPaths }
            rebuilt.add(
                when {
                    held != null -> held.way.asLeg(next.id).copy(snap = TrailLegSnap.Routing)
                    remembered != null && chosen != null && remembered.coordinates == chosen.coordinates -> remembered
                    existing != null -> existing
                    // On restore show the chosen geometry while asking for alternatives.
                    chosen != null -> chosen.asLeg(next.id).copy(snap = TrailLegSnap.Freehand)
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
                if (leg.id in heldWays) return@map leg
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
        for (leg in rebuilt) memo.remember(leg, chosen = leg.visit in choices)
        _legs = rebuilt
        waypointDistances = computeDistances(rebuilt, _waypoints.size)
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

private fun List<TrailWaypoint>.legPairs(loop: Boolean): List<Pair<TrailWaypoint, TrailWaypoint>> {
    val outward = zipWithNext()
    return if (loop && size >= TrailDraftEngine.FEWEST_POINTS_IN_A_LOOP) outward + (last() to first()) else outward
}

/** Expand a legacy endpoint preference only onto the visits present when the drawing was saved. */
private fun StoredTrailDraft.choicesByVisit(): Map<TrailLegVisit, TrailLegChoice> = buildMap {
    val byVisit = chosenLegs.associateBy { TrailLegVisit(it.ends, it.arrivingAtId) }
    for ((from, to) in waypoints.legPairs(returnsToStart)) {
        val visit = TrailLegVisit.between(from, to)
        val choice = byVisit[visit] ?: byVisit[TrailLegVisit(visit.ends, null)] ?: continue
        put(visit, choice.copy(arrivingAtId = to.id))
    }
}
