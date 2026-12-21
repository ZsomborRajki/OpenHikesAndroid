package app.openhikes.wear.surfaces

import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.model.WatchPhoneRecordingDisplay
import app.openhikes.wear.link.PhoneRecordingRepository
import app.openhikes.wear.record.WatchRecorder
import app.openhikes.wear.record.WatchRecordingState
import app.openhikes.wear.tile.PhoneRecordingTileContent.Companion.needsHiker
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch

/**
 * The ongoing activity a watch face shows while the phone records: posted, updated, or withdrawn.
 */
interface OngoingRecordingSurface {
    fun show(active: WatchPhoneRecordingDisplay.Active)

    fun hide()
}

/**
 * The notification that a hike of the watch's waits for the hiker to carry it on, save it, or discard
 * it: posted, reworded, or withdrawn.
 */
interface InterruptedHikeSurface {
    /** [waiting] is an interrupted, unreadable, or unsaved hike ([needsHiker]). */
    suspend fun show(waiting: WatchRecordingState)

    suspend fun hide()
}

/**
 * Asks the system to fetch the tile again.
 */
fun interface TileRefresher {
    fun requestUpdate()
}

/**
 * Keeps the watch's surfaces outside its app in step with [PhoneRecordingRepository] and
 * [WatchRecorder]: the phone's ongoing activity is up exactly while the phone's hike is active and
 * the watch records none of its own (whose ongoing activity, its recording service's, outranks the
 * phone's on the watch face), and the tile is redrawn whenever what it shows changes, including a
 * walk interrupted when the app last died, once this process has read its journal. Such a walk is
 * also in a notification, until the hiker has chosen what becomes of it: nothing else tells a hiker
 * who has no tile, and the walk stays off the phone meanwhile.
 */
@Singleton
class WatchSurfacesSync(
    private val repository: PhoneRecordingRepository,
    private val watchRecording: StateFlow<WatchRecordingState>,
    private val ongoing: OngoingRecordingSurface,
    private val interrupted: InterruptedHikeSurface,
    private val tileRefresher: TileRefresher,
    private val scope: CoroutineScope
) {
    @Inject
    constructor(
        repository: PhoneRecordingRepository,
        recorder: WatchRecorder,
        ongoing: OngoingRecordingSurface,
        interrupted: InterruptedHikeSurface,
        tileRefresher: TileRefresher,
        @ApplicationScope scope: CoroutineScope
    ) : this(repository, recorder.state, ongoing, interrupted, tileRefresher, scope)

    private val started = AtomicBoolean(false)
    private val journalShown = CompletableDeferred<Unit>()

    /**
     * Returns once this process has read the journal, and the notification says whether a walk in it
     * waits on the hiker.
     */
    suspend fun awaitJournalShown() = journalShown.await()

    fun start() {
        if (!started.compareAndSet(false, true)) return
        scope.launch {
            combine(repository.state, watchRecording) { phone, watch ->
                phone.display.takeUnless { watch is WatchRecordingState.Active }
            }
                .distinctUntilChanged()
                .collect { display ->
                    if (display is WatchPhoneRecordingDisplay.Active) ongoing.show(display) else ongoing.hide()
                }
        }
        scope.launch {
            // The tile draws its own first frame, so only changes after that need a redraw. The
            // watch's walk redraws it when it starts, pauses, resumes, or ends, not on every fix,
            // and when one waiting on the hiker (interrupted, unreadable, unsaved) comes or goes.
            combine(repository.state, watchRecording) { phone, watch ->
                val walk = (watch as? WatchRecordingState.Active)?.let { it.walkId to it.isPaused }
                val waiting = watch.takeIf { it.needsHiker }?.let { it::class }
                Triple(phone.display, phone.wait.refusal, walk to waiting)
            }
                .distinctUntilChanged()
                .drop(1)
                .collect { tileRefresher.requestUpdate() }
        }
        scope.launch {
            // Until the journal is read, a notification an earlier process left stays as it is. After
            // that, only which kind of walk waits rewords it, not a Continue that is refused.
            watchRecording
                .filter { it != WatchRecordingState.Loading }
                .distinctUntilChangedBy { watch -> watch.takeIf { it.needsHiker }?.let { it::class } }
                .collect { watch ->
                    if (watch.needsHiker) interrupted.show(watch) else interrupted.hide()
                    journalShown.complete(Unit)
                }
        }
    }
}
