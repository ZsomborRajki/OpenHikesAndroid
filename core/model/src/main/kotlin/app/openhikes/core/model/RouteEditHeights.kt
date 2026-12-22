package app.openhikes.core.model

/**
 * Whether [stored] is still the line these points were read as.
 *
 * Every point has to stand where it stood, with its time, its origin, and the segment break before
 * it: an edit's cuts and steps are distances along exactly those points. A height is the one thing
 * that may differ, and only where there was none. The hike's page fills those in while the editor
 * is open ([HikeElevationFill]), which moves nothing an edit is made of. A height that was there and
 * is another one now, or is gone, came with another line.
 */
fun List<RouteCoordinate>.isSameLineAs(stored: List<RouteCoordinate>): Boolean =
    size == stored.size && indices.all { index -> this[index].isSamePointAs(stored[index]) }

/** Whether this edit has a point without a height while [stored], the line it replaces, has heights. */
fun EditedLine.lacksHeightsOf(stored: List<RouteCoordinate>): Boolean =
    route.any { !it.hasHeight } && stored.any { it.hasHeight }

/**
 * This edit with the heights the hike's stored line has and it [lacksHeightsOf].
 *
 * An edit is made from the original and its steps, and neither has to know a height the stored line
 * has: heights can come while the editor is open, or after an earlier edit, and a stretch a step drew
 * is kept without any. So both lines are made once more from the last line their steps have in common.
 * Each point there takes the height the stored line has for that very point, wherever the steps since
 * have put it, never one looked up by place: the way out and the way back over the same ground stay
 * apart. A point made between two others gets its height from those two.
 *
 * Where that still leaves a gap the stored line does not have (a stretch drawn along another path, or
 * ground an earlier edit left out), the line stays without any height, for the hike's page to read
 * them for all of it: a hike with any height is never asked about again ([HikeElevationFill]). That
 * takes heights the page itself has read. Ones the hike may have been recorded or imported with are
 * neither taken away nor mixed with the page's, so an edit that has some is left as it is unless the
 * stored heights [cameFromFill].
 */
fun EditedLine.withHeightsOf(stored: RouteEditSources): EditedLine {
    val storedMaking = stored.edit?.let { it.steps.endingIn(it.trimRange, it.endPausesTakenOff) }.orEmpty()
    val unfilled = storedMaking.madeOn(stored.whole().route)
    val isAsMade = TrailWalkRecord.routeRevision(unfilled) == TrailWalkRecord.routeRevision(stored.current)
    val hasOnlyFilledHeights =
        HikeElevationFill.needsHeights(route) || (isAsMade && stored.current.cameFromFill(unfilled))
    if (!hasOnlyFilledHeights) return this

    val carried = carryingHeightsOf(stored, storedMaking.takeIf { isAsMade })
    return when {
        !route.isSameLineAs(carried.route) -> this
        carried.hasNewGap -> copy(route = route.map { it.copy(elevationMeters = null) })
        else -> copy(route = carried.route)
    }
}

/**
 * Whether the hike's page read the heights of this stored line, and those of the original it was made
 * from. [unfilled] is the same line as its original and steps make it.
 *
 * The page alone gives a height to a point that is made without one, and only when no point of the
 * line has any. A point that has one from the original as well was then saved without it, which only
 * [withHeightsOf] does, and only to heights the page has read.
 */
private fun List<RouteCoordinate>.cameFromFill(unfilled: List<RouteCoordinate>): Boolean =
    indices.any { this[it].hasHeight && !unfilled[it].hasHeight } &&
        indices.any { this[it].hasHeight && unfilled[it].hasHeight }

private class LineWithStoredHeights(val route: List<RouteCoordinate>, val hasNewGap: Boolean)

/** [storedMaking] is what the stored line was made by, or `null` where that makes another line. */
private fun EditedLine.carryingHeightsOf(
    stored: RouteEditSources,
    storedMaking: List<RouteStep>?
): LineWithStoredHeights {
    val making = steps.endingIn(cuts.range, cuts.takingOff)
    val whole = stored.whole(assembly).route
    val limit = RouteSteps.maximumPoints(whole.size)
    // Another answer to a check draws another line under the same steps: nothing on it is the same point.
    val before = storedMaking?.takeIf { assembly?.looked == stored.edit?.assembly?.looked }
    val shared = making.zip(before.orEmpty()).takeWhile { (now, then) -> now == then }.size

    // Numbers in place of heights go through the steps with their points, and tell which point is which.
    val common = making.take(shared).madeOn(whole, limit)
    val numbered = common.mapIndexed { index, point -> point.copy(elevationMeters = index.toDouble()) }
    val heights = HashMap<NumberedPoint, Double?>()
    before?.drop(shared)?.madeOn(numbered, limit)?.zip(stored.current) { point, read ->
        NumberedPoint.of(point)?.let { heights.putIfAbsent(it, read.elevationMeters) }
    }
    fun RouteCoordinate.filledAs(point: NumberedPoint?) =
        if (hasHeight) this else copy(elevationMeters = heights[point])

    val rest = making.drop(shared)
    val points = rest.madeOn(numbered, limit).map(NumberedPoint::of)
    val route = rest
        .madeOn(common.mapIndexed { index, point -> point.filledAs(NumberedPoint.of(numbered[index])) }, limit)
        .mapIndexed { index, point -> point.filledAs(points[index]) }
    return LineWithStoredHeights(
        route = route,
        hasNewGap = route.indices.any { !route[it].hasHeight && points[it] !in heights }
    )
}

/** A point of a line numbered along its way, or one made between two of them. */
private data class NumberedPoint(val number: Double, val latitude: Double, val longitude: Double) {
    companion object {
        /** `null` for a point a later step drew, which stands in for none of the numbered ones. */
        fun of(point: RouteCoordinate): NumberedPoint? =
            point.elevationMeters?.let { NumberedPoint(it, point.latitude, point.longitude) }
    }
}

/** These steps and the cut made after them, which is the same as a step that trims. */
private fun List<RouteStep>.endingIn(
    range: ClosedFloatingPointRange<Double>?,
    takingOff: RouteTrim.EndPauses
): List<RouteStep> =
    if (range == null) this else this + RouteStep.Trim(range.start, range.endInclusive, takingOff.rawValue)

private fun List<RouteStep>.madeOn(
    line: List<RouteCoordinate>,
    limit: Int = RouteSteps.maximumPoints(line.size)
): List<RouteCoordinate> = RouteSteps.applying(this, line, limit).route

private val RouteCoordinate.hasHeight: Boolean
    get() = elevationMeters?.isFinite() == true

private fun RouteCoordinate.isSamePointAs(stored: RouteCoordinate): Boolean =
    this == stored || (!hasHeight && copy(elevationMeters = stored.elevationMeters) == stored)
