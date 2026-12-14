package app.openhikes.wear.surfaces

import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.model.WatchPhoneRecordingDisplay
import app.openhikes.wear.link.PhoneRecordingRepository
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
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
 * Keeps the watch's surfaces outside its app in step with [PhoneRecordingRepository]: the ongoing
 * activity is up exactly while the phone's hike is active, and the tile is redrawn whenever what it
 * shows changes.
 */
@Singleton
class WatchSurfacesSync @Inject constructor(
    private val repository: PhoneRecordingRepository,
    private val ongoing: OngoingRecordingSurface,
    private val tileRefresher: TileRefresher,
    @ApplicationScope private val scope: CoroutineScope
) {
    private val started = AtomicBoolean(false)

    fun start() {
        if (!started.compareAndSet(false, true)) return
        scope.launch {
            repository.state
                .map { it.display }
                .distinctUntilChanged()
                .collect { display ->
                    if (display is WatchPhoneRecordingDisplay.Active) ongoing.show(display) else ongoing.hide()
                }
        }
        scope.launch {
            // The tile draws its own first frame, so only changes after that need a redraw.
            repository.state
                .map { it.display to it.wait.refusal }
                .distinctUntilChanged()
                .drop(1)
                .collect { tileRefresher.requestUpdate() }
        }
    }
}
