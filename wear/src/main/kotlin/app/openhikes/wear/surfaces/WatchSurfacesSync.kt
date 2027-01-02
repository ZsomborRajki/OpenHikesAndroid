package app.openhikes.wear.surfaces

import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.WatchPhoneRecordingDisplay
import app.openhikes.wear.link.PhoneRecordingRepository
import app.openhikes.wear.record.WatchDistanceUnitSource
import app.openhikes.wear.record.WatchRecorder
import app.openhikes.wear.record.WatchRecordingState
import app.openhikes.wear.tile.PhoneRecordingTileContent.Companion.needsHiker
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.reflect.KClass
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * The ongoing activity a watch face shows while the phone records: posted, updated, or withdrawn.
 */
interface OngoingRecordingSurface {
    fun show(active: WatchPhoneRecordingDisplay.Active, distanceUnit: DistanceUnit)

    fun hide()
}

/**
 * The notification that a hike of the watch's waits for the hiker to carry it on, save it, or discard
 * it: posted, reworded, or withdrawn.
 */
interface InterruptedHikeSurface {
    /**
     * [waiting] is an interrupted, unreadable, or unsaved hike ([needsHiker]). `false` when the hiker
     * does not let the app post it, so nothing was said.
     */
    suspend fun show(waiting: WatchRecordingState): Boolean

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
 * who has no tile, and the walk stays off the phone meanwhile. A new distance unit redraws the ongoing
 * activity and the tile.
 */
@Singleton
class WatchSurfacesSync(
    private val repository: PhoneRecordingRepository,
    private val watchRecording: StateFlow<WatchRecordingState>,
    private val ongoing: OngoingRecordingSurface,
    private val interrupted: InterruptedHikeSurface,
    private val units: WatchDistanceUnitSource,
    private val tileRefresher: TileRefresher,
    private val scope: CoroutineScope
) {
    @Inject
    constructor(
        repository: PhoneRecordingRepository,
        recorder: WatchRecorder,
        ongoing: OngoingRecordingSurface,
        interrupted: InterruptedHikeSurface,
        units: WatchDistanceUnitSource,
        tileRefresher: TileRefresher,
        @ApplicationScope scope: CoroutineScope
    ) : this(repository, recorder.state, ongoing, interrupted, units, tileRefresher, scope)

    private val started = AtomicBoolean(false)
    private val journalShown = CompletableDeferred<Unit>()
    private val retries = MutableStateFlow(0)

    /**
     * Returns once this process has read the journal, and the notification says whether a walk in it
     * waits on the hiker, or cannot say.
     */
    suspend fun awaitJournalShown() = journalShown.await()

    /**
     * Posts the notification of a hike that still waits, when the hiker did not allow it before:
     * they may just have allowed it, here or in the watch's settings. One already posted is left alone.
     */
    fun retryNotification() = retries.update { it + 1 }

    fun start() {
        if (!started.compareAndSet(false, true)) return
        scope.launch {
            combine(repository.state, watchRecording, units.unit.filterNotNull()) { phone, watch, unit ->
                val active = phone.display as? WatchPhoneRecordingDisplay.Active
                active?.takeUnless { watch is WatchRecordingState.Active }?.let { it to unit }
            }
                .distinctUntilChanged()
                .collect { shown -> if (shown == null) ongoing.hide() else ongoing.show(shown.first, shown.second) }
        }
        scope.launch {
            // The tile draws its own first frame, so only changes after that need a redraw. The
            // watch's walk redraws it when it starts, pauses, resumes, or ends, not on every fix,
            // when its own pause becomes the hiker's, when a paused one can be resumed from the tile
            // or no longer can, and when one waiting on the hiker (interrupted, unreadable, unsaved)
            // comes or goes.
            combine(repository.state, watchRecording) { phone, watch ->
                val walk = (watch as? WatchRecordingState.Active)?.let {
                    listOf(it.walkId, it.isPaused, it.isAutoPaused, it.resumesInApp)
                }
                val waiting = watch.takeIf { it.needsHiker }?.let { it::class }
                Triple(phone.display, phone.wait.refusal, walk to waiting)
            }
                .distinctUntilChanged()
                .drop(1)
                .collect { tileRefresher.requestUpdate() }
        }
        // The first unit is the one kept, which the tile waits for as it draws. Should a new one come
        // before that is read, the tile is redrawn above as this process learns of the hike it shows.
        scope.launch { units.unit.filterNotNull().drop(1).collect { tileRefresher.requestUpdate() } }
        scope.launch { keepNotification() }
    }

    /**
     * Until the journal is read, or while the disk leaves open whether its walk is settled, a
     * notification an earlier process left stays as it is. After that, only which kind of walk waits
     * rewords it, not a Continue that is refused. A walk settled while its notification is on the way
     * calls it off.
     *
     * A walk that the recording service may carry on by itself, should Android be starting it again, is
     * given a moment to, so that the wrist is not told of a hike that stopped and then goes on.
     */
    private suspend fun keepNotification() {
        // What the notification says now: the kind of walk that waits, or `null` when it is down.
        var said: KClass<out WatchRecordingState>? = NOT_SAID
        combine(watchRecording, retries) { _, _ -> }.collectLatest { _ ->
            val watch = watchRecording.value
            if (watch == WatchRecordingState.Loading) return@collectLatest
            if (watch is WatchRecordingState.Interrupted && watch.mayCarryOnByItself) {
                if (watch.isStarting) return@collectLatest
                delay(CARRY_ON_GRACE_MILLIS)
            }
            val waiting = watch.takeIf { it.needsHiker }?.let { it::class }
            val mayBeSettled = watch is WatchRecordingState.Unreadable && watch.mayBeSettled
            if (!mayBeSettled && waiting != said) {
                // Either call may be cut short by the next change, which then has to look again.
                said = NOT_SAID
                if (waiting == null) {
                    interrupted.hide()
                    said = null
                } else if (interrupted.show(watch)) {
                    said = waiting
                }
            }
            journalShown.complete(Unit)
        }
    }

    internal companion object {
        /**
         * Longer than the service takes to ask for the walk in a process Android started for it, and
         * shorter than [InterruptedHikeCheckReceiver] waits.
         */
        const val CARRY_ON_GRACE_MILLIS = 3_000L

        /** No walk that waits is of this kind, so the next look says what it finds. */
        private val NOT_SAID = WatchRecordingState.Loading::class
    }
}
