package app.openhikes.core.location

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.location.Location
import android.location.LocationManager
import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.elevation.SeaLevelHeights
import app.openhikes.core.model.LocationFix
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Receives the fixes [AndroidTrailArrivalWatch] asked Android for and hands the newest to
 * [BackgroundTrailTracker]. Not exported: only the delivery intent OpenHikes made reaches it.
 *
 * The broadcast is held open until the fix is judged, so a process started for it lives long
 * enough to start confirming the arrival ([TrailWalkController.confirmArrival]), within the few
 * seconds Android allows a location delivery to start a foreground service.
 */
@AndroidEntryPoint
class TrailArrivalReceiver : BroadcastReceiver() {
    @Inject
    lateinit var tracker: BackgroundTrailTracker

    @Inject
    lateinit var clock: HikeClock

    @Inject
    lateinit var heights: SeaLevelHeights

    @Inject
    @ApplicationScope
    lateinit var applicationScope: CoroutineScope

    override fun onReceive(context: Context, intent: Intent) {
        val fix = newestFix(intent, clock, heights) ?: return
        val pendingResult: PendingResult? = goAsync()
        applicationScope.launch {
            try {
                tracker.onBackgroundFix(fix)
            } finally {
                pendingResult?.finish()
            }
        }
    }

    companion object {
        const val ACTION_FIX = "app.openhikes.location.action.TRAIL_ARRIVAL_FIX"

        /** The newest fix [intent] carries, from a batch or alone; `null` for anything else it says. */
        internal fun newestFix(intent: Intent, clock: HikeClock, heights: SeaLevelHeights): LocationFix? {
            if (intent.action != ACTION_FIX) return null
            val batch = intent.getParcelableArrayExtra(LocationManager.KEY_LOCATIONS, Location::class.java)
            val single = intent.getParcelableExtra(LocationManager.KEY_LOCATION_CHANGED, Location::class.java)
            val newest = batch?.filterNotNull()?.maxByOrNull { it.elapsedRealtimeNanos } ?: single
            return newest?.toLocationFix(clock, heights)
        }
    }
}
