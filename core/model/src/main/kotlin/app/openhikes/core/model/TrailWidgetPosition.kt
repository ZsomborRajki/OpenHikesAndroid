package app.openhikes.core.model

/**
 * Where to split a widget line, using its original route's distance axis. A fix's coordinate
 * can lie on several passes of the same line, and decimation can shorten those passes unequally.
 */
@ConsistentCopyVisibility
data class TrailWidgetPosition internal constructor(
    val direction: TrailWalkDirection,
    internal val distanceMeters: Double,
    internal val distancesMeters: List<Double>
)

val SharedTrailSnapshot.widgetPosition: TrailWidgetPosition?
    get() {
        val direction = walk?.direction ?: return null
        val fix = liveFix ?: return null
        val axis = polylineDistancesMeters ?: return null
        val last = axis.lastOrNull() ?: return null
        return if (axis.size == polyline.size && last > 0.0 && fix.distanceAlongRouteMeters in axis.first()..last) {
            TrailWidgetPosition(direction, fix.distanceAlongRouteMeters, axis)
        } else {
            null
        }
    }
