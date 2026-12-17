package app.openhikes.core.testing

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeWalk
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.TrailWalkEndReason
import app.openhikes.core.model.TrailWalkRecord

/**
 * Shared pure-JVM test fixtures ported from iOS OpenHikesUITests / SimulatedLocations.
 */
object TestFixtures {
    const val THUMSEE_LOOP_FAST_NAME = "ThumseeLoopFast"
    const val THUMSEE_LOOP_FAST_TITLE = "Thumsee Loop (fast, simulated)"
    const val THUMSEE_LOOP_PLACES_NAME = "ThumseeLoopPlaces"
    const val THUMSEE_LOOP_PLACES_TITLE = "Thumsee Loop (places)"
    const val THUMSEE_WALK_THEN_DRIVE_NAME = "ThumseeWalkThenDrive"
    const val THUMSEE_WALK_THEN_DRIVE_TITLE = "Thumsee Walk Then Drive (simulated)"
    const val THUMSEE_THREE_DAYS_NAME = "ThumseeThreeDays"
    const val THUMSEE_DAY_ONE_TITLE = "Thumsee Day 1"
    const val THUMSEE_DAY_THREE_TITLE = "Thumsee Day 3"
    const val THUMSEE_RIDGE_PATH_GRAPH_NAME = "ThumseeRidgePath"
    const val THUMSEE_TWIN_PATHS_GRAPH_NAME = "ThumseeTwinPaths"
    const val THUMSEE_LOOP_TRAILS_GRAPH_NAME = "ThumseeLoopTrails"

    /**
     * Two ways between the same two points: a 400 m residential lane and a 518 m shore path. A hike
     * takes the path (roads cost it more), a walk takes the shorter lane.
     */
    const val THUMSEE_SHORE_OR_LANE_GRAPH_NAME = "ThumseeShoreOrLane"
    const val SEED_WALK_HALF_LOOP = "HalfLoop"
    const val CROWDED_TRAIL_TITLE = "Thumsee Crowded Trail"

    val TRAILHEAD = GeoCoordinate(latitude = 47.718420, longitude = 12.831774)
    val OFF_TRAIL_COORDINATE = GeoCoordinate(latitude = 47.709420, longitude = 12.831774)
    val REVIEWABLE_TRACE: List<GeoCoordinate> = listOf(
        GeoCoordinate(latitude = 47.71840, longitude = 12.83180),
        GeoCoordinate(latitude = 47.71860, longitude = 12.83180),
        GeoCoordinate(latitude = 47.71880, longitude = 12.83180)
    )
    val TRAIL_POINTS: List<GeoCoordinate> = listOf(
        TRAILHEAD,
        GeoCoordinate(latitude = 47.718598, longitude = 12.831420),
        GeoCoordinate(latitude = 47.718823, longitude = 12.831149),
        GeoCoordinate(latitude = 47.719219, longitude = 12.830877),
        GeoCoordinate(latitude = 47.719317, longitude = 12.830874),
        GeoCoordinate(latitude = 47.719474, longitude = 12.830948)
    )

    private const val THUMSEE_LOOP_FAST_RESOURCE = "/fixtures/ThumseeLoopFast.gpx"
    private const val THUMSEE_LOOP_PLACES_RESOURCE = "/fixtures/ThumseeLoopPlaces.gpx"
    private const val THUMSEE_WALK_THEN_DRIVE_RESOURCE = "/fixtures/ThumseeWalkThenDrive.gpx"
    private const val THUMSEE_THREE_DAYS_RESOURCE = "/fixtures/ThumseeThreeDays.gpx"
    private const val OFFLINE_COUNTRIES_SEED_RESOURCE = "/fixtures/OfflineCountriesSeed.json"
    private const val THUMSEE_RIDGE_PATH_RESOURCE = "/fixtures/ThumseeRidgePath.json"
    private const val THUMSEE_TWIN_PATHS_RESOURCE = "/fixtures/ThumseeTwinPaths.json"
    private const val THUMSEE_LOOP_TRAILS_RESOURCE = "/fixtures/ThumseeLoopTrails.json"

    fun thumseeLoopFastGpxBytes(): ByteArray {
        val stream = requireNotNull(TestFixtures::class.java.getResourceAsStream(THUMSEE_LOOP_FAST_RESOURCE)) {
            "Missing bundled GPX fixture: $THUMSEE_LOOP_FAST_RESOURCE"
        }
        return stream.use { it.readBytes() }
    }

    fun thumseeLoopPlacesGpxBytes(): ByteArray {
        val stream = requireNotNull(TestFixtures::class.java.getResourceAsStream(THUMSEE_LOOP_PLACES_RESOURCE)) {
            "Missing bundled GPX fixture: $THUMSEE_LOOP_PLACES_RESOURCE"
        }
        return stream.use { it.readBytes() }
    }

    fun thumseeWalkThenDriveGpxBytes(): ByteArray {
        val stream = requireNotNull(TestFixtures::class.java.getResourceAsStream(THUMSEE_WALK_THEN_DRIVE_RESOURCE)) {
            "Missing bundled GPX fixture: $THUMSEE_WALK_THEN_DRIVE_RESOURCE"
        }
        return stream.use { it.readBytes() }
    }

    /**
     * Three days at Thumsee, a track each: the second is unnamed. A boathouse lies on day one's
     * line, a spring on day three's, and a viewpoint on none of them.
     */
    fun thumseeThreeDaysGpxBytes(): ByteArray {
        val stream = requireNotNull(TestFixtures::class.java.getResourceAsStream(THUMSEE_THREE_DAYS_RESOURCE)) {
            "Missing bundled GPX fixture: $THUMSEE_THREE_DAYS_RESOURCE"
        }
        return stream.use { it.readBytes() }
    }

    fun offlineCountriesSeedJson(): String {
        val stream = requireNotNull(TestFixtures::class.java.getResourceAsStream(OFFLINE_COUNTRIES_SEED_RESOURCE)) {
            "Missing bundled offline countries seed fixture: $OFFLINE_COUNTRIES_SEED_RESOURCE"
        }
        return stream.use { it.readBytes().decodeToString() }
    }

    fun thumseeRidgePathGraphJson(): String = readTextResource(THUMSEE_RIDGE_PATH_RESOURCE)

    fun thumseeTwinPathsGraphJson(): String = readTextResource(THUMSEE_TWIN_PATHS_RESOURCE)

    fun thumseeLoopTrailsGraphJson(): String = readTextResource(THUMSEE_LOOP_TRAILS_RESOURCE)

    private fun readTextResource(path: String): String {
        val stream = requireNotNull(TestFixtures::class.java.getResourceAsStream(path)) {
            "Missing bundled fixture: $path"
        }
        return stream.use { it.readBytes().decodeToString() }
    }

    fun halfLoopWalk(
        hikeId: HikeId,
        routeDistanceMeters: Double,
        route: List<RouteCoordinate>,
        endedAtEpochMillis: Long = 1_760_000_000_000L
    ): HikeWalk {
        val half = routeDistanceMeters / 2.0
        val durationSeconds = 45.0 * 60.0
        return HikeWalk(
            id = "seed-half-loop-${hikeId.value}",
            hikeId = hikeId,
            startedAtEpochMillis = endedAtEpochMillis - (durationSeconds * 1000.0).toLong(),
            endedAtEpochMillis = endedAtEpochMillis,
            distanceMeters = half,
            durationSeconds = durationSeconds,
            coveredIntervals = listOf(0.0, half),
            furthestDistanceMeters = half,
            routeDistanceMeters = routeDistanceMeters,
            endReason = TrailWalkEndReason.ENDED,
            routeRevision = TrailWalkRecord.routeRevision(route)
        )
    }

    /**
     * A one-track GPX file along the Thumsee shore marking [placeCount] places (`Place 1`, …) and
     * [photoMarkerCount] photo markers, the way both apps write them: `<sym>Photo</sym>` beside a
     * `<time>`. [unreadablePlaceCount] more waypoints sit at coordinates no map has, which the parse
     * drops before any cap is spent. For the per-file waypoint caps, which a file of 201 crosses.
     */
    fun crowdedTrailGpxBytes(placeCount: Int, photoMarkerCount: Int, unreadablePlaceCount: Int = 0): ByteArray {
        val places = (1..placeCount).joinToString("") { index ->
            """<wpt lat="47.7186" lon="12.8314"><name>Place $index</name></wpt>"""
        }
        val unreadable = (1..unreadablePlaceCount).joinToString("") { index ->
            """<wpt lat="123.0" lon="12.8314"><name>Nowhere $index</name></wpt>"""
        }
        val photos = (1..photoMarkerCount).joinToString("") { index ->
            val second = (index % SECONDS_PER_MINUTE).toString().padStart(2, '0')
            val minute = (index / SECONDS_PER_MINUTE).toString().padStart(2, '0')
            """<wpt lat="47.7190" lon="12.8310"><time>2026-07-01T08:$minute:${second}Z</time>""" +
                """<name>Photo</name><sym>Photo</sym></wpt>"""
        }
        return """
            <?xml version="1.0" encoding="UTF-8"?>
            <gpx version="1.1" creator="OpenHikesTests" xmlns="http://www.topografix.com/GPX/1/1">
              $places$unreadable$photos
              <trk><name>$CROWDED_TRAIL_TITLE</name><trkseg>
                <trkpt lat="47.7184" lon="12.8318"/>
                <trkpt lat="47.7192" lon="12.8336"/>
                <trkpt lat="47.7201" lon="12.8352"/>
              </trkseg></trk>
            </gpx>
        """.trimIndent().encodeToByteArray()
    }

    /**
     * Two-segment GPX track with an explicit pause gap between `<trkseg>` blocks,
     * used to verify pause-boundary preservation across import, profile building, and export.
     */
    fun samplePausedGpxXml(): String = """
        <?xml version="1.0" encoding="UTF-8"?>
        <gpx version="1.1" creator="OpenHikesTest" xmlns="http://www.topografix.com/GPX/1/1">
          <trk>
            <name>Paused Ridge Walk</name>
            <desc>Morning climb and afternoon return</desc>
            <trkseg>
              <trkpt lat="47.718420" lon="12.831774">
                <ele>533.50</ele>
                <time>2026-01-01T08:00:00Z</time>
              </trkpt>
              <trkpt lat="47.719219" lon="12.830877">
                <ele>542.00</ele>
                <time>2026-01-01T08:05:00Z</time>
              </trkpt>
            </trkseg>
            <trkseg>
              <trkpt lat="47.730000" lon="12.850000">
                <ele>620.00</ele>
                <time>2026-01-01T09:00:00Z</time>
              </trkpt>
              <trkpt lat="47.730800" lon="12.850900">
                <ele>635.00</ele>
                <time>2026-01-01T09:05:00Z</time>
              </trkpt>
            </trkseg>
          </trk>
        </gpx>
    """.trimIndent()

    private const val SECONDS_PER_MINUTE = 60
}
