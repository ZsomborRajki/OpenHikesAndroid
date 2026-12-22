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
 * This edit with the heights of the hike's stored line, for one that [lacksHeightsOf] it because they
 * came while the editor was open.
 *
 * The edit is made once more on the line as [stored] now, so each point keeps the height read for
 * that very point, and one a cut or a step makes between two others gets its height from those two.
 *
 * That is all or nothing. A hike with any height is never asked about again ([HikeElevationFill]), so
 * a line with some points left without one (a stretch drawn along another path, or an edit made from
 * an original kept before the heights came) stays without heights, for the hike's page to read them
 * for all of it.
 */
fun EditedLine.withHeightsOf(stored: RouteEditSources): EditedLine {
    val remade = cuts.keptOf(RouteSteps.applying(steps, stored.whole(assembly).route).route)
    return if (route.isSameLineAs(remade) && remade.all { it.hasHeight }) copy(route = remade) else this
}

private val RouteCoordinate.hasHeight: Boolean
    get() = elevationMeters?.isFinite() == true

private fun RouteCoordinate.isSamePointAs(stored: RouteCoordinate): Boolean =
    this == stored || (!hasHeight && copy(elevationMeters = stored.elevationMeters) == stored)
