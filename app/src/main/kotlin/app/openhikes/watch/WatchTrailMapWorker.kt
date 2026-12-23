package app.openhikes.watch

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import app.openhikes.core.common.watch.WatchTrailMapCodec
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject

/**
 * Draws one block of map pictures for the watch ([WorkManagerWatchTrailMapQueue]). Never retried
 * here: the watch asks again for what it still lacks.
 */
@HiltWorker
class WatchTrailMapWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val drawer: WatchTrailMapDrawer
) : CoroutineWorker(appContext, workerParams) {
    override suspend fun doWork(): Result {
        val nodeId = inputData.getString(KEY_NODE_ID)
        val request = inputData.getByteArray(KEY_REQUEST)?.let(WatchTrailMapCodec::decodeRequest)
        if (nodeId == null || request == null) return Result.failure()
        drawer.answer(nodeId, request)
        return Result.success()
    }

    companion object {
        const val KEY_NODE_ID = "node_id"
        const val KEY_REQUEST = "request"
    }
}
