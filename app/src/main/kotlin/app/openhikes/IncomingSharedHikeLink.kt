package app.openhikes

import android.content.Intent
import app.openhikes.core.model.SharedHikeLinkId

/**
 * Reads the id of a hike shared as an `openhikes.app` link from an incoming activity [Intent].
 *
 * `MainActivity` is exported, so any app can send it any address, matched by its intent filter or
 * named outright. Only an [Intent.ACTION_VIEW] of exactly `https://openhikes.app/<id>` gives an id
 * ([SharedHikeLinkId.fromLink] refuses another host, a port, user info, an encoded slash, a deeper
 * path or a very long address), so nothing else ever reaches the network. The link only opens the
 * screen that shows the hike: nothing is saved, started or stopped by it.
 */
internal object IncomingSharedHikeLink {
    fun linkId(intent: Intent): SharedHikeLinkId? =
        if (intent.action == Intent.ACTION_VIEW) SharedHikeLinkId.fromLink(intent.dataString) else null
}
