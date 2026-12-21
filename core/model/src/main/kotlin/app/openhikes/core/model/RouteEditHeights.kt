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

/** Whether this edit leaves a line without any height where [stored], the line it replaces, has some. */
fun EditedLine.lacksHeightsOf(stored: List<RouteCoordinate>): Boolean =
    HikeElevationFill.needsHeights(route) && !HikeElevationFill.needsHeights(stored)

/**
 * This edit with the heights of the hike's stored line, for one that [lacksHeightsOf] it: they came
 * while the editor was open, or since the edit that kept the original this one is made from.
 *
 * The edit is made once more on ground that has the heights, so it lands as it would have, had they
 * been there from the start: the points a cut or a step makes between two others get theirs too, and
 * a stretch drawn along another path has none.
 *
 * Ground an earlier edit took off and this one gives back has no heights here, and a hike with any
 * height is never asked about again. Such a line is left without heights, as the original it comes
 * from is, for the hike's page to read them for all of it.
 */
fun EditedLine.withHeightsOf(stored: RouteEditSources): EditedLine {
    val heights = stored.current.heightsByPlace()
    val ground = stored.copy(saved = stored.saved.withHeights(heights), raw = stored.raw.withHeights(heights))
    val remade = cuts.keptOf(RouteSteps.applying(steps, ground.whole(assembly).route).route)
    val kept = (if (route.isSameLineAs(remade)) remade else route).withHeights(heights)
    return if (stored.givesBackGroundIn(kept)) this else copy(route = kept)
}

private val RouteCoordinate.hasHeight: Boolean
    get() = elevationMeters?.isFinite() == true

private fun RouteCoordinate.isSamePointAs(stored: RouteCoordinate): Boolean =
    this == stored || (!hasHeight && copy(elevationMeters = stored.elevationMeters) == stored)

private fun List<RouteCoordinate>.heightsByPlace(): Map<GeoCoordinate, Double> {
    val heights = HashMap<GeoCoordinate, Double>(size)
    for (point in this) {
        val height = point.elevationMeters?.takeIf { it.isFinite() } ?: continue
        heights.putIfAbsent(point.coordinate, height)
    }
    return heights
}

private fun List<RouteCoordinate>.withHeights(heights: Map<GeoCoordinate, Double>): List<RouteCoordinate> =
    map { point ->
        val height = if (point.hasHeight) null else heights[point.coordinate]
        if (height == null) point else point.copy(elevationMeters = height)
    }

/** Whether [line] takes in a saved point that is not on the hike's line now. */
private fun RouteEditSources.givesBackGroundIn(line: List<RouteCoordinate>): Boolean {
    val here = current.mapTo(HashSet(current.size)) { it.coordinate }
    val gone = saved.map { it.coordinate }.filterTo(HashSet()) { it !in here }
    return gone.isNotEmpty() && line.any { it.coordinate in gone }
}
