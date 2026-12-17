package app.openhikes.core.data

import android.content.Context
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.OpenHikesClock
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher

/**
 * The copies OpenHikes hands to Android's share sheet, hikes under [ShareFileStore.HIKES_DIR] and
 * photos under [ShareFileStore.PHOTOS_DIR] in the app's cache.
 *
 * The cache is never backed up or moved to a new device, and every copy is swept once its
 * [ShareFileStore.RETENTION_MILLIS] has passed: by the next share, by the storage upkeep at app
 * start, and by the sweep [sweepScheduler] runs when the newest copy expires, which outlives the
 * app's process. Nothing outside these two folders is ever swept: hike originals live in the
 * app's files, and the receiving app keeps its own copy.
 */
@Singleton
internal class ShareCache @Inject constructor(
    @ApplicationContext context: Context,
    clock: OpenHikesClock,
    @IoDispatcher ioDispatcher: CoroutineDispatcher,
    sweepScheduler: ShareCacheSweepScheduler
) {
    val hikes = ShareFileStore(
        shareRoot = { File(context.cacheDir, ShareFileStore.HIKES_DIR) },
        clock = clock,
        ioDispatcher = ioDispatcher,
        onWritten = sweepScheduler::scheduleSweep
    )

    val photos = ShareFileStore(
        shareRoot = { File(context.cacheDir, ShareFileStore.PHOTOS_DIR) },
        clock = clock,
        ioDispatcher = ioDispatcher,
        onWritten = sweepScheduler::scheduleSweep
    )

    /** Sweeps the expired copies of both folders, and whatever earlier versions left in them. */
    suspend fun sweepExpired() {
        hikes.sweepExpired()
        photos.sweepExpired()
    }
}
