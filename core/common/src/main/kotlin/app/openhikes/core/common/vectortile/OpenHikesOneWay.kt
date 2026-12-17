package app.openhikes.core.common.vectortile

/**
 * How the OpenHikes map reads the extras' `oneways` layer, where every one-way street and path is a
 * line of its own with its nodes in OpenStreetMap's order, its `kind` the way's `highway` and its
 * `oneway` either `yes` or `-1` (iOS's `VectorTileArrows`). The basemap's roads carry `oneway` too,
 * but the basemap joins a road's pieces into one line and turns a piece round where that joins it,
 * so an arrow along the basemap's line can point back: the arrows are drawn from the extras alone,
 * and a tile without them has none.
 *
 * A one-way street binds traffic, not a walker on its pavement, while a one-way footway, path,
 * flight of steps or bridleway binds whoever uses it. The two are drawn apart ([Audience]): a
 * street's arrow small and in the road's grey, as road traffic information, and a path's in the
 * path's own color with a halo, as a restriction a hiker must follow. A cycleway's arrow binds
 * cyclists, so it is drawn as traffic, never as a walker's restriction.
 */
object OpenHikesOneWay {
    const val LAYER = "oneways"
    const val KEY_KIND = "kind"
    const val KEY_ONEWAY = "oneway"

    /** Carto draws the arrows from this zoom; the extras keep the ways from zoom 15. */
    const val FIRST_ZOOM = 16

    /** The way an arrow points along its line, as the line's nodes run. */
    enum class Direction(val value: String, val rotationDegrees: Float) {
        /** Along the way: `oneway=yes`, and a roundabout with no `oneway`, which the extras write so. */
        FORWARD("yes", rotationDegrees = 0f),

        /** Against the way: `oneway=-1`. The line is not reversed; its arrow is turned round. */
        BACKWARD("-1", rotationDegrees = 180f)
    }

    /** Who a one-way way binds, which decides how its arrow is drawn. */
    enum class Audience(val kinds: List<String>) {
        /** Everyone on the way, walkers included: a path's arrow. */
        WALKERS(listOf("footway", "path", "steps", "bridleway")),

        /** Vehicles, or cyclists on a cycleway: road traffic information, not a walker's rule. */
        TRAFFIC(
            listOf(
                "motorway",
                "motorway_link",
                "trunk",
                "trunk_link",
                "primary",
                "primary_link",
                "secondary",
                "secondary_link",
                "tertiary",
                "tertiary_link",
                "residential",
                "unclassified",
                "road",
                "service",
                "living_street",
                "pedestrian",
                "track",
                "cycleway"
            )
        )
    }

    /** The way an arrow points for a way's `oneway`, or `null` where none is drawn (`no`, unknown). */
    fun direction(oneway: String?): Direction? = Direction.entries.firstOrNull { it.value == oneway }

    /** Who a way of this `kind` binds, or `null` for a kind Carto draws no arrows along. */
    fun audience(kind: String?): Audience? = Audience.entries.firstOrNull { kind in it.kinds }
}
