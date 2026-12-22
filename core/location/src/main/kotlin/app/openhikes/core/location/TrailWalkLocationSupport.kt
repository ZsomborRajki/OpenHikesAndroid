package app.openhikes.core.location

import app.openhikes.core.model.RecordingEnergyProfile
import app.openhikes.core.model.TrailWalkPhase

/**
 * Coordinates the walk’s use of the shared location feed and service under the controller mutex.
 * A recording takes ownership of both, so releasing a walk must leave that recording running.
 */
internal class TrailWalkLocationSupport(
    private val locationFeed: LocationFeed,
    private val serviceBridge: RecordingServiceBridge,
    private val hikeReminderController: HikeReminderController,
    private val isRecordingActive: () -> Boolean
) {
    private var ownsLocationUpdates = false
    var permissionIssue: TrailWalkPermissionIssue? = null

    val isLocationOff: Boolean
        get() = locationFeed.isLocationOff.value

    /** See [LocationFeed.locationOffAtElapsedMillis]. */
    val locationOffAtMillis: Long?
        get() = locationFeed.locationOffAtElapsedMillis.value

    fun syncLocationFeed(walk: TrailWalkRuntimeState): LocationRegistrationResult? {
        val desiredProfile = if (isRecordingActive()) null else desiredLocationProfile(walk)
        return when {
            isRecordingActive() -> {
                ownsLocationUpdates = false
                null
            }
            desiredProfile != null -> {
                val currentProfile = locationFeed.activeProfile.value
                val result = if (!ownsLocationUpdates || currentProfile == null) {
                    locationFeed.startUpdates(desiredProfile)
                } else if (currentProfile != desiredProfile) {
                    locationFeed.updateProfile(desiredProfile)
                } else if (locationFeed.isLocationOff.value) {
                    LocationRegistrationResult.LocationOff
                } else {
                    LocationRegistrationResult.Registered
                }
                ownsLocationUpdates = result.isTaken
                result
            }
            else -> {
                if (ownsLocationUpdates) {
                    locationFeed.stopUpdates()
                    ownsLocationUpdates = false
                }
                null
            }
        }
    }

    fun recordPermissionIssueFrom(result: LocationRegistrationResult?) {
        result?.trailWalkIssue()?.let { permissionIssue = it }
    }

    fun stopServiceIfUnused() {
        if (!isRecordingActive()) {
            serviceBridge.stopService()
        }
    }

    fun refreshLocationPermission() {
        locationFeed.refreshPermissionStatus()
    }

    fun needsPausedWatchLocation(walk: TrailWalkRuntimeState): Boolean = !isRecordingActive() &&
        locationFeed.permissionStatus.value == LocationPermissionStatus.GRANTED_FINE &&
        walk.activeRecord?.phase == TrailWalkPhase.PAUSED &&
        hikeReminderController.isWatchingPausedWalk

    /** For a walk that stays paused: its reminder, if it is up, is still the way back to it. */
    fun disarmPausedWalkWatch() {
        hikeReminderController.walkCannotBeWatched()
    }

    /** As at any pause; the walk that waits for Location arms no reminder of its own. */
    fun dropWalkWarnings() {
        hikeReminderController.walkDidLoseLocation()
    }

    private fun desiredLocationProfile(walk: TrailWalkRuntimeState): RecordingEnergyProfile? {
        if (locationFeed.permissionStatus.value != LocationPermissionStatus.GRANTED_FINE) return null
        val wantsPrecise = walk.activeRecord?.phase == TrailWalkPhase.FOLLOWING ||
            // The request a walk waits with is how it hears that Location is back on.
            walk.isLocationOff ||
            (walk.isAppInForeground && walk.foregroundHike?.let { !it.isRecording && it.autoFollowEnabled } == true)
        val wantsPausedWatch = walk.activeRecord?.phase == TrailWalkPhase.PAUSED &&
            hikeReminderController.isWatchingPausedWalk
        val arrival = walk.arrivalConfirmation
        return when {
            wantsPrecise -> RecordingEnergyProfile.Precise
            // An arrival's GPS ends by itself when its time is up, even while the phone sleeps.
            arrival != null -> RecordingEnergyProfile.Precise.copy(endsAtElapsedMillis = arrival.givesUpAtElapsedMillis)
            wantsPausedWatch -> RecordingEnergyProfile.PausedWatch
            else -> null
        }
    }

    fun verifyFinePermission(): Boolean {
        locationFeed.refreshPermissionStatus()
        return when (locationFeed.permissionStatus.value) {
            LocationPermissionStatus.GRANTED_FINE -> {
                permissionIssue = null
                true
            }
            LocationPermissionStatus.GRANTED_COARSE -> {
                permissionIssue = TrailWalkPermissionIssue.PRECISE_LOCATION_REQUIRED
                false
            }
            LocationPermissionStatus.DENIED -> {
                permissionIssue = TrailWalkPermissionIssue.LOCATION_DENIED
                false
            }
        }
    }

    fun recordLocationPermissionDenied(hasCoarse: Boolean) {
        locationFeed.refreshPermissionStatus()
        val status = locationFeed.permissionStatus.value
        permissionIssue = if (hasCoarse || status == LocationPermissionStatus.GRANTED_COARSE) {
            TrailWalkPermissionIssue.PRECISE_LOCATION_REQUIRED
        } else {
            TrailWalkPermissionIssue.LOCATION_DENIED
        }
    }

    /** Whether the service runs in the foreground now, `false` when Android refused it. */
    suspend fun tryEnsureServiceStarted(): Boolean = try {
        serviceBridge.ensureStarted()
        true
    } catch (_: SecurityException) {
        false
    } catch (_: IllegalStateException) {
        false
    }
}
