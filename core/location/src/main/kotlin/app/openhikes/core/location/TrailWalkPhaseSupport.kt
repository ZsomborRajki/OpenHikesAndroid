package app.openhikes.core.location

import app.openhikes.core.model.ActivityHaptic
import app.openhikes.core.model.TrailWalkRecord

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
    suspend fun pauseLocked(current: TrailWalkRecord, now: Long): Boolean {
        val paused = current.pausedAt(now)
        if (!runtime.persistMilestone(paused, now)) return refusedLocked(now)
        runtime.signal(ActivityHaptic.PAUSED)
        runtime.activeRecord = paused
        runtime.syncWalkPauseReminder(paused, runtime.walkedHike)
        runtime.publishLiveUpdate(now)
        runtime.syncLocationFeed()
        syncJunctionGuide()
        publishFlows(now)
        return true
    }

    suspend fun resumeLocked(current: TrailWalkRecord, now: Long): Boolean {
        val resumed = current.resumedAt(now)
        if (!runtime.persistMilestone(resumed, now)) return refusedLocked(now)
        runtime.activeRecord = resumed
        runtime.isLocationConfirmed = false
        runtime.syncWalkPauseReminder(resumed, runtime.walkedHike)
        publishFlows(now)
        runtime.publishLiveUpdate(now)
        // Felt only once the service and location feed are running: the phase above is published
        // first, and taken back below if either fails.
        val serviceStarted = runtime.location.tryEnsureServiceStarted()
        val registration = if (serviceStarted) runtime.syncLocationFeed() else null
        return if (serviceStarted && registration is LocationRegistrationResult.Registered) {
            runtime.isLocationConfirmed = true
            syncJunctionGuide()
            runtime.signal(ActivityHaptic.RESUMED)
            publishFlows(now)
            true
        } else {
            runtime.location.recordPermissionIssueFrom(registration)
            runtime.signal(ActivityHaptic.FAILED)
            runtime.activeRecord = current
            runtime.persistMilestone(current, now)
            runtime.location.disarmPausedWalkWatch()
            runtime.publishLiveUpdate(now)
            runtime.syncLocationFeed()
            if (serviceStarted) runtime.location.stopServiceIfUnused()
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
