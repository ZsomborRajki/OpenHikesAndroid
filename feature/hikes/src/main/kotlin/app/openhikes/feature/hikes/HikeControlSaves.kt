package app.openhikes.feature.hikes

import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** A switch in the hike sheet whose change is saved before it takes effect. */
enum class HikeControl {
    FOLLOW_TRAIL,
    JUNCTION_WARNINGS,
    PLACE_PINS
}

/** How saving one change to a [HikeControl] ended. */
internal enum class HikeControlSaveOutcome {
    /** Stored, and applied to the walk or the map. */
    SAVED,

    /** Not stored; nothing was applied, and the hiker can try again. */
    FAILED,

    /** Not stored because the hike was deleted meanwhile: there is nothing left to retry. */
    HIKE_GONE
}

/**
 * Saves the hike sheet's switches (Follow This Trail, Junction Warnings and place Pins) one write
 * at a time per control, and keeps the ones that failed so the sheet can offer to try again.
 *
 * A switch shows only what is stored, so it never flips ahead of its write and a failed save
 * leaves the switch, the walk engine, the walk notification, the widget, the watch and the map
 * as they were. The newest request for a control wins: one still queued behind a newer tap is
 * dropped, and the reply to an older write neither raises nor clears the failure that the newer
 * one decides. A write that has started finishes, with the engine told, even when the screen
 * closes, so storage and the engine never disagree.
 */
internal class HikeControlSaves(
    private val scope: CoroutineScope,
    private val writers: Map<HikeControl, suspend (enabled: Boolean) -> HikeControlSaveOutcome>
) {
    private val locks = HikeControl.entries.associateWith { Mutex() }
    private val latestTokens = HikeControl.entries.associateWith { AtomicLong() }
    private val failedValues = MutableStateFlow<Map<HikeControl, Boolean>>(emptyMap())

    /** The controls whose latest change failed to save. */
    val failedControls: Flow<Set<HikeControl>> = failedValues.map { it.keys.toSet() }.distinctUntilChanged()

    fun save(control: HikeControl, enabled: Boolean) {
        val latestToken = latestTokens.getValue(control)
        val token = latestToken.incrementAndGet()
        failedValues.update { it - control }
        scope.launch {
            locks.getValue(control).withLock {
                if (latestToken.get() != token) return@withLock
                val outcome = withContext(NonCancellable) { writers.getValue(control)(enabled) }
                if (outcome == HikeControlSaveOutcome.FAILED && latestToken.get() == token) {
                    failedValues.update { it + (control to enabled) }
                }
            }
        }
    }

    /** Saves again every change that failed, each with the value the hiker asked for. */
    fun retryFailed() {
        for ((control, enabled) in failedValues.value) {
            save(control, enabled)
        }
    }

    fun dismissFailures() {
        failedValues.value = emptyMap()
    }
}
