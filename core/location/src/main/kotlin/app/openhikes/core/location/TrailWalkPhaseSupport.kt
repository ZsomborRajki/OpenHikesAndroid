package app.openhikes.core.location

import app.openhikes.core.model.ActivityHaptic
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.model.TrailWalkRecord
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * Pauses and resumes the walk under [DefaultTrailWalkController]'s lock, each only once its
 * milestone is on disk, and numbers the haptic cue for what happened: the change once it took
 * effect, or a refusal when the store or the foreground service would not have it.
 */
internal class TrailWalkPhaseSupport(
    private val runtime: TrailWalkRuntimeState,
    private val syncJunctionGuide: () -> Unit,
    private val publishFlows: (Long) -> Unit
) {
    /**
     * Also takes over a walk that waits for Location, which then no longer goes on by itself.
     *
     * Stored whether or not whoever asked is still there: paused on disk alone, the walk would go on
     * being followed.
     */
    suspend fun pauseLocked(current: TrailWalkRecord, now: Long): Boolean {
        val paused = current.pausedAt(now)
        val isStored = withContext(NonCancellable) { runtime.persistMilestone(paused, now) }
        if (!isStored) return refusedLocked(now)
        runtime.signal(ActivityHaptic.PAUSED)
        runtime.activeRecord = paused
        runtime.isLocationOff = false
        runtime.syncWalkPauseReminder(paused)
        runtime.publishLiveUpdate(now)
        runtime.syncLocationFeed()
        syncJunctionGuide()
        publishFlows(now)
        return true
    }

    /**
     * Location went off on the phone at [sinceEpochMillis]: the walk waits for it in a pause of its
     * own, and goes on by itself ([locationCameBackLocked]). The trail passed meanwhile was not
     * seen, so it is not covered, and its time is not walked time. No reminder is armed: with no
     * fixes there is nothing to notice the hiker walking on by. A question whether they left the
     * trail goes, as at any pause: it would stand in front of the way to the switch.
     *
     * Not cut short when the caller is, such as by the closing of the hike's sheet: a walk that
     * waits without saying so would say that it follows the trail until Location is back.
     */
    suspend fun locationWentOffLocked(sinceEpochMillis: Long, now: Long) = withContext(NonCancellable) {
        val current = runtime.activeRecord
        // Back while this waited for its turn, there is nothing to wait for.
        if (current?.phase != TrailWalkPhase.FOLLOWING || !runtime.location.isLocationOff) return@withContext
        val waiting = current.pausedAt(maxOf(sinceEpochMillis, current.lastStoredAtEpochMillis), forLocation = true)
        runtime.activeRecord = waiting
        runtime.isLocationOff = true
        runtime.offTrailQuestion = null
        runtime.location.dropWalkWarnings()
        // Not refused as the hiker's own pause is: Location is off whether or not this is stored.
        runtime.persistMilestone(waiting, now)
        runtime.signal(ActivityHaptic.PAUSED)
        runtime.publishLiveUpdate(now)
        runtime.syncLocationFeed()
        syncJunctionGuide()
        publishFlows(now)
    }

    /**
     * Location is back on: a walk that waited for it goes on with the service and the request for
     * fixes it still has. Android would refuse a new service start from the background.
     */
    suspend fun locationCameBackLocked(now: Long) {
        val waiting = runtime.activeRecord
        if (waiting == null || !runtime.isLocationOff) return
        val resumed = waiting.resumedAt(now)
        runtime.activeRecord = resumed
        runtime.isLocationOff = false
        runtime.persistMilestone(resumed, now)
        runtime.signal(ActivityHaptic.RESUMED)
        runtime.publishLiveUpdate(now)
        runtime.syncLocationFeed()
        syncJunctionGuide()
        publishFlows(now)
    }

    /**
     * The walk hears [fix], maybe the first since Location went off, for however short a time: the
     * trail and the time in between were not seen, also when the walk never waited for it, and a
     * walk about to start by itself sets off afresh.
     */
    fun heardLocked(fix: LocationFix) {
        if (fix.locationOffAtElapsedMillis == runtime.heardLocationOffAtMillis) return
        val following = runtime.activeRecord?.takeIf { it.phase == TrailWalkPhase.FOLLOWING }
        val unseenSince = following?.let { runtime.unseenSinceMillis(it, fix.locationOffAtElapsedMillis) }
        if (following != null && unseenSince != null) {
            runtime.activeRecord = following.pausedAt(unseenSince)
                .resumedAt(maxOf(unseenSince, fix.timestampEpochMillis))
            // Nor is it time off the trail: a phone that slept through the outage never waited for it.
            runtime.location.dropWalkWarnings()
        }
        runtime.pendingStart = null
        runtime.arrivalConfirmation = runtime.arrivalConfirmation?.copy(pending = null)
        runtime.heardLocationOffAtMillis = fix.locationOffAtElapsedMillis
    }

    /**
     * A walk that already waits for Location goes on by itself, the moment there is anything to go
     * on with. Any other goes on now, to the end though whoever asked is gone: a refusal halfway
     * would otherwise leave it shown as followed.
     *
     * The service is asked for first. When Android refuses it, the walk stays in the pause it is in,
     * on disk too. Its reminder goes away only once the walk goes on, so that it can be tapped again.
     */
    suspend fun resumeLocked(current: TrailWalkRecord, now: Long): Boolean =
        (runtime.isLocationOff && runtime.location.isLocationOff) ||
            withContext(NonCancellable) { goOnLocked(current, now) }

    private suspend fun goOnLocked(current: TrailWalkRecord, now: Long): Boolean {
        val resumed = current.resumedAt(now)
        if (!runtime.location.tryEnsureServiceStarted() || !runtime.persistMilestone(resumed, now)) {
            return refusedLocked(now)
        }
        runtime.activeRecord = resumed
        runtime.isLocationOff = false
        runtime.isLocationConfirmed = false
        publishFlows(now)
        return runtime.activeRecord != null && resumeFeedLocked(current, resumed, now)
    }

    private suspend fun resumeFeedLocked(current: TrailWalkRecord, resumed: TrailWalkRecord, now: Long): Boolean {
        runtime.publishLiveUpdate(now)
        // Felt only once the location feed is running: the phase above is published first, and taken
        // back below if that fails.
        val registration = runtime.syncLocationFeed()
        return if (registration?.isTaken == true) {
            runtime.isLocationConfirmed = true
            runtime.syncWalkPauseReminder(resumed)
            syncJunctionGuide()
            runtime.signal(ActivityHaptic.RESUMED)
            publishFlows(now)
            if (runtime.location.isLocationOff) locationWentOffLocked(now, now)
            true
        } else {
            runtime.location.recordPermissionIssueFrom(registration)
            runtime.signal(ActivityHaptic.FAILED)
            runtime.activeRecord = current
            runtime.persistMilestone(current, now)
            runtime.location.disarmPausedWalkWatch()
            runtime.publishLiveUpdate(now)
            runtime.syncLocationFeed()
            runtime.location.letGoOfService()
            publishFlows(now)
            false
        }
    }

    private fun refusedLocked(now: Long): Boolean {
        runtime.signal(ActivityHaptic.FAILED)
        publishFlows(now)
        return false
    }
}
