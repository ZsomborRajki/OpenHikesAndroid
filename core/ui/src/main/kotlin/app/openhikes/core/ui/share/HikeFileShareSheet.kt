package app.openhikes.core.ui.share

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.content.FileProvider
import java.io.File

/**
 * Hands a hike file the repository wrote for sharing to Android's share sheet: a saved hike's from
 * its screen, or a recording kept unsaved from the recording screen.
 *
 * The file goes as a `content:` URI of the app's `FileProvider`, never as a `file:` path, with a
 * read-only grant and its format's MIME type on both the intent and its clip, so the sheet can
 * preview it and the app picked can read it. The URI ends in the hike's export name, which is
 * also the display name the provider reports.
 *
 * OpenHikes is left out of its own sheet: it opens GPX files shared to it, and taking back its
 * own hike would only import a copy of one already in the library, or, for a recording kept
 * unsaved, try to import it into a library that could not be opened.
 */
object HikeFileShareSheet {
    /** Opens the share sheet for [file], or returns false when it can't be opened. */
    fun open(context: Context, file: File, displayName: String, mimeType: String, title: String): Boolean = try {
        context.startActivity(chooserIntent(context, file, displayName, mimeType, title))
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: IllegalArgumentException) {
        // FileProvider refuses a file outside the folders it serves.
        false
    } catch (_: SecurityException) {
        // A device policy can refuse the sheet or the grant.
        false
    }

    // Only OpenHikes's own activities are queried, and an app always sees its own package.
    @SuppressLint("QueryPermissionsNeeded")
    private fun chooserIntent(
        context: Context,
        file: File,
        displayName: String,
        mimeType: String,
        title: String
    ): Intent {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData(displayName, arrayOf(mimeType), ClipData.Item(uri))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val ownTargets = context.packageManager
            .queryIntentActivities(
                Intent(send).setPackage(context.packageName),
                PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong())
            )
            .map { match -> ComponentName(match.activityInfo.packageName, match.activityInfo.name) }
        return Intent.createChooser(send, title).apply {
            if (ownTargets.isNotEmpty()) {
                putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, ownTargets.toTypedArray())
            }
        }
    }
}
