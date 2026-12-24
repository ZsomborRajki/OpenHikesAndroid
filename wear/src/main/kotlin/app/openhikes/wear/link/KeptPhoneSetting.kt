package app.openhikes.wear.link

import app.openhikes.core.common.watch.WatchLinkCodec
import app.openhikes.core.common.watch.WatchLinkPaths
import app.openhikes.core.common.watch.WearableLinkReceiver
import app.openhikes.core.common.watch.WearableMessage
import app.openhikes.core.model.WatchPhoneSettings
import java.io.IOException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * One of the phone's settings as it last told the watch ([WatchLinkPaths.SETTINGS]), kept for while the
 * phone is away. A message that does not say it, as from a phone app from before it did, changes nothing.
 *
 * It is kept in `noBackupFilesDir`, which no backup or device transfer reads. One that cannot be written
 * holds for this run of the app, until the phone says it again.
 */
abstract class KeptPhoneSetting<T>(private val ioDispatcher: CoroutineDispatcher, private val scope: CoroutineScope) :
    WearableLinkReceiver {
    private data class Known<T>(val value: T)

    /** `null` until the phone has said, or the file was read, this run. */
    private val known = MutableStateFlow<Known<T>?>(null)
    private val writes = Mutex()

    /** This setting among those the phone told of; `null` when it did not say. */
    protected abstract fun readFrom(settings: WatchPhoneSettings): T?

    /** What an earlier run kept, or what holds until the phone has said. Runs on the disk's dispatcher. */
    protected abstract fun readKept(): T

    /** Keeps [value] for the next run. Runs on the disk's dispatcher, and may throw an [IOException]. */
    protected abstract fun keep(value: T)

    /** The setting now, and again each time it changes. */
    protected fun setting(): Flow<T> = known.onStart { load() }.filterNotNull().map { it.value }

    private suspend fun load() {
        if (known.value != null) return
        val kept = withContext(ioDispatcher) { readKept() }
        // The phone may have said meanwhile, which is newer than the file.
        known.compareAndSet(expect = null, update = Known(kept))
    }

    override fun receive(message: WearableMessage) {
        if (message.path != WatchLinkPaths.SETTINGS) return
        known.value = Known(WatchLinkCodec.decodeSettings(message.payload)?.let(::readFrom) ?: return)
        scope.launch { writes.withLock { withContext(ioDispatcher) { keepKnown() } } }
    }

    override fun peerReachabilityChanged(capability: String, isNearbyReachable: Boolean) = Unit

    /** Writes what is known now, so of two messages the later one stands whichever is written last. */
    private fun keepKnown() {
        try {
            known.value?.let { keep(it.value) }
        } catch (_: IOException) {
            // Known for this run all the same; see the class notes.
        }
    }
}
