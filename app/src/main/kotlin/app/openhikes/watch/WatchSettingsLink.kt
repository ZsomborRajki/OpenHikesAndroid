package app.openhikes.watch

import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.watch.WatchLinkCodec
import app.openhikes.core.common.watch.WatchLinkPaths
import app.openhikes.core.common.watch.WearableMessage
import app.openhikes.core.common.watch.WearableMessageLink
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.model.WatchPhoneSettings
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Tells a nearby watch whether Auto-Pause is on, for the hikes it records alone, and whether Junction
 * Warnings are, for the trails it follows: the watch has no switches of its own
 * ([WatchLinkPaths.SETTINGS]).
 *
 * They go out when this process starts, when the hiker turns one, and whenever the watch
 * - asks for a reading, which it does as its app opens;
 * - confirms a trail sent to it, so one followed without the phone goes by the phone's switch even if
 *   the watch was out of reach when this process started;
 * - names the trails it keeps, which it does as its app opens and when the phone comes back in reach;
 * - offers a hike.
 *
 * So a change made with the watch out of reach arrives once the two are near each other while this
 * process runs. Only the offer of a hike and the ask for a trail's map start it, so with the phone app
 * closed for good, the watch goes by the old switches until then: too little to wake the phone for. A
 * watch app from before a switch ignores it.
 */
@Singleton
class WatchSettingsLink @Inject constructor(
    private val link: WearableMessageLink,
    userSettingsRepository: UserSettingsRepository,
    @ApplicationScope private val applicationScope: CoroutineScope
) {
    private val started = AtomicBoolean(false)
    private val sending = Mutex()
    private val settings: Flow<WatchPhoneSettings> = userSettingsRepository.userSettings
        .catch { error -> if (error !is IOException) throw error }
        .map { WatchPhoneSettings(it.autoPauseEnabled, it.junctionWarningsEnabled) }
        .distinctUntilChanged()

    fun start() {
        if (!started.compareAndSet(false, true)) return
        applicationScope.launch {
            settings.collect { tell { true } }
        }
        applicationScope.launch {
            link.messages
                .filter(::isAnswered)
                .collect { message -> tell { watch -> watch == message.sourceNodeId } }
        }
    }

    private fun isAnswered(message: WearableMessage): Boolean = when (message.path) {
        WatchLinkPaths.RECORDING_REQUEST -> WatchLinkCodec.isRecordingRequest(message.payload)
        WatchLinkPaths.TRAIL_RECEIVED, WatchLinkPaths.TRAIL_CHECK, WatchLinkPaths.WALK_OFFER -> true
        else -> false
    }

    /** Sends the switches as they are now, one send after another, so the last a watch hears is the newest. */
    private suspend fun tell(isMeant: (String) -> Boolean) = sending.withLock {
        val payload = WatchLinkCodec.encodeSettings(settings.firstOrNull() ?: return@withLock)
        link.nearbyPeers(WatchLinkPaths.WATCH_CAPABILITY).filter(isMeant).forEach { watch ->
            link.send(watch, WatchLinkPaths.SETTINGS, payload)
        }
    }
}
