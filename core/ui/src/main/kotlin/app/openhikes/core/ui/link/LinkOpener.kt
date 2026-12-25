package app.openhikes.core.ui.link

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.core.net.toUri

/**
 * The kinds of link the app has: web pages, a place's phone number, and the page in the app store
 * where Health Connect is updated.
 */
private val LINK_SCHEMES = setOf("http", "https", "tel", "market")

/**
 * Opens a link in the app the phone gives it to, usually the browser, and does nothing when it
 * gives it to none. Every link a composable opens goes through this: `config/detekt/detekt.yml`
 * refuses an import of [LocalUriHandler] anywhere else, tests aside, because calling its
 * [UriHandler.openUri] bare ends the app on a phone that cannot open the link (#686).
 *
 * Only the kinds of link the app has on purpose are opened ([LINK_SCHEMES]); any other does nothing
 * and is never handed to Android. Not every link is the app's own: a photo's credit comes back from
 * a library backup as it was written there, and Android ends an app that hands on a `file:` link
 * (`FileUriExposedException`). Naming what is opened covers the kinds nobody thought of as well. The
 * scheme is read as Android reads it and handed on in lowercase, the only case in which Android finds
 * an app for it.
 *
 * Two failures are expected of such a link, and only they are caught:
 * - [IllegalArgumentException], which Compose makes of Android's `ActivityNotFoundException`: no app
 *   takes the link, on a phone with no browser or one where a work profile or a parental control
 *   turned it off.
 * - [SecurityException], which Compose lets through from `startActivity`: an app takes the link, but
 *   Android does not let OpenHikes start it.
 *
 * Anything else is a fault of the app's own and is not hidden.
 *
 * It is asked for where the link is, rather than provided once around the whole app as a safe
 * [UriHandler], because that would not reach every link: Compose gives each window its own handler
 * over whatever was provided around it, so a dialog, such as the card with a found photo's credit in
 * Trail Maker, would be back to the bare one. A test sees the links asked for by providing a
 * [UriHandler] of its own.
 */
@Composable
fun rememberLinkOpener(): (String) -> Unit {
    val uriHandler = LocalUriHandler.current
    return remember(uriHandler) { { url -> uriHandler.openOrStay(url) } }
}

private fun UriHandler.openOrStay(url: String) {
    val link = url.toUri().normalizeScheme()
    if (link.scheme !in LINK_SCHEMES) return
    try {
        openUri(link.toString())
    } catch (_: IllegalArgumentException) {
        // No app takes the link.
    } catch (_: SecurityException) {
        // Android does not let OpenHikes start the app that takes it.
    }
}
