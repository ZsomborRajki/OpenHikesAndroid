package app.openhikes.core.location

import app.openhikes.core.model.RecordingEnergyProfile
import app.openhikes.core.model.RecordingFailure

/**
 * The [LocationFeed] as the recording uses it. It shares the request for fixes with the followed
 * trail, so it takes it and gives it back through [outings], and gives back only what it took: a
 * recorder that finds nothing to recover, as at most launches, or whose start is refused, would
 * otherwise stop the walk under way without a word.
 */
internal class RecordingLocationFeed(private val feed: LocationFeed, private val outings: OutingOwner) :
    LocationFeed by feed {
    override fun startUpdates(profile: RecordingEnergyProfile): LocationRegistrationResult =
        outings.takeRecordingLocation { feed.startUpdates(profile) }

    override fun updateProfile(profile: RecordingEnergyProfile): LocationRegistrationResult =
        outings.takeRecordingLocation { feed.updateProfile(profile) }

    override fun stopUpdates() = outings.giveRecordingLocationBack { feed.stopUpdates() }
}

/** What a recording lacks of the hiker's permission, asked of Android anew, or `null` with all it needs. */
internal fun LocationFeed.missingAccess(): RecordingFailure? {
    refreshPermissionStatus()
    return when (permissionStatus.value) {
        LocationPermissionStatus.GRANTED_FINE -> null
        LocationPermissionStatus.GRANTED_COARSE -> RecordingFailure.PreciseLocationRequired
        LocationPermissionStatus.DENIED -> RecordingFailure.LocationDenied
    }
}
