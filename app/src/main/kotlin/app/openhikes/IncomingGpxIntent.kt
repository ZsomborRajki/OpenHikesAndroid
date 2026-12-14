package app.openhikes

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri

/**
 * Reads the GPX file another app hands OpenHikes from an incoming activity [Intent]: a file opened
 * from Files or an attachment ([Intent.ACTION_VIEW]), or one shared to OpenHikes
 * ([Intent.ACTION_SEND]).
 *
 * `MainActivity` is exported, so any app can send it an intent naming any URI. Only `content:`
 * URIs served by another app are read: a `file:` path, or a URI of one of OpenHikes's own
 * providers, would be read with OpenHikes's own access to its private files. A user-qualified
 * authority (`10@provider`) is judged by the provider it names. An intent re-delivered because the
 * hiker reopened OpenHikes from Recents is ignored, so the same file is never imported twice.
 */
internal object IncomingGpxIntent {
    fun contentUri(intent: Intent, isOwnAuthority: (String) -> Boolean): Uri? {
        val reopenedFromRecents = intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        val uri = when {
            reopenedFromRecents -> null
            intent.action == Intent.ACTION_VIEW -> intent.data
            intent.action == Intent.ACTION_SEND -> intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                ?: intent.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri
            else -> null
        }
        val authority = uri?.authority?.substringAfterLast('@').orEmpty()
        val isForeignContent = uri?.scheme == ContentResolver.SCHEME_CONTENT &&
            authority.isNotEmpty() &&
            !isOwnAuthority(authority)
        return uri.takeIf { isForeignContent }
    }

    /** Whether [authority] names one of the content providers of this app's own package. */
    fun isOwnAuthority(context: Context, authority: String): Boolean {
        val flags = PackageManager.PackageInfoFlags.of(PackageManager.GET_PROVIDERS.toLong())
        return context.packageManager.getPackageInfo(context.packageName, flags).providers.orEmpty()
            .any { provider -> authority in provider.authority.orEmpty().split(';') }
    }
}
