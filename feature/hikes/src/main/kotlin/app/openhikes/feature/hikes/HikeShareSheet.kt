package app.openhikes.feature.hikes

import android.content.Context
import app.openhikes.core.data.PreparedShareFile
import app.openhikes.core.ui.share.HikeFileShareSheet

/** Hands a hike file the repository wrote for sharing to Android's share sheet ([HikeFileShareSheet]). */
internal object HikeShareSheet {
    /** Opens the share sheet for [prepared], or returns false when it can't be opened. */
    fun open(context: Context, prepared: PreparedShareFile, title: String): Boolean = HikeFileShareSheet.open(
        context = context,
        file = prepared.file,
        displayName = prepared.displayName,
        mimeType = prepared.mimeType,
        title = title
    )
}
