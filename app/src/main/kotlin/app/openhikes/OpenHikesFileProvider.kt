package app.openhikes

import android.net.Uri
import androidx.core.content.FileProvider
import app.openhikes.core.model.HikeExportFormat

/**
 * The app's `FileProvider`, which serves the files OpenHikes shares (hikes, photos, camera
 * captures) and also names a shared `.gpx` file's type.
 *
 * Android maps no MIME type to `.gpx`, so the stock provider reports a shared hike as
 * `application/octet-stream`, and an app that asks the provider for the type, rather than reading
 * it off the share intent, would not take it for a GPX file.
 */
class OpenHikesFileProvider : FileProvider() {
    override fun getType(uri: Uri): String? {
        val type = super.getType(uri)
        val isGpx = uri.path?.endsWith(GPX_SUFFIX, ignoreCase = true) == true
        return if (isGpx) HikeExportFormat.GPX.mimeType else type
    }

    private companion object {
        const val GPX_SUFFIX = ".gpx"
    }
}
