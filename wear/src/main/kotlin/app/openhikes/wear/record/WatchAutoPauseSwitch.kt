package app.openhikes.wear.record

import android.content.Context
import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.watch.WatchLinkCodec
import app.openhikes.core.common.watch.WatchLinkPaths
import app.openhikes.core.common.watch.WearableLinkReceiver
import app.openhikes.core.common.watch.WearableMessage
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.nio.file.Files
import javax.inject.Inject
import javax.inject.Singleton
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
 * Whether a walk the watch records pauses by itself when the hiker stops. The watch has no setting
 * of its own: it follows the phone's Auto-Pause switch.
 */
fun interface WatchAutoPauseSwitch {
    /** The switch now, and again each time it is turned. */
    fun isOn(): Flow<Boolean>
}

/**
 * The phone's switch as it last told the watch ([WatchLinkPaths.SETTINGS]), kept for the walks
 * recorded while the phone is away. On until the phone has said otherwise, as the phone's own
 * switch is, so a phone app from before it told the watch leaves a watch that pauses by itself.
 *
 * What is kept is one empty file, there only while the switch is off, in `noBackupFilesDir`, which
 * no backup or device transfer reads. One that cannot be written holds for this run of the app, until
 * the phone says it again.
 */
@Singleton
class PhoneAutoPauseSwitch internal constructor(
    private val offMarker: File,
    private val ioDispatcher: CoroutineDispatcher,
    private val scope: CoroutineScope
) : WatchAutoPauseSwitch,
    WearableLinkReceiver {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        @IoDispatcher ioDispatcher: CoroutineDispatcher,
        @ApplicationScope scope: CoroutineScope
    ) : this(File(context.noBackupFilesDir, OFF_MARKER), ioDispatcher, scope)

    /** `null` until the phone has said, or the file was read, this run. */
    private val known = MutableStateFlow<Boolean?>(null)
    private val writes = Mutex()

    override fun isOn(): Flow<Boolean> = known.onStart { readKept() }.filterNotNull()

    private suspend fun readKept() {
        if (known.value != null) return
        val kept = withContext(ioDispatcher) { !offMarker.exists() }
        // The phone may have said meanwhile, which is newer than the file.
        known.compareAndSet(expect = null, update = kept)
    }

    override fun receive(message: WearableMessage) {
        if (message.path != WatchLinkPaths.SETTINGS) return
        known.value = WatchLinkCodec.decodeAutoPauseSetting(message.payload) ?: return
        scope.launch { writes.withLock { withContext(ioDispatcher) { keep() } } }
    }

    override fun peerReachabilityChanged(capability: String, isNearbyReachable: Boolean) = Unit

    /** Writes what is known now, so of two messages the later one stands whichever is written last. */
    private fun keep() {
        try {
            if (known.value == false) offMarker.createNewFile() else Files.deleteIfExists(offMarker.toPath())
        } catch (_: IOException) {
            // Known for this run all the same; see the class notes.
        }
    }

    private companion object {
        const val OFF_MARKER = "auto-pause-off"
    }
}
