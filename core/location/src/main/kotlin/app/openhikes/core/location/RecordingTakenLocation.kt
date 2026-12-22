package app.openhikes.core.location

import app.openhikes.core.model.RecordingEnergyProfile
import app.openhikes.core.model.RecordingFailure

/**
 * The [LocationFeed] and, below, the [RecordingServiceBridge] as the recording uses them. It shares
 * both with the followed trail, so it gives back only what it took: a recorder that finds nothing to
 * recover, as at most launches, or whose start is refused, would otherwise stop the walk under way
 * without a word.
 */
internal class RecordingLocationFeed(private val feed: LocationFeed) : LocationFeed by feed {
    @Volatile
    private var isTaken = false

    override fun startUpdates(profile: RecordingEnergyProfile): LocationRegistrationResult {
        isTaken = true
        return feed.startUpdates(profile)
    }

    override fun updateProfile(profile: RecordingEnergyProfile): LocationRegistrationResult {
        isTaken = true
        return feed.updateProfile(profile)
    }

    override fun stopUpdates() {
        if (!isTaken) return
        isTaken = false
        feed.stopUpdates()
    }
}

/** See [RecordingLocationFeed]. */
internal class RecordingService(private val bridge: RecordingServiceBridge) : RecordingServiceBridge {
    @Volatile
    private var isTaken = false

    override suspend fun ensureStarted() {
        isTaken = true
        bridge.ensureStarted()
    }

    override fun stopService() {
        if (!isTaken) return
        isTaken = false
        bridge.stopService()
    }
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
