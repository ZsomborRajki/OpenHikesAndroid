package app.openhikes.core.data

import app.openhikes.core.model.GpxWaypoint
import app.openhikes.core.model.HikeId

/** The current recording’s private copy of the places it can share when the library cannot open. */
fun interface RecordingDraftPlacesJournal {
    /**
     * Changes the snapshot only for the matching unsaved recording, returning whether it matched.
     * A null snapshot means places are unavailable, including while a library edit is in progress.
     */
    suspend fun replace(hikeId: HikeId, places: List<GpxWaypoint>?): Result<Boolean>
}
