package app.openhikes.wear.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.Settings
import app.openhikes.wear.follow.WatchLocationSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn

/**
 * Opens the watch's own Location setting, where only the hiker can turn it on, or all its settings
 * on a watch that has no screen for that one. Back from there is this app, as they left it. On a
 * watch with neither nothing opens, and the note beside the button says where the setting is.
 */
internal fun Context.openLocationSettings() {
    listOf(Settings.ACTION_LOCATION_SOURCE_SETTINGS, Settings.ACTION_SETTINGS).any { screen ->
        try {
            startActivity(Intent(screen))
            true
        } catch (_: ActivityNotFoundException) {
            false
        }
    }
}

/** [WatchLocationSource.locationOn] for a screen: read afresh each time it shows, as after the settings. */
internal fun WatchLocationSource.isLocationOnIn(scope: CoroutineScope): StateFlow<Boolean> =
    locationOn().stateIn(scope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), isLocationOn())

/** How long a screen's flow outlives the screen, so that turning the wrist or the activity keeps it. */
internal const val STOP_TIMEOUT_MILLIS = 5_000L
