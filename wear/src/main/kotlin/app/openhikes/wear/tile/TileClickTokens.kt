package app.openhikes.wear.tile

import app.openhikes.core.model.WatchRecordingAction
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * One-use ids for the tile's buttons, so a tap acts exactly once.
 *
 * A tile learns of a tap only as the id of the last clickable in its next request, and nothing
 * promises that id is cleared before the request after. A button whose id were simply "pause"
 * would pause again on any later redraw. Each drawn button gets a fresh id instead, which works once
 * and only in the process that issued it.
 */
@Singleton
class TileClickTokens @Inject constructor() {
    private val issued = LinkedHashMap<String, WatchRecordingAction>()

    @Synchronized
    fun issue(action: WatchRecordingAction): String {
        val id = "${action.wireKey}:${UUID.randomUUID()}"
        issued[id] = action
        while (issued.size > MAX_ISSUED) {
            issued.remove(issued.keys.first())
        }
        return id
    }

    /** The action [clickableId] was issued for, the first time it is seen; `null` otherwise. */
    @Synchronized
    fun consume(clickableId: String): WatchRecordingAction? = issued.remove(clickableId)

    private companion object {
        /** A few redraws' worth, so a tap on a frame drawn just before the latest still counts. */
        const val MAX_ISSUED = 8
    }
}
