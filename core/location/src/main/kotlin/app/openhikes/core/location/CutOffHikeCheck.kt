package app.openhikes.core.location

import app.openhikes.core.common.HikeClock
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.model.TrailWalkRecord
import javax.inject.Inject
import kotlinx.coroutines.flow.StateFlow

/**
 * A hike that was under way when the process carrying it ended. [canGoOn] says whether it may go on
 * by itself, as opening the app would let it: it was running, not long ago, and precise location is
 * allowed.
 */
data class CutOffHike(val hike: InterruptedHike, val canGoOn: Boolean)

/**
 * Finds the hike an ended process left under way, from what that process kept on disk. It only
 * reads: bringing the hike back is [RecordingController.recoverOpenSession]'s and
 * [TrailWalkController.restoreAtLaunch]'s.
 *
 * A recording is read from its journal, without the hike library, so it is found on a launch that
 * could not open that as well. One the hiker had stopped is not cut off; the next launch saves it. A
 * followed trail is kept in the library; the stand-in for one that could not be opened holds none.
 * What the hiker had paused lost nothing, a recording they saw waiting on the recording screen is known
 * to them, and a walk without a match for too long is over: none of them is told of. How long ago is
 * asked of the clock the hike was on, which a change of the phone's leaves be.
 */
class CutOffHikeCheck @Inject constructor(
    private val journal: TrackJournal,
    private val hikeRepository: HikeRepository,
    private val locationFeed: LocationFeed,
    private val clock: HikeClock
) {
    /**
     * While `true`, [find] would take a recording the hiker has paused for one still running, should
     * the process end now: nothing at all could be written to say otherwise.
     */
    internal val wouldMissHikersPause: StateFlow<Boolean> = journal.isHikersPauseUnwritten

    suspend fun find(): CutOffHike? {
        val recording = journal.openSession()
        val walk = if (recording == null) cutOffWalk() else null
        val isKnown = recording != null && (recording.isPausedByHiker || journal.seenMark.isOn(recording))
        if (isKnown || (recording == null && walk == null)) return null
        locationFeed.refreshPermissionStatus()
        val isLocationAllowed = locationFeed.permissionStatus.value == LocationPermissionStatus.GRANTED_FINE
        return CutOffHike(
            hike = InterruptedHike(
                // Taking the permission away ends the process, so either it is what closed the app
                // or it is what the hike needs back before it can go on.
                why = if (isLocationAllowed) HikeInterruption.APP_CLOSED else HikeInterruption.LOCATION_NOT_ALLOWED,
                walkedHikeId = walk?.let { HikeId(it.hikeId) }
            ),
            canGoOn = isLocationAllowed &&
                recording?.goesOnByItself(clock.epochMillisCarriedOnFrom(recording.clockMark)) != false
        )
    }

    /** The recording screen has shown the hiker the recording that waits: it is not told of again. */
    suspend fun markRecordingSeen() {
        journal.openSession()?.let { journal.seenMark.put(it) }
    }

    private suspend fun cutOffWalk(): TrailWalkRecord? = hikeRepository.getOpenWalksInProgress()
        .getOrNull()
        .orEmpty()
        .maxByOrNull { it.lastActivityAtEpochMillis }
        ?.takeIf {
            it.phase == TrailWalkPhase.FOLLOWING && !it.isAbandoned(clock.epochMillisCarriedOnFrom(it.clockMark))
        }
}
