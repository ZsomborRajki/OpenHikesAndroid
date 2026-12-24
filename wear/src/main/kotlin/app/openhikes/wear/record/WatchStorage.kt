package app.openhikes.wear.record

import android.annotation.SuppressLint
import android.content.Context
import app.openhikes.core.common.IoDispatcher
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/** The watch's own storage, which the home screen names when none is left. */
fun interface WatchStorage {
    /**
     * Whether the watch has no storage left to speak of: no hike can be recorded on it then, and one
     * kept for the phone waits. Space comes and goes while the app runs, so each call looks again.
     */
    suspend fun isFull(): Boolean
}

/**
 * Reads the space left where the watch keeps its hikes: not what Android could make by clearing
 * caches, since a hike is only written, and is refused all the same.
 */
class DiskWatchStorage @Inject constructor(
    @ApplicationContext private val context: Context,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) : WatchStorage {
    @SuppressLint("UsableSpace")
    override suspend fun isFull(): Boolean = withContext(ioDispatcher) {
        context.noBackupFilesDir.usableSpace < LEAST_USABLE_BYTES
    }

    private companion object {
        /** As on the phone: what an app frees by closing its own files is soon taken by another. */
        const val LEAST_USABLE_BYTES = 1024L * 1024L
    }
}
