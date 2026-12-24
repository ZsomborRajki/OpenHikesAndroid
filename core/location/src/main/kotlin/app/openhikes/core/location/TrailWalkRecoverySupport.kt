package app.openhikes.core.location

import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.HikeClockUse
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.TrailWalkEndReason
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.model.TrailWalkRecord
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/**
 * Restores an in-progress trail walk at app launch, finalizing stale or route-changed walks, and
 * those found beside a recording, and re-arming pause reminders or live following feeds for active
 * ones.
 */
internal class TrailWalkRecoverySupport(
    private val clock: HikeClock,
    private val hikeRepository: HikeRepository,
    private val runtime: TrailWalkRuntimeState,
    private val outings: OutingOwner,
    private val syncJunctionGuide: () -> Unit,
    private val waitForLocation: suspend (now: Long) -> Unit,
    private val publishFlows: (Long) -> Unit
) {
    suspend fun restoreAtLaunchLocked() {
        val openWalks = hikeRepository.getOpenWalksInProgress().getOrNull().orEmpty()
        val newest = openWalks.maxByOrNull { it.lastActivityAtEpochMillis }
            // One that began and gave way in this process already is over, though still on disk.
            ?.takeUnless(runtime::owesEndingOf)
            ?: return
        val alreadyFinished = hikeRepository.observeWalk(newest.durableWalkId).first()
        val hike = if (alreadyFinished == null) {
            hikeRepository.observeHike(HikeId(newest.hikeId)).first()
        } else {
            null
        }
        if (alreadyFinished != null || hike == null) {
            hikeRepository.saveWalkInProgress(HikeId(newest.hikeId), null)
        } else {
            // The walk goes on on the clock it was on; publishing lets go of it if the walk is over.
            clock.hold(
                HikeClockUse.FOLLOWING,
                from = newest.clockMark,
                notBeforeEpochMillis = newest.lastStoredAtEpochMillis
            )
            val now = clock.now().toEpochMilli()
            val profile = RouteProfile.from(hike.route)
            when {
                newest.isStaleAtLaunch(now) -> finishRestoredWalkLocked(
                    record = newest,
                    hike = hike,
                    profile = profile,
                    reason = TrailWalkEndReason.ABANDONED,
                    now = now
                )
                !newest.isAlong(hike.route) -> finishRestoredWalkLocked(
                    record = newest.carriedOnAt(now),
                    hike = hike,
                    profile = profile,
                    reason = TrailWalkEndReason.ROUTE_CHANGED,
                    now = now
                )
                // The process ended before the walk had given way to it.
                outings.claim == RecordingClaim.THERE -> {
                    runtime.adoptWalk(newest, hike, profile)
                    runtime.giveWayToRecording(now)
                }
                else -> restoreLiveWalkLocked(newest.carriedOnAt(now), hike, profile, now)
            }
            publishFlows(now)
        }
    }

    private suspend fun finishRestoredWalkLocked(
        record: TrailWalkRecord,
        hike: Hike,
        profile: RouteProfile,
        reason: TrailWalkEndReason,
        now: Long
    ) {
        runtime.adoptWalk(record, hike, profile)
        runtime.finishWalk(reason, now)
    }

    private suspend fun restoreLiveWalkLocked(record: TrailWalkRecord, hike: Hike, profile: RouteProfile, now: Long) {
        // Without a screen in this process yet, nothing says that the hiker ever opened the app for
        // this walk: it goes on from what the phone holds until they do.
        runtime.junctionsOnPhoneOnly = !runtime.hasBeenOnScreen
        when {
            record.phase != TrailWalkPhase.FOLLOWING -> restorePausedWalkLocked(record, hike, profile, now)
            !runtime.location.verifyFinePermission() -> pauseWalkWithoutServiceLocked(record, hike, profile, now)
            else -> {
                runtime.adoptWalk(record, hike, profile)
                runtime.syncWalkPauseReminder(record, hike)
                publishFlows(now)
                runtime.publishLiveUpdate(now)
                val serviceStarted = runtime.location.tryEnsureServiceStarted()
                val registration = if (serviceStarted) runtime.syncLocationFeed() else null
                if (registration?.isTaken == true) {
                    runtime.isLocationConfirmed = true
                    syncJunctionGuide()
                    if (runtime.location.isLocationOff) waitForLocation(now)
                } else {
                    runtime.location.recordPermissionIssueFrom(registration)
                    runtime.location.letGoOfService()
                    withContext(NonCancellable) { pauseWalkWithoutServiceLocked(record, hike, profile, now) }
                }
            }
        }
    }

    private suspend fun restorePausedWalkLocked(record: TrailWalkRecord, hike: Hike, profile: RouteProfile, now: Long) {
        runtime.adoptWalk(record, hike, profile)
        runtime.syncWalkPauseReminder(record, hike)
        publishFlows(now)
        runtime.publishLiveUpdate(now)
        runtime.location.refreshLocationPermission()
        val startedForWatch = runtime.needsPausedWatchLocation() && runtime.location.tryEnsureServiceStarted()
        if (runtime.needsPausedWatchLocation() && !startedForWatch) {
            runtime.location.disarmPausedWalkWatch()
        }
        val registration = runtime.syncLocationFeed()
        if (startedForWatch && registration?.isTaken != true) {
            runtime.location.disarmPausedWalkWatch()
            runtime.syncLocationFeed()
            runtime.location.letGoOfService()
        }
    }

    /**
     * Adopts [record] paused and saves that, for a walk whose foreground service can't start: at
     * launch, or when a fresh start's first checkpoint can't be taken back off disk.
     */
    suspend fun pauseWalkWithoutServiceLocked(record: TrailWalkRecord, hike: Hike, profile: RouteProfile, now: Long) {
        val paused = record.pausedAt(now)
        runtime.adoptWalk(paused, hike, profile)
        runtime.persistMilestone(paused, now)
        runtime.syncWalkPauseReminder(paused, hike)
        runtime.location.disarmPausedWalkWatch()
        publishFlows(now)
        runtime.publishLiveUpdate(now)
        runtime.syncLocationFeed()
    }
}
