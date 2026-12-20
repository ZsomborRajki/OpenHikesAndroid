package app.openhikes.wear.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.format.DateFormat
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleStartEffect

/**
 * Observes [DateFormat.is24HourFormat] on the watch and refreshes when returning to the screen or
 * when the system clock format or locale changes, without requiring a process restart.
 */
@Composable
internal fun rememberWatchIs24HourClock(): Boolean {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val is24Hour = remember(context, configuration) {
        mutableStateOf(DateFormat.is24HourFormat(context))
    }
    // Keyed to the state it writes, so a configuration change never leaves callbacks on a stale one.
    LifecycleStartEffect(context, is24Hour) {
        val refresh = { is24Hour.value = DateFormat.is24HourFormat(context) }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                refresh()
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_LOCALE_CHANGED)
        }
        context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                refresh()
            }
        }
        runCatching {
            context.contentResolver.registerContentObserver(
                Settings.System.getUriFor(Settings.System.TIME_12_24),
                false,
                observer
            )
        }
        refresh()
        onStopOrDispose {
            context.unregisterReceiver(receiver)
            runCatching { context.contentResolver.unregisterContentObserver(observer) }
        }
    }
    return is24Hour.value
}
