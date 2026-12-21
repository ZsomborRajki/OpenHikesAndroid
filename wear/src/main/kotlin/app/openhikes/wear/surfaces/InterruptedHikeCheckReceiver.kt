package app.openhikes.wear.surfaces

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.openhikes.core.common.ApplicationScope
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Has the watch look for an interrupted hike after it restarts (its battery ran flat mid-hike) and
 * after OpenHikes is updated (which closes the app mid-hike), when nothing else may start the app
 * for days.
 *
 * The look is the one every start of the process makes ([app.openhikes.wear.OpenHikesWatchApplication]
 * reads the journal, [WatchSurfacesSync] posts the notification), so the broadcast adds only the
 * start, and keeps the process until the notification is up, or for a few seconds when the disk is
 * slower than that: the read goes on without the broadcast, and the notification follows it if the
 * process lives. It starts no service, asks for no location, and sends nothing to the phone.
 *
 * It reaches the app's graph through a Hilt entry point, like
 * [app.openhikes.wear.record.WatchWalkRetryWorker], so that a test can give it a graph of its own.
 */
class InterruptedHikeCheckReceiver internal constructor(
    private val entryPoint: (Context) -> InterruptedHikeCheckEntryPoint
) : BroadcastReceiver() {
    constructor() : this({ context ->
        EntryPointAccessors.fromApplication(context, InterruptedHikeCheckEntryPoint::class.java)
    })

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in RESTART_ACTIONS) return
        val graph = entryPoint(context)
        val pendingResult: PendingResult? = goAsync()
        graph.applicationScope()
            .launch { withTimeoutOrNull(MAX_WAIT_MILLIS) { graph.surfacesSync().awaitJournalShown() } }
            // Also when the scope is cancelled, even before the wait began.
            .invokeOnCompletion { pendingResult?.finish() }
    }

    private companion object {
        /** Android's limit for a broadcast can be as short as 10 seconds, the app's start included. */
        const val MAX_WAIT_MILLIS = 5_000L

        val RESTART_ACTIONS = setOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED)
    }
}

/** How [InterruptedHikeCheckReceiver] reaches the app's graph. */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface InterruptedHikeCheckEntryPoint {
    fun surfacesSync(): WatchSurfacesSync

    @ApplicationScope
    fun applicationScope(): CoroutineScope
}
