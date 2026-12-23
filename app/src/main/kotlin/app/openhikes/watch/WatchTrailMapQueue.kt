package app.openhikes.watch

import android.content.Context
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.workDataOf
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/** Has the map pictures a watch asked for drawn, whether or not OpenHikes is on screen. */
interface WatchTrailMapQueue {
    /** Draws what [request], a message the watch [nodeId] sent, asks for, in place of its last ask. */
    fun enqueue(nodeId: String, request: ByteArray)
}

/**
 * [WatchTrailMapQueue] on WorkManager. A message from the watch wakes the app only for as long as it
 * takes to hand over: Android freezes a process nothing else keeps running within seconds, long
 * before a drawing that waits for the network is done. Expedited work keeps it running, and starts at
 * once.
 *
 * A watch asks for one block at a time, so a new request means that it has the last one or stopped
 * waiting for it: [ExistingWorkPolicy.REPLACE] drops what is left of that. Each watch has work of its
 * own ([uniqueWorkName]), since a trail goes to every watch nearby and all of them then ask at once. No
 * network constraint, since a downloaded map needs none.
 */
class WorkManagerWatchTrailMapQueue @Inject constructor(@ApplicationContext private val context: Context) :
    WatchTrailMapQueue {
    override fun enqueue(nodeId: String, request: ByteArray) {
        val workManager = try {
            WorkManager.getInstance(context)
        } catch (_: IllegalStateException) {
            // The watch hears nothing and asks again when it is next opened.
            return
        }
        workManager.enqueueUniqueWork(
            uniqueWorkName(nodeId),
            ExistingWorkPolicy.REPLACE,
            buildWorkRequest(nodeId, request)
        )
    }

    companion object {
        /** The work that draws for the watch [nodeId]. */
        fun uniqueWorkName(nodeId: String) = "watch-trail-map:$nodeId"

        fun buildWorkRequest(nodeId: String, request: ByteArray): OneTimeWorkRequest =
            OneTimeWorkRequestBuilder<WatchTrailMapWorker>()
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .setInputData(
                    workDataOf(
                        WatchTrailMapWorker.KEY_NODE_ID to nodeId,
                        WatchTrailMapWorker.KEY_REQUEST to request
                    )
                )
                .build()
    }
}
