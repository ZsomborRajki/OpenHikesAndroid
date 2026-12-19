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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

/**
 * The ongoing activity a watch face shows while the phone records: posted, updated, or withdrawn.
 */
interface OngoingRecordingSurface {
    fun show(active: WatchPhoneRecordingDisplay.Active)

    fun hide()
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
 * walk interrupted when the app last died, once this process has read its journal.
 */
@Singleton
class WatchSurfacesSync(
    private val repository: PhoneRecordingRepository,
    private val watchRecording: StateFlow<WatchRecordingState>,
    private val ongoing: OngoingRecordingSurface,
    private val tileRefresher: TileRefresher,
    private val scope: CoroutineScope
) {
    @Inject
    constructor(
        repository: PhoneRecordingRepository,
        recorder: WatchRecorder,
        ongoing: OngoingRecordingSurface,
        tileRefresher: TileRefresher,
        @ApplicationScope scope: CoroutineScope
    ) : this(repository, recorder.state, ongoing, tileRefresher, scope)

    private val started = AtomicBoolean(false)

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
    }
}
