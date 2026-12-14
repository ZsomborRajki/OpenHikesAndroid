package app.openhikes.feature.hikes

import app.openhikes.core.data.HikeCommonsPhotoSearch
import app.openhikes.core.model.HikeCommonsPhotos
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteCoordinate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * The question a hike's screen asks Wikimedia Commons about a hike with no photos (see
 * [HikeCommonsPhotos]): once per opening and per line.
 *
 * Owned by the hike's [HikeDetailViewModel], which lives as long as the hike's screen is on the
 * back stack, so a rotation, a fold, or a screen pushed over it does not ask again, and a question
 * that went unanswered is not asked again until the hike is opened again. Leaving the screen
 * cancels [scope], which withdraws the question: otherwise the hiker's line would go on to
 * Wikimedia for a screen nobody has open. What landed by then stays.
 *
 * A question is about the line it was asked along. An edit withdraws it, and the new line is
 * asked about instead if the hike is still owed the question. The hiker's switch turned off
 * withdraws it too, and nothing found after that is kept; the hike is not written down as
 * answered, so turning the switch back on asks at once if this opening never asked, and otherwise
 * at the next.
 */
internal class HikeCommonsPhotoQuestion(
    private val hikeId: HikeId,
    private val search: HikeCommonsPhotoSearch,
    private val scope: CoroutineScope
) {
    /** What the screen shows: the hike's line, whether it is owed the question, and the switch. */
    data class Request(
        val lineRevision: String,
        val route: List<RouteCoordinate>,
        val isOwed: Boolean,
        val isEnabled: Boolean
    ) {
        /** Whether [other] calls for anything different; the line itself is named by its revision. */
        fun isSameAs(other: Request): Boolean =
            lineRevision == other.lineRevision && isOwed == other.isOwed && isEnabled == other.isEnabled
    }

    private val searchingState = MutableStateFlow(false)

    /** Whether a question is out, which the photo section shows beside its heading. */
    val isSearching: StateFlow<Boolean> = searchingState.asStateFlow()

    private var question: Job? = null
    private var questionRevision: String? = null

    /** Which line this opening last asked about, answered or not. */
    private var askedRevision: String? = null

    /** Counts the questions, so one withdrawn does not end the spinner of the one after it. */
    @Volatile
    private var questions = 0

    @Volatile
    private var isEnabled = false

    /** Called on the main thread with each new [Request] the screen sees. */
    fun onRequest(request: Request) {
        isEnabled = request.isEnabled
        if (!request.isEnabled) {
            withdraw()
            return
        }
        if (questionRevision != null && questionRevision != request.lineRevision) withdraw()
        // Owed turning false because the first photo landed must not withdraw the question.
        val asks = request.isOwed && askedRevision != request.lineRevision && search.isAvailable
        if (asks) ask(request)
    }

    private fun ask(request: Request) {
        askedRevision = request.lineRevision
        questionRevision = request.lineRevision
        val number = ++questions
        searchingState.value = true
        // Started once held, so a search that ends before its first suspension clears its own job.
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                search.search(hikeId, request.route) { isEnabled && questions == number }
            } finally {
                if (questions == number) {
                    question = null
                    questionRevision = null
                    searchingState.value = false
                }
            }
        }
        question = job
        job.start()
    }

    private fun withdraw() {
        val withdrawn = question ?: return
        questions += 1
        question = null
        questionRevision = null
        searchingState.value = false
        withdrawn.cancel()
    }
}
