package app.openhikes

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri

/**
 * Reads the GPX files another app hands OpenHikes from an incoming activity [Intent]: a file opened
 * from Files or an attachment ([Intent.ACTION_VIEW]), one shared to OpenHikes
 * ([Intent.ACTION_SEND]), or several shared at once ([Intent.ACTION_SEND_MULTIPLE]).
 *
 * `MainActivity` is exported, so any app can send it an intent naming any URI. Only `content:`
 * URIs served by another app are read, and every URI of a share is checked on its own: a `file:`
 * path, or a URI of one of OpenHikes's own providers, would be read with OpenHikes's own access to
 * its private files. A user-qualified authority (`10@provider`) is judged by the provider it names.
 * A URI a share names twice, in its stream extra and its clip data, is read once. An intent
 * re-delivered because the hiker reopened OpenHikes from Recents is ignored, so the same file is
 * never imported twice.
 */
internal object IncomingGpxIntent {
    fun contentUri(intent: Intent, isOwnAuthority: (String) -> Boolean): Uri? =
        contentUris(intent, isOwnAuthority).firstOrNull()

    /** Every file [intent] hands over that may be read, in its order, each once. */
    fun contentUris(intent: Intent, isOwnAuthority: (String) -> Boolean): List<Uri> {
        val reopenedFromRecents = intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        val candidates = when {
            reopenedFromRecents -> emptyList()
            intent.action == Intent.ACTION_VIEW -> listOfNotNull(intent.data)
            intent.action == Intent.ACTION_SEND -> listOfNotNull(
                intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java) ?: intent.clipUris().firstOrNull()
            )
            intent.action == Intent.ACTION_SEND_MULTIPLE ->
                intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java).orEmpty().filterNotNull() +
                    intent.clipUris()
            else -> emptyList()
        }
        return candidates.filter { isForeignContent(it, isOwnAuthority) }.distinct()
    }

    private fun Intent.clipUris(): List<Uri> {
        val clip = clipData ?: return emptyList()
        return (0 until clip.itemCount).mapNotNull { clip.getItemAt(it)?.uri }
    }

    private fun isForeignContent(uri: Uri, isOwnAuthority: (String) -> Boolean): Boolean {
        val authority = uri.authority?.substringAfterLast('@').orEmpty()
        return uri.scheme == ContentResolver.SCHEME_CONTENT && authority.isNotEmpty() && !isOwnAuthority(authority)
    }

    /**
     * Whether the import must check that [uri]'s display name ends in `.gpx` before reading it: a
     * file opened with a generic type (`application/octet-stream`, XML) whose URI does not name a
     * `.gpx` file, such as a Downloads entry with an opaque document ID. A GPX type is taken at its
     * word, and so is a share of one file. A share of several files with a wildcard type (any type,
     * or any `application` type) reaches the GPX filter too and can mix other files in, so each of
     * its files is checked like a generic open.
     */
    fun needsGpxFileName(intent: Intent, uri: Uri): Boolean = intent.action in NAME_CHECKED_ACTIONS &&
        intent.type?.lowercase() !in GPX_MIME_TYPES &&
        uri.path?.endsWith(GPX_EXTENSION, ignoreCase = true) != true

    private val NAME_CHECKED_ACTIONS = setOf(Intent.ACTION_VIEW, Intent.ACTION_SEND_MULTIPLE)
    private const val GPX_EXTENSION = ".gpx"
    private val GPX_MIME_TYPES = setOf("application/gpx+xml", "application/gpx", "application/x-gpx+xml")

    /** Whether [authority] names one of the content providers of this app's own package. */
    fun isOwnAuthority(context: Context, authority: String): Boolean {
        val flags = PackageManager.PackageInfoFlags.of(PackageManager.GET_PROVIDERS.toLong())
        return context.packageManager.getPackageInfo(context.packageName, flags).providers.orEmpty()
            .any { provider -> authority in provider.authority.orEmpty().split(';') }
    }
}
