package app.openhikes.wear.link

import app.openhikes.core.common.watch.WatchLinkCodec
import app.openhikes.core.common.watch.WatchLinkPaths
import app.openhikes.core.common.watch.WearableLinkReceiver
import app.openhikes.core.common.watch.WearableMessage
import app.openhikes.core.model.WatchPhoneSettings
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * One of the phone's switches as it last told the watch ([WatchLinkPaths.SETTINGS]), kept for while
 * the phone is away. [isOnUnlessTold] until the phone has said otherwise, which is how the phone's own
 * switch starts, so a phone app from before it told the watch leaves the watch as that phone would be.
 *
 * What is kept is one empty file, [changedMarker], there only while the switch is not
 * [isOnUnlessTold], in `noBackupFilesDir`, which no backup or device transfer reads. One that cannot
 * be written holds for this run of the app, until the phone says it again.
 */
abstract class KeptPhoneSwitch(
    private val changedMarker: File,
    private val isOnUnlessTold: Boolean,
    private val ioDispatcher: CoroutineDispatcher,
    private val scope: CoroutineScope
) : WearableLinkReceiver {
    /** `null` until the phone has said, or the file was read, this run. */
    private val known = MutableStateFlow<Boolean?>(null)
    private val writes = Mutex()

    /** This switch among those the phone told of; `null` when it did not say. */
    protected abstract fun readFrom(settings: WatchPhoneSettings): Boolean?

    /** The switch now, and again each time it is turned. */
    open fun isOn(): Flow<Boolean> = known.onStart { readKept() }.filterNotNull()

    private suspend fun readKept() {
        if (known.value != null) return
        val kept = withContext(ioDispatcher) { changedMarker.exists() != isOnUnlessTold }
        // The phone may have said meanwhile, which is newer than the file.
        known.compareAndSet(expect = null, update = kept)
    }

    override fun receive(message: WearableMessage) {
        if (message.path != WatchLinkPaths.SETTINGS) return
        known.value = WatchLinkCodec.decodeSettings(message.payload)?.let(::readFrom) ?: return
        scope.launch { writes.withLock { withContext(ioDispatcher) { keep() } } }
    }

    override fun peerReachabilityChanged(capability: String, isNearbyReachable: Boolean) = Unit

    /** Writes what is known now, so of two messages the later one stands whichever is written last. */
    private fun keep() {
        try {
            if (known.value == isOnUnlessTold) {
                Files.deleteIfExists(changedMarker.toPath())
            } else {
                changedMarker.createNewFile()
            }
        } catch (_: IOException) {
            // Known for this run all the same; see the class notes.
        }
    }
}
