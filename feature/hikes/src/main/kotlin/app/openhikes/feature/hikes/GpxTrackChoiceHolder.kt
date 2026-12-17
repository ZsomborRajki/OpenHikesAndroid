package app.openhikes.feature.hikes

import androidx.compose.runtime.Immutable
import app.openhikes.core.model.GpxTrackChoiceQuestion
import app.openhikes.core.model.GpxTrackChooser
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * A multi-track GPX file's question on screen, with the tracks ticked so far: all of them at first.
 */
@Immutable
data class GpxTrackChoiceState(val question: GpxTrackChoiceQuestion, val chosen: Set<Int>) {
    /** Places on the ticked tracks the import's cap would leave out. */
    val placesPastLimit: Int
        get() = question.placesPastLimit(chosen)

    /** Photo markers on the ticked tracks their own cap would leave out. */
    val photoMarkersPastLimit: Int
        get() = question.photoMarkersPastLimit(chosen)

    fun toggling(index: Int): GpxTrackChoiceState = when {
        question.tracks.none { it.index == index } -> this
        index in chosen -> copy(chosen = chosen - index)
        else -> copy(chosen = chosen + index)
    }
}

/**
 * Asks the hiker which tracks of a GPX file holding several become hikes, for a ViewModel that
 * imports through [app.openhikes.core.data.HikeRepository.importGpxUri].
 *
 * [choose] puts the question in [state] and suspends the import until [confirm] or [cancel]
 * answers it, so the import reads top to bottom rather than being split across callbacks. A second
 * file's question waits for the first's answer rather than replacing it, so a file nobody saw is
 * never answered for. Cancelling the import's coroutine takes the question down unanswered.
 */
class GpxTrackChoiceHolder : GpxTrackChooser {
    private val turn = Mutex()
    private val current = MutableStateFlow<GpxTrackChoiceState?>(null)

    @Volatile
    private var answer: CompletableDeferred<Set<Int>>? = null

    /** The question on screen, or `null` with none up. */
    val state: StateFlow<GpxTrackChoiceState?> = current.asStateFlow()

    override suspend fun choose(question: GpxTrackChoiceQuestion): Set<Int> = turn.withLock {
        val pending = CompletableDeferred<Set<Int>>()
        answer = pending
        current.value = GpxTrackChoiceState(question = question, chosen = question.allTrackIndices)
        try {
            pending.await()
        } finally {
            answer = null
            current.value = null
        }
    }

    fun toggle(index: Int) {
        current.update { it?.toggling(index) }
    }

    /** Import: what is ticked is the answer. */
    fun confirm() {
        val chosen = current.value?.chosen ?: return
        answer?.complete(chosen)
    }

    /** Cancel, or the sheet dismissed: none of them. */
    fun cancel() {
        answer?.complete(emptySet())
    }
}
