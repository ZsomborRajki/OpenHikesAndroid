package app.openhikes.core.location

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

/**
 * The device's clock turning to a new minute, for as long as something collects [ticks].
 *
 * A seam so tests tick by hand: they never wait on the wall clock.
 */
interface MinuteTicks {
    val ticks: Flow<Unit>
}

/**
 * [MinuteTicks] from the system's own minute broadcast. Android sends it only while the phone is
 * awake, so it costs nothing in a pocket, and the first one after the screen comes on arrives at
 * once rather than a minute later, as a timer counted on the uptime clock would.
 */
internal class SystemMinuteTicks @Inject constructor(@ApplicationContext private val context: Context) : MinuteTicks {
    override val ticks: Flow<Unit> = callbackFlow {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                trySend(Unit)
            }
        }
        ContextCompat.registerReceiver(
            context,
            receiver,
            IntentFilter(Intent.ACTION_TIME_TICK),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        awaitClose { context.unregisterReceiver(receiver) }
    }
}
