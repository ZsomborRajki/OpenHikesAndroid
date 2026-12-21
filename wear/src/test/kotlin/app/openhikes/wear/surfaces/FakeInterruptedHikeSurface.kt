package app.openhikes.wear.surfaces

import app.openhikes.wear.record.WatchRecordingState

/** [InterruptedHikeSurface] in memory: what is up now, as the system keeps it when the app dies. */
class FakeInterruptedHikeSurface : InterruptedHikeSurface {
    val shown = mutableListOf<WatchRecordingState>()

    /** Whether the hiker lets the app post it. */
    var isAllowed = true
    var hideCount = 0
        private set
    var current: WatchRecordingState? = null
        private set

    override suspend fun show(waiting: WatchRecordingState): Boolean {
        if (!isAllowed) return false
        shown += waiting
        current = waiting
        return true
    }

    override suspend fun hide() {
        hideCount += 1
        current = null
    }
}
