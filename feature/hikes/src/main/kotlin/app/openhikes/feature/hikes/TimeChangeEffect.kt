package app.openhikes.feature.hikes

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleStartEffect

/**
 * Calls [onTimeChanged] while the screen is started whenever the minute turns, the date changes,
 * or the hiker sets the clock or moves to another zone, so figures summed as of a moment can be
 * summed again once that moment has passed without the screen being left and shown again.
 *
 * The system sends the minute's tick only to receivers registered at runtime, and only while
 * they are, so nothing runs while the screen is stopped.
 */
@Composable
internal fun TimeChangeEffect(onTimeChanged: () -> Unit) {
    val context = LocalContext.current
    val latest by rememberUpdatedState(onTimeChanged)
    LifecycleStartEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                latest()
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_DATE_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }
        context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        // A moment may have passed while the screen was stopped.
        latest()
        onStopOrDispose { context.unregisterReceiver(receiver) }
    }
}
