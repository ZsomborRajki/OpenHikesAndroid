package app.openhikes.watch

import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.watch.WatchLinkCodec
import app.openhikes.core.common.watch.WatchLinkPaths
import app.openhikes.core.common.watch.WearableMessageLink
import app.openhikes.core.data.UserSettingsRepository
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
 * Tells a nearby watch whether Auto-Pause is on, for the hikes it records alone: the watch has no
 * switch of its own ([WatchLinkPaths.SETTINGS]).
 *
 * It goes out when this process starts, when the hiker turns the switch, whenever the watch asks for a
 * reading, which it does as its app opens, and whenever it offers a hike. So a change made with the
 * watch out of reach arrives once the two are near each other and OpenHikes is opened on the phone, or
 * on the watch while this process runs. The one message that starts this process is the offer of a
 * hike, so with the phone app closed for good, the hike before that offer still followed the old
 * switch: too little to wake the phone for. A watch app from before this ignores it.
 */
@Singleton
class WatchSettingsLink @Inject constructor(
    private val link: WearableMessageLink,
    userSettingsRepository: UserSettingsRepository,
    @ApplicationScope private val applicationScope: CoroutineScope
) {
    private val started = AtomicBoolean(false)
    private val sending = Mutex()
    private val autoPauseEnabled: Flow<Boolean> = userSettingsRepository.userSettings
        .catch { error -> if (error !is IOException) throw error }
        .map { it.autoPauseEnabled }
        .distinctUntilChanged()

    fun start() {
        if (!started.compareAndSet(false, true)) return
        applicationScope.launch {
            autoPauseEnabled.collect { tell { true } }
        }
        applicationScope.launch {
            link.messages
                .filter { message ->
                    message.path == WatchLinkPaths.WALK_OFFER ||
                        (
                            message.path == WatchLinkPaths.RECORDING_REQUEST &&
                                WatchLinkCodec.isRecordingRequest(message.payload)
                            )
                }
                .collect { message -> tell { watch -> watch == message.sourceNodeId } }
        }
    }

    /** Sends the switch as it is now, one send after another, so the last a watch hears is the newest. */
    private suspend fun tell(isMeant: (String) -> Boolean) = sending.withLock {
        val isOn = autoPauseEnabled.firstOrNull() ?: return@withLock
        link.nearbyPeers(WatchLinkPaths.WATCH_CAPABILITY).filter(isMeant).forEach { watch ->
            link.send(watch, WatchLinkPaths.SETTINGS, WatchLinkCodec.encodeAutoPauseSetting(isOn))
        }
    }
}
