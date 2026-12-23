package app.openhikes.core.location

import app.openhikes.core.model.HikeId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * A hike that stopped without the hiker asking, as [InterruptedHikeNotice] tells of it: a recording,
 * or with [walkedHikeId] the followed trail of that hike.
 */
data class InterruptedHike(val why: HikeInterruption, val walkedHikeId: HikeId? = null)

/** What stopped it, as far as OpenHikes can say for certain. */
enum class HikeInterruption {
    /** The phone has no room left to write the recording to. */
    STORAGE_FULL,

    /** The recording could not be written, for a reason only the phone knows. */
    NOT_WRITTEN,

    /** Precise location is not allowed for OpenHikes any more. */
    LOCATION_NOT_ALLOWED,

    /** Precise location is allowed, and Android took no request for it. */
    NO_LOCATION,

    /** A Start came to nothing, whatever kept it from beginning: there is no recording, and nothing to keep. */
    NOT_STARTED,

    /**
     * Android refused the service to a recording that took over from a followed trail: it waits, paused,
     * with the line walked so far.
     */
    NOT_TAKEN_OVER,

    /** The hike was stopped and could not be saved into the library. */
    NOT_SAVED,

    /** OpenHikes was closed underneath the hike: by Android, by a crash, by a restart or an update. */
    APP_CLOSED
}

/** Shows and takes back what [InterruptedHikeNotice] has to say; at most one recording and one walk. */
interface InterruptedHikeNotifier {
    fun tell(hike: InterruptedHike)

    fun withdrawRecording()

    fun withdrawWalk()
}

/**
 * A Start that came to nothing, for the map to say to a hiker who went Back before the recording
 * screen could: there is no recording, so the activity capsule has nothing to show.
 */
interface FailedStartNotice {
    /** A Start came to nothing, and the hiker has not read so in the app yet. */
    val isFailedStartUnseen: StateFlow<Boolean>

    /** The hiker has read it on the map. */
    fun onFailedStartSeen()

    /** Nothing ever failed. */
    object None : FailedStartNotice {
        override val isFailedStartUnseen: StateFlow<Boolean> = MutableStateFlow(false)
        override fun onFailedStartSeen() = Unit
    }
}

/** What the recording screen says to [InterruptedHikeNotice] once the hiker has had the time to read it. */
fun interface RecordingScreenSeen {
    /** The screen has shown [shown] that long, which the recording may have moved on from by now. */
    fun onRecordingScreenSeen(shown: RecordingSessionState)
}
