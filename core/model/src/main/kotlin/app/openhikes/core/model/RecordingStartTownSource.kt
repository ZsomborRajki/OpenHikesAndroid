package app.openhikes.core.model

/**
 * Names the town a recording started in, for the name the walk is offered at Stop.
 *
 * A name is a nicety: every failure, no data, no network, nothing within reach, is the same `null`,
 * and the walk is then named as it would have been without a town.
 */
fun interface RecordingStartTownSource {
    /** The town [start] lies in or beside, or `null` when there is nothing to call it. */
    suspend fun townName(start: GeoCoordinate): String?
}
