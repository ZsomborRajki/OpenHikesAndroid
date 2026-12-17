package app.openhikes.wear.trail

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.JunctionManeuver
import app.openhikes.core.model.TrailJunction
import app.openhikes.core.model.WatchTrail
import app.openhikes.core.model.WatchTrailShelf

internal const val METERS_PER_DEGREE = 111_195.08

/** A 2 km trail due north from 46° N 8° E with one left turn halfway. */
internal fun watchTrail(hikeId: String = "hike-1", sentAt: Long = 1_000L, title: String = "Ridge") = WatchTrail(
    hikeId = hikeId,
    title = title,
    points = listOf(GeoCoordinate(46.0, 8.0), GeoCoordinate(46.0 + 2_000.0 / METERS_PER_DEGREE, 8.0)),
    pauseIndices = emptyList(),
    junctions = listOf(TrailJunction(1_000.0, JunctionManeuver.TURN_LEFT, JunctionManeuver.TURN_RIGHT)),
    lengthMeters = 2_000.0,
    toleranceMeters = 2.0,
    sentAtEpochMillis = sentAt
)

/** Keeps the shelf in memory and counts writes. */
internal class InMemoryWatchTrailStore(var stored: WatchTrailShelf = WatchTrailShelf()) : WatchTrailStore {
    var writes = 0

    override suspend fun read(): WatchTrailShelf = stored

    override suspend fun write(shelf: WatchTrailShelf) {
        writes++
        stored = shelf
    }
}
