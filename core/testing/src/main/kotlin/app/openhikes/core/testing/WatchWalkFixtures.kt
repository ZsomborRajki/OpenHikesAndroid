package app.openhikes.core.testing

import app.openhikes.core.model.RecordingPoint
import app.openhikes.core.model.RecordingPointFlags
import app.openhikes.core.model.WatchWalk

/** Walks recorded on the watch alone, for the watch's and the phone's tests alike. */
object WatchWalkFixtures {
    const val START_MILLIS = 1_767_225_600_000L
    const val METERS_PER_DEGREE = 111_195.0

    /** A walk of [points] fixes ten meters apart, five seconds apart. */
    fun walk(id: String = "walk-1", startedAt: Long = START_MILLIS, points: Int = 20): WatchWalk = WatchWalk(
        id = id,
        startedAtEpochMillis = startedAt,
        endedAtEpochMillis = startedAt + points * 5_000L + 1_000L,
        trailName = null,
        points = (0 until points).map { index ->
            RecordingPoint(
                latitude = 47.0 + index * 10.0 / METERS_PER_DEGREE,
                longitude = 19.0,
                timestampEpochMillis = startedAt + (index + 1) * 5_000L,
                horizontalAccuracyMeters = 5.0,
                flags = RecordingPointFlags.NONE
            )
        }
    )
}
