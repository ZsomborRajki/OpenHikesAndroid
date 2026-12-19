package app.openhikes.core.ui.share

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File

/**
 * Hands a picture OpenHikes copied for sharing to Android's share sheet.
 *
 * The copy goes as a `content:` URI of the app's `FileProvider`, never a `file:` path or a
 * MediaStore entry, which on Android 15 and later would ask for media permissions OpenHikes does
 * not hold. The URI carries a read-only, non-persistable grant on both the intent and its clip:
 * the sheet may read it for its preview, and the system passes the grant on to the one app the
 * hiker picks. Both the URI and the name the provider reports end in [displayName], and the
 * intent and clip carry [mimeType], so the other app sees a named, typed picture.
 *
 * [text] rides along as the message, such as a Commons photo's credit. It goes both as
 * `EXTRA_TEXT` and as the text of the clip's item, beside the picture's URI, as Android itself
 * would put it there had the intent no clip of its own. What the receiving app does with it is up
 * to that app: mail and messaging apps put it in the body or under the picture as its caption,
 * while some photo apps keep only the picture. That is why a Commons copy carries its credit in
 * its own metadata as well.
 */
object PhotoShareSheet {
    /** Opens the share sheet for [file], or returns false when it can't be opened. */
    fun open(
        context: Context,
        file: File,
        displayName: String,
        mimeType: String,
        chooserTitle: String,
        text: String? = null,
        startActivity: (Intent) -> Unit = context::startActivity
    ): Boolean = launch(startActivity) { chooserIntent(context, file, displayName, mimeType, chooserTitle, text) }

    /**
     * Opens the share sheet for [text] alone, or returns false when it can't be opened.
     * [previewTitle] heads the sheet's preview of the text, which is where the hiker sees what is
     * being sent: Android 10 and later show no chooser title for a share. [subject] sets
     * [Intent.EXTRA_SUBJECT] for targets that use a subject line alongside [text].
     */
    fun openText(
        context: Context,
        text: String,
        chooserTitle: String,
        previewTitle: String? = null,
        subject: String? = null,
        startActivity: (Intent) -> Unit = context::startActivity
    ): Boolean = launch(startActivity) { textChooserIntent(text, chooserTitle, previewTitle, subject) }

    /** The chooser [openText] starts, for tests. */
    fun textChooserIntent(
        text: String,
        chooserTitle: String,
        previewTitle: String? = null,
        subject: String? = null
    ): Intent {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = TEXT_MIME
            putExtra(Intent.EXTRA_TEXT, text)
            previewTitle?.let { putExtra(Intent.EXTRA_TITLE, it) }
            subject?.let { putExtra(Intent.EXTRA_SUBJECT, it) }
        }
        return Intent.createChooser(send, chooserTitle)
    }

    /** The chooser [open] starts, for tests. */
    fun chooserIntent(
        context: Context,
        file: File,
        displayName: String,
        mimeType: String,
        chooserTitle: String,
        text: String? = null
    ): Intent {
        val authority = "${context.packageName}$AUTHORITY_SUFFIX"
        val uri = if (file.name == displayName) {
            FileProvider.getUriForFile(context, authority, file)
        } else {
            FileProvider.getUriForFile(context, authority, file, displayName)
        }
        val send = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            text?.let { putExtra(Intent.EXTRA_TEXT, it) }
            clipData = ClipData(displayName, arrayOf(mimeType), ClipData.Item(text, null, null, uri))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(send, chooserTitle)
    }

    private inline fun launch(startActivity: (Intent) -> Unit, chooser: () -> Intent): Boolean = try {
        startActivity(chooser())
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: IllegalArgumentException) {
        // FileProvider refuses a file outside the folders it serves.
        false
    } catch (_: SecurityException) {
        // Android or a policy denied launching the chooser.
        false
    }

    private const val AUTHORITY_SUFFIX = ".fileprovider"
    private const val TEXT_MIME = "text/plain"
}
