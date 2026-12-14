package app.openhikes.core.model

/**
 * Whether this device can hold hikes in Health Connect right now.
 */
enum class HealthConnectAvailability {
    AVAILABLE,

    /** Health Connect is installed but too old for OpenHikes to talk to. */
    NEEDS_UPDATE,

    /** No Health Connect on this device or in this profile. */
    UNAVAILABLE
}

/**
 * One kind of Health Connect record OpenHikes writes for a hike. Each sits behind its own write
 * permission, which the hiker can grant or withhold one by one in Health Connect.
 */
enum class HealthConnectDataType {
    EXERCISE,
    EXERCISE_ROUTE,
    DISTANCE,
    ELEVATION_GAINED
}

/**
 * Where a hiker updates Health Connect when it is installed but too old.
 */
object HealthConnectLinks {
    const val PROVIDER_UPDATE_URL =
        "market://details?id=com.google.android.apps.healthdata&url=healthconnect%3A%2F%2Fonboarding"
}

/**
 * A stretch of a session the hike was not recording, from the last point before a pause to the
 * first after it (or the walk's own start and end when it waited for a fix or stopped paused).
 */
data class HealthSessionPause(val startEpochMillis: Long, val endEpochMillis: Long)

/**
 * One timestamped point of the line a session carries as its exercise route.
 */
data class HealthRoutePoint(
    val epochMillis: Long,
    val latitude: Double,
    val longitude: Double,
    val altitudeMeters: Double? = null
)

/**
 * Everything one hiking session in Health Connect says about a recorded hike, lifted off the hike
 * as the library holds it now, so a first write, a retry, and the replacement after a route edit all
 * describe the same line the hike shows.
 *
 * ## Whose clock
 *
 * The session runs from the recording's start to its stop, as the recorded walk keeps them through
 * route edits, widened to the line's own first and last stamps so no point falls outside it. Health
 * Connect wants every route point strictly before the end, so a line whose last point is the stop
 * ends a millisecond later.
 *
 * ## Whose pauses
 *
 * The route's: every [RouteBoundary.PAUSED] leg, the wait before the first fix, and the time after
 * the last point when the hiker stopped while paused. Health Connect leaves pause segments out of a
 * session's exercise time, so its duration is the moving time the hike shows rather than the wall
 * clock. Pauses shorter than [MINIMUM_PAUSE_MILLIS] say nothing a hiker would recognize and are
 * left out.
 */
data class HikeHealthSession(
    val hikeId: HikeId,
    val startedAtEpochMillis: Long,
    val endedAtEpochMillis: Long,
    val pauses: List<HealthSessionPause>,
    val distanceMeters: Double,
    val elevationGainMeters: Double?,
    val route: List<HealthRoutePoint>
) {
    /** The session's exercise time: its span with every pause left out. */
    val activeMillis: Long
        get() = (endedAtEpochMillis - startedAtEpochMillis) -
            pauses.sumOf { it.endEpochMillis - it.startEpochMillis }

    companion object {
        const val MINIMUM_PAUSE_MILLIS = 1_000L
        private const val MAX_LATITUDE = 90.0
        private const val MAX_LONGITUDE = 180.0

        /**
         * The session [hike] owes Health Connect, or `null` for a hike that is no session: one still
         * recording, or a line with no clock.
         *
         * @param recordedWalk The walk the recording saved, whose start and stop survive route edits.
         * @param climbMeters The climb the hike shows ([HikeLocalState.climbMeters]).
         */
        fun of(hike: Hike, recordedWalk: HikeWalk?, climbMeters: Double?): HikeHealthSession? {
            val times = if (hike.isRecording) {
                emptyList()
            } else {
                hike.route.mapNotNull(RouteCoordinate::timestampEpochMillis)
            }
            if (times.isEmpty()) return null
            val firstTime = times.min()
            val lastTime = times.max()
            val startedAt = minOf(recordedWalk?.startedAtEpochMillis ?: firstTime, firstTime)
            val stoppedAt = maxOf(recordedWalk?.endedAtEpochMillis ?: lastTime, lastTime)
            val endedAt = maxOf(stoppedAt, lastTime + 1)
            return HikeHealthSession(
                hikeId = hike.id,
                startedAtEpochMillis = startedAt,
                endedAtEpochMillis = endedAt,
                pauses = pauses(hike.route, from = startedAt, to = stoppedAt),
                distanceMeters = hike.distanceMeters.takeIf { it.isFinite() && it > 0.0 } ?: 0.0,
                elevationGainMeters = climbMeters?.takeIf { it.isFinite() && it >= 0.0 },
                route = routePoints(hike.route)
            )
        }

        private fun pauses(route: List<RouteCoordinate>, from: Long, to: Long): List<HealthSessionPause> {
            val segments = route.toTrailRuns().pieces.mapNotNull { piece ->
                val times = piece.mapNotNull { route[it].timestampEpochMillis }
                if (times.isEmpty()) null else times.first() to times.max()
            }
            val pauses = ArrayList<HealthSessionPause>()
            var cursor = from
            for ((segmentStart, segmentEnd) in segments) {
                val start = maxOf(segmentStart, from)
                val end = minOf(segmentEnd, to)
                if (end <= start) continue
                if (start > cursor) pauses.add(HealthSessionPause(cursor, start))
                cursor = maxOf(cursor, end)
            }
            if (to > cursor) pauses.add(HealthSessionPause(cursor, to))
            return pauses.filter { it.endEpochMillis - it.startEpochMillis >= MINIMUM_PAUSE_MILLIS }
        }

        private fun routePoints(route: List<RouteCoordinate>): List<HealthRoutePoint> {
            var lastTime = Long.MIN_VALUE
            return route
                .filter { it.timestampEpochMillis != null && it.hasValidPosition() }
                .sortedBy { it.timestampEpochMillis }
                .mapNotNull { point ->
                    val time = point.timestampEpochMillis ?: return@mapNotNull null
                    if (time <= lastTime) return@mapNotNull null
                    lastTime = time
                    HealthRoutePoint(
                        epochMillis = time,
                        latitude = point.latitude,
                        longitude = point.longitude,
                        altitudeMeters = point.elevationMeters?.takeIf(Double::isFinite)
                    )
                }
        }

        private fun RouteCoordinate.hasValidPosition(): Boolean =
            latitude in -MAX_LATITUDE..MAX_LATITUDE && longitude in -MAX_LONGITUDE..MAX_LONGITUDE
    }
}
