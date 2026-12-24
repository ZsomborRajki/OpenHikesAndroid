package app.openhikes.wear.ui

import android.content.res.Resources
import androidx.annotation.StringRes
import app.openhikes.core.model.CompassPoint
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.WatchFollowPosition
import app.openhikes.wear.R
import app.openhikes.wear.follow.TrailFollowState
import app.openhikes.wear.format.WatchFigureFormatter

/**
 * A trail's map in words, for TalkBack: which trail it is and, while it is followed, what the map
 * shows of the hiker. On the trail, how much is left; off it, how far away its nearest point is and in
 * which direction, which is what the dashed line shows; and the way the hiker faces. With no current
 * position none of that is known, and it says so.
 */
internal object TrailMapSpeech {
    fun describe(
        resources: Resources,
        title: String,
        following: TrailFollowState?,
        distanceUnit: DistanceUnit,
        position: WatchFollowPosition?,
        facing: CompassPoint?
    ): String {
        val name = resources.getString(R.string.map_description, title)
        if (following == null) return name
        val reading = following.reading
        val left = WatchFigureFormatter.spokenDistance(resources, reading.metersLeft, distanceUnit)
        val details = when {
            reading.hasReachedEnd -> listOf(resources.getString(R.string.follow_reached_end))
            position == null || reading.isOnTrail == null -> listOf(resources.getString(R.string.follow_finding))
            reading.isOnTrail == true ->
                listOf(resources.getString(R.string.follow_on_trail), resources.getString(R.string.follow_left, left))
            else -> listOf(
                resources.getString(R.string.follow_off_trail),
                resources.getString(
                    R.string.map_nearest_trail,
                    WatchFigureFormatter.spokenDistance(resources, position.offTrailMeters, distanceUnit),
                    resources.getString(
                        CompassPoint.facing(
                            RouteGeometry.bearing(position.coordinate, position.nearestOnTrail)
                        ).label
                    )
                )
            )
        }
        val direction = facing?.takeUnless { reading.hasReachedEnd }
            ?.let { resources.getString(R.string.map_facing, resources.getString(it.label)) }
        // A line each, which TalkBack pauses at in every language.
        return (listOf(name) + details + listOfNotNull(direction)).joinToString(separator = "\n")
    }

    private val CompassPoint.label: Int
        @StringRes get() = when (this) {
            CompassPoint.NORTH -> R.string.compass_north
            CompassPoint.NORTHEAST -> R.string.compass_northeast
            CompassPoint.EAST -> R.string.compass_east
            CompassPoint.SOUTHEAST -> R.string.compass_southeast
            CompassPoint.SOUTH -> R.string.compass_south
            CompassPoint.SOUTHWEST -> R.string.compass_southwest
            CompassPoint.WEST -> R.string.compass_west
            CompassPoint.NORTHWEST -> R.string.compass_northwest
        }
}
