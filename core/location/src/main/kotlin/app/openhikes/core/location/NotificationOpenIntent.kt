package app.openhikes.core.location

import android.content.Context
import android.content.Intent

/**
 * Opens the app from a notification; the caller adds which screen it asks for.
 *
 * It names the launcher's activity but not the launcher's category. A tap on the app's icon is a
 * launch, which may switch the map between light and dark (`DarkModeAtLaunch`); a notification
 * tapped over the open app is not, and only this tells the two apart.
 */
internal fun Context.notificationOpenIntent(): Intent =
    (packageManager.getLaunchIntentForPackage(packageName) ?: Intent().setPackage(packageName)).apply {
        removeCategory(Intent.CATEGORY_LAUNCHER)
        addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
    }
