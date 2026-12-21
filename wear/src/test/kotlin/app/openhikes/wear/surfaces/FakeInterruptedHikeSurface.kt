package app.openhikes.wear.surfaces

import app.openhikes.wear.record.WatchRecordingState

/** [InterruptedHikeSurface] in memory: what is up now, as the system keeps it when the app dies. */
class FakeInterruptedHikeSurface : InterruptedHikeSurface {
    val shown = mutableListOf<WatchRecordingState>()
    var hideCount = 0
        private set
    var current: WatchRecordingState? = null
        private set

    override suspend fun show(waiting: WatchRecordingState) {
        shown += waiting
        current = waiting
    }

    override suspend fun hide() {
        hideCount += 1
        current = null
    }
}
