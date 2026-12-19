package app.openhikes.core.location

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.openhikes.core.common.ApplicationScope
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Asks Android for background deliveries again after the phone restarts or OpenHikes is updated,
 * both of which drop the location request *Background Trail Tracking* made. It starts no service:
 * it only registers the request again, and only when a trail is still armed and allowed.
 */
@AndroidEntryPoint
class BackgroundTrailTrackingRestartReceiver : BroadcastReceiver() {
    @Inject
    lateinit var tracker: BackgroundTrailTracker

    @Inject
    @ApplicationScope
    lateinit var applicationScope: CoroutineScope

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in RESTART_ACTIONS) return
        val pendingResult: PendingResult? = goAsync()
        applicationScope.launch {
            try {
                tracker.rearm()
            } finally {
                pendingResult?.finish()
            }
        }
    }

    private companion object {
        val RESTART_ACTIONS = setOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED)
    }
}
