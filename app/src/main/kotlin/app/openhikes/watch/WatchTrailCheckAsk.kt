package app.openhikes.watch

import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.isDurable
import app.openhikes.core.common.watch.WatchLinkCodec
import app.openhikes.core.common.watch.WatchLinkPaths
import app.openhikes.core.common.watch.WearableMessageLink
import app.openhikes.core.common.watch.sendToNearbyPeers
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.TrailVersion
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Asks nearby watches to check the trails they keep ([WatchLinkPaths.TRAIL_CHECK_REQUEST]) once one of
 * them may be out of date, so a trail corrected or deleted here does not wait for the watch app to be
 * opened. The watch then names its trails and [WatchTrailLink] answers, as at any other check: the ask
 * itself names no hike, and the phone still keeps no list of what it sent.
 *
 * It asks
 * - when a hike's name or line changed or a hike is gone ([HikeRepository.trailVersions]), whatever did
 *   it: the hiker, an undo, or Drive sync. Nothing is asked for a hike added, which no watch can have.
 *   Changes are waited out ([CHANGES_SETTLE_MILLIS]), so a sync that changes forty hikes is one ask;
 * - when the app first comes on screen in this process, for a change whose ask never went or whose
 *   check went unanswered. Not as the process starts: widgets, the watch, and Android start it many
 *   times a day with nothing changed, and an answer can read the trail graph of ten trails;
 * - when it comes on screen after an ask no watch took. A watch that comes back in reach checks by
 *   itself, but this process may not be running then.
 *
 * It asks nothing on a launch whose library could not be opened ([LibraryStorage]): the hikes its empty
 * stand-in lacks are not deleted, and the check would go unanswered.
 */
@Singleton
class WatchTrailCheckAsk @Inject constructor(
    private val link: WearableMessageLink,
    private val hikeRepository: HikeRepository,
    private val libraryStorage: LibraryStorage,
    @ApplicationScope private val applicationScope: CoroutineScope
) {
    private val started = AtomicBoolean(false)
    private val isOwed = AtomicBoolean(true)

    fun start() {
        if (!started.compareAndSet(false, true)) return
        applicationScope.launch {
            if (!libraryStorage.isDurable()) return@launch
            var known: Map<HikeId, TrailVersion> = emptyMap()
            // A later change cancels the wait, never an ask on its way, and is compared with the library as
            // last asked about: one taken back while the ask goes out is asked about too.
            hikeRepository.trailVersions.collectLatest { library ->
                if (known.any { (hikeId, version) -> library[hikeId] != version }) {
                    delay(CHANGES_SETTLE_MILLIS)
                    applicationScope.launch { ask() }
                }
                known = library
            }
        }
    }

    fun onAppForegrounded() {
        if (isOwed.getAndSet(false)) applicationScope.launch { ask() }
    }

    private suspend fun ask() {
        if (!libraryStorage.isDurable()) return
        val request = WatchLinkCodec.encodeTrailCheckRequest()
        val isTaken =
            link.sendToNearbyPeers(WatchLinkPaths.WATCH_CAPABILITY, WatchLinkPaths.TRAIL_CHECK_REQUEST, request)
        isOwed.set(!isTaken)
    }

    companion object {
        /** Long enough to span the hikes of one sync, short enough to run before Android freezes the app. */
        const val CHANGES_SETTLE_MILLIS = 5_000L
    }
}
