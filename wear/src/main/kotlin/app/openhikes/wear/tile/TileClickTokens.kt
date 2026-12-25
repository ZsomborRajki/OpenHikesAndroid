package app.openhikes.wear.tile

import app.openhikes.core.model.WatchRecordingAction
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

internal const val WATCH_TOKEN_PREFIX = "watch:"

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
    private val issued = LinkedHashMap<String, IssuedPress>()

    /** Both the action and its target belong to the reading the tile displays. */
    fun issueFor(content: PhoneRecordingTileContent): String? = content.primaryAction?.let { action ->
        val token = content.watchWalkId?.let { WATCH_TOKEN_PREFIX + it } ?: content.phoneRecordingToken
        issue(action, token)
    }

    @Synchronized
    internal fun issue(action: WatchRecordingAction, recordingToken: String?): String {
        val id = "${PREFIX}${action.wireKey}:${UUID.randomUUID()}"
        issued[id] = IssuedPress(action, recordingToken)
        while (issued.size > MAX_ISSUED) {
            issued.remove(issued.keys.first())
        }
        return id
    }

    /** The press [clickableId] was issued for, the first time it is seen; `null` otherwise. */
    @Synchronized
    fun consume(clickableId: String): IssuedPress? = issued.remove(clickableId)

    /**
     * Whether [clickableId] is a press button's id this process never issued or already used: a
     * tile drawn before the process was recreated, or a second delivery of one tap.
     */
    @Synchronized
    fun isUnmatchedPress(clickableId: String): Boolean = clickableId.startsWith(PREFIX) && clickableId !in issued

    /** What a press button meant when it was drawn: the action, on the recording then shown. */
    data class IssuedPress(val action: WatchRecordingAction, val recordingToken: String?)

    private companion object {
        const val PREFIX = "press:"

        /** A few redraws' worth, so a tap on a frame drawn just before the latest still counts. */
        const val MAX_ISSUED = 8
    }
}
