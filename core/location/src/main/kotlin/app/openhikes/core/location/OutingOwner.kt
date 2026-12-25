package app.openhikes.core.location

import app.openhikes.core.model.RecordingPhase
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** How far a recording is, as far as a trail walk is concerned; see [OutingOwner]. */
internal enum class RecordingClaim {
    NONE,

    /**
     * It has not run, and may yet come to nothing: the journal is being looked at, or Android has
     * still to give a start the service and location. No walk begins beside it, and none ends for it.
     */
    UNSETTLED,

    /** A draft that never ran. An existing walk can take GPS back, but no new walk may begin. */
    DRAFT,

    /**
     * It runs, or did and is not over ([RecordingSessionState.hasRun]): the outing is a recording,
     * and a walk still under way ends.
     */
    THERE
}

/**
 * The one place that decides between a recording and a followed trail. They begin in two engines,
 * each under a lock of its own, and share a foreground service and one request for GPS fixes. The
 * recording always comes first.
 *
 * ## Which may begin
 *
 * A recording may: it asks nothing here, and is only seen, from the tap that asks for it
 * ([RecordingStarts.isPending]) to its end ([RecordingClaim]).
 *
 * A walk, and an arrival that may become one, asks [mayWalk] before it begins, and once more when
 * its first checkpoint is on disk, since a recording can be asked for while that is written: the
 * checkpoint is then taken back, and the walk never shows. A walk already under way ends as soon as
 * a recording is [RecordingClaim.THERE], and one found on disk beside such a recording is not
 * brought back. So whichever of the two began when, the recording is what is left. That holds
 * though the store may not write the end of the walk down, which it is then asked again
 * ([TrailWalkRuntimeState.writeOwedEnding]).
 *
 * ## The service and the fixes
 *
 * Each engine has its own handle on the service ([recordingService], [walkService]) and gives back
 * only what it took. The service is stopped once neither has it, and that is decided and asked for
 * under the lock under which a start is noted down: a stop goes out before whoever comes next asks
 * for the service, or not at all. In the same way a walk changes or stops the request for fixes only
 * while the recording does not have it.
 *
 * [RecordingForegroundService] also stops itself, once neither an outing nor an arrival is under
 * way, by the ID of the last start it was given, which never cancels a start asked for since.
 *
 * ## What the recorder waits for
 *
 * Of a walk's, only [lock], which is held for a call to Android at most: never across a suspension,
 * so across no write and no network request. Nothing called under it comes back here or takes an
 * engine's lock, so there is no order to get wrong. A Start from the tile or a launcher shortcut does
 * wait before it comes to the recorder, for a walk an earlier process left to be brought back
 * ([QuickSettingsRecordingCoordinator.foregroundStartHandoff]).
 */
@Singleton
internal class OutingOwner @Inject constructor(private val service: RecordingServiceBridge) {
    private enum class Outing { RECORDING, WALK }

    private val lock = Any()

    /** Who asked for the service and has not given it back. Guarded by [lock]. */
    private val serviceHolders = HashSet<Outing>()

    /** Whose request for fixes is the one Android has. Guarded by [lock]. */
    private var locationHolder: Outing? = null

    @Volatile
    private var recording: StateFlow<RecordingSessionState> = MutableStateFlow(RecordingSessionState())

    @Volatile
    private var isStartPending: () -> Boolean = { false }

    val recordingService: RecordingServiceBridge = ServiceHandle(Outing.RECORDING)
    val walkService: RecordingServiceBridge = ServiceHandle(Outing.WALK)

    val claim: RecordingClaim
        get() = recording.value.claim()

    /**
     * A failed retry can take the walk's request and give it up again between two reads of the
     * recorder's state. Deliver even consecutive drafts so the walk asks again, also on dismissal.
     */
    val claims: Flow<RecordingClaim>
        get() = recording.map { it.claim() }.distinctUntilChanged { previous, next ->
            previous == next && next != RecordingClaim.DRAFT
        }

    /** Called by the recorder as it is built, with its [state] and whether a start has yet to show there. */
    fun recorderIs(state: StateFlow<RecordingSessionState>, isStartPending: () -> Boolean) {
        recording = state
        this.isStartPending = isStartPending
    }

    /**
     * Whether a walk may begin, or go on once its first checkpoint is stored. Asked in this order no
     * recording slips through: a start stays pending until the state shows what came of it.
     */
    fun mayWalk(): Boolean = !isStartPending() && claim == RecordingClaim.NONE

    /** The recording makes or changes the request for fixes, whoever had it. */
    fun <T> takeRecordingLocation(request: () -> T): T = synchronized(lock) {
        locationHolder = Outing.RECORDING
        request()
    }

    fun giveRecordingLocationBack(stop: () -> Unit) = giveLocationBack(Outing.RECORDING, stop)

    /**
     * A walk makes or changes the request for fixes, told whether the one there is its own. `null`,
     * with nothing asked, when the recording has it.
     */
    fun takeWalkLocation(request: (isOwn: Boolean) -> LocationRegistrationResult): LocationRegistrationResult? =
        synchronized(lock) {
            if (locationHolder == Outing.RECORDING) return null
            request(locationHolder == Outing.WALK).also { result ->
                locationHolder = Outing.WALK.takeIf { result.isTaken }
            }
        }

    fun giveWalkLocationBack(stop: () -> Unit) = giveLocationBack(Outing.WALK, stop)

    private fun giveLocationBack(outing: Outing, stop: () -> Unit) = synchronized(lock) {
        if (locationHolder == outing) {
            locationHolder = null
            stop()
        }
    }

    private inner class ServiceHandle(private val outing: Outing) : RecordingServiceBridge {
        override suspend fun ensureStarted() {
            val isNew = synchronized(lock) { serviceHolders.add(outing) }
            var isRunning = false
            try {
                service.ensureStarted()
                isRunning = true
            } finally {
                // Refused. The other may have let go meanwhile, and left the service to this one.
                if (!isRunning && isNew) stopService()
            }
        }

        override fun stopService() = synchronized(lock) {
            if (serviceHolders.remove(outing) && serviceHolders.isEmpty()) service.stopService()
        }
    }
}

private fun RecordingSessionState.claim(): RecordingClaim = when {
    !isActive -> RecordingClaim.NONE
    hasRun -> RecordingClaim.THERE
    phase == RecordingPhase.FAILED || phase == RecordingPhase.PAUSED -> RecordingClaim.DRAFT
    else -> RecordingClaim.UNSETTLED
}
