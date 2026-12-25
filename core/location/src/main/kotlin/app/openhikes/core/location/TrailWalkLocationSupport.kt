package app.openhikes.core.location

import app.openhikes.core.model.RecordingEnergyProfile
import app.openhikes.core.model.TrailWalkPhase

/**
 * Coordinates the walk’s use of the shared location feed and service under the controller mutex.
 * Both are taken and given back through [outings], so that releasing a walk leaves a recording
 * running, whenever that began.
 */
internal class TrailWalkLocationSupport(
    private val locationFeed: LocationFeed,
    private val outings: OutingOwner,
    private val hikeReminderController: HikeReminderController
) {
    var permissionIssue: TrailWalkPermissionIssue? = null

    val isLocationOff: Boolean
        get() = locationFeed.isLocationOff.value

    /** See [LocationFeed.locationOffAtElapsedMillis]. */
    val locationOffAtMillis: Long?
        get() = locationFeed.locationOffAtElapsedMillis.value

    /**
     * Asks for the fixes the walk needs, or gives its request back when it needs none. `null` when
     * nothing was asked for: also beside a recording, whose own request serves every screen. One
     * not settled yet may still be refused, so the walk keeps the request it has until then.
     */
    fun syncLocationFeed(walk: TrailWalkRuntimeState): LocationRegistrationResult? {
        val claim = outings.claim
        // The request a walk waits with is how it hears that Location is back on.
        val following = walk.activeRecord?.phase == TrailWalkPhase.FOLLOWING || walk.isLocationOff
        val desiredProfile = when {
            locationFeed.permissionStatus.value != LocationPermissionStatus.GRANTED_FINE -> null
            following -> RecordingEnergyProfile.Precise
            claim == RecordingClaim.DRAFT -> null
            else -> otherLocationProfile(walk)
        }
        return when {
            desiredProfile == null -> {
                outings.giveWalkLocationBack { locationFeed.stopUpdates() }
                null
            }
            claim == RecordingClaim.UNSETTLED || claim == RecordingClaim.THERE -> null
            else -> outings.takeWalkLocation { isOwn -> request(desiredProfile, isOwn) }?.also { result ->
                if (following) {
                    walk.isLocationConfirmed = result.isTaken
                    permissionIssue = result.trailWalkIssue()
                }
            }
        }
    }

    private fun request(profile: RecordingEnergyProfile, isOwn: Boolean): LocationRegistrationResult {
        val currentProfile = locationFeed.activeProfile.value
        return when {
            !isOwn || currentProfile == null -> locationFeed.startUpdates(profile)
            currentProfile != profile -> locationFeed.updateProfile(profile)
            locationFeed.isLocationOff.value -> LocationRegistrationResult.LocationOff
            else -> LocationRegistrationResult.Registered
        }
    }

    fun recordPermissionIssueFrom(result: LocationRegistrationResult?) {
        result?.trailWalkIssue()?.let { permissionIssue = it }
    }

    /** Whoever still needs the service keeps it; see [OutingOwner]. */
    fun letGoOfService() = outings.walkService.stopService()

    fun refreshLocationPermission() {
        locationFeed.refreshPermissionStatus()
    }

    fun needsPausedWatchLocation(walk: TrailWalkRuntimeState): Boolean = outings.claim == RecordingClaim.NONE &&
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

    private fun otherLocationProfile(walk: TrailWalkRuntimeState): RecordingEnergyProfile? {
        val wantsPrecise = walk.isAppInForeground &&
            walk.foregroundHike?.let { !it.isRecording && it.autoFollowEnabled } == true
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
        outings.walkService.ensureStarted()
        true
    } catch (_: SecurityException) {
        false
    } catch (_: IllegalStateException) {
        false
    }
}
