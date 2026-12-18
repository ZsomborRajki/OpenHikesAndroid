package app.openhikes.feature.walks

import app.openhikes.core.model.ElevationChartCoverage
import app.openhikes.core.model.GeoBoundingBox
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeWalk
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.TrailWalkRecord
import app.openhikes.core.model.climb
import app.openhikes.core.model.coveredPolylineSegments

/**
 * The trail a walk's summary is drawn along: its profile, its own climb, and the
 * [TrailWalkRecord.routeRevision] the walk is compared against.
 *
 * Built off the main thread once per line ([prepare]), it answers every question the summary has of
 * the route: the graph and the ascent it shows, whether the trail is still the one the walk was
 * walked along, and the geometry the covered stretches are drawn over. A walk's stretches are
 * meters from the start of *that* route, so a route re-imported or edited since would draw them
 * against the wrong geometry, and the line, not its length, is what says so: a reversed route is as
 * long as it was.
 */
internal data class WalkSummaryTrail(val profile: RouteProfile, val revision: String, val ascentMeters: Double?) {
    /** Whether [walk] was walked along this very line. */
    fun isWalkedBy(walk: HikeWalk): Boolean = walk.isAlong(revision)

    /**
     * What the summary of [walk] leads with: this trail's profile with the walk's stretches on it,
     * or the bar for a trail with no heights and a walk whose hike ([hike]) has gone.
     */
    fun graph(hike: Hike?, walk: HikeWalk): WalkSummaryGraph = if (hike == null || profile.samples.size <= 1) {
        WalkSummaryGraph.Bar
    } else {
        WalkSummaryGraph.Profile(profile, ElevationChartCoverage.of(walk, revision))
    }

    /**
     * Where the graph's tracker stands as the summary of [walk] opens: the furthest point the walk
     * reached, which is where the hiker left the trail, held to the line. The trailhead, as on the
     * hike's own screen, for a trail that has changed since.
     */
    fun trackerStart(walk: HikeWalk): Double = if (isWalkedBy(walk)) {
        walk.furthestDistanceMeters.coerceIn(0.0, profile.totalDistanceMeters)
    } else {
        0.0
    }

    /**
     * The stretches [ranges] cover along this trail as lines for the map, split at every pause so a
     * line never runs across a drive, or `null` where there are none.
     */
    fun coveredStretches(ranges: List<ClosedFloatingPointRange<Double>>): WalkSummaryStretches? = ranges
        .takeIf { it.isNotEmpty() }
        ?.let(profile::coveredPolylineSegments)
        ?.takeIf { it.isNotEmpty() }
        ?.let { segments ->
            WalkSummaryStretches(segments = segments, bounds = GeoBoundingBox.from(segments.flatten()))
        }

    companion object {
        /** Builds the trail for [route]: walks the whole line, so never on the main thread. */
        fun prepare(route: List<RouteCoordinate>): WalkSummaryTrail {
            val profile = RouteProfile.from(route)
            return WalkSummaryTrail(
                profile = profile,
                revision = TrailWalkRecord.routeRevision(route),
                ascentMeters = profile.climb(0.0, profile.totalDistanceMeters)?.gainMeters
            )
        }
    }
}

/** The stretches of a trail a walk covered, as the map draws them, and the box they fill. */
internal data class WalkSummaryStretches(val segments: List<List<GeoCoordinate>>, val bounds: GeoBoundingBox?)
