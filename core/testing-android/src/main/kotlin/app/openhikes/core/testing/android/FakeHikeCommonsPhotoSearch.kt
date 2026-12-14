package app.openhikes.core.testing.android

import app.openhikes.core.data.HikeCommonsPhotoSearch
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteCoordinate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred

/**
 * Scriptable [HikeCommonsPhotoSearch] recording each question a hike's screen asks. A question
 * stays out until the test answers it with [answer], and records whether it was withdrawn.
 */
class FakeHikeCommonsPhotoSearch(override var isAvailable: Boolean = true) : HikeCommonsPhotoSearch {
    /** One question asked about [route] of [hikeId]. */
    class Question(val hikeId: HikeId, val route: List<RouteCoordinate>, val keeps: () -> Boolean) {
        internal val answer = CompletableDeferred<Boolean>()

        var isWithdrawn: Boolean = false
            internal set

        val isOut: Boolean
            get() = !answer.isCompleted && !isWithdrawn
    }

    val questions = mutableListOf<Question>()

    /** Answers the latest question still out: `true` for an answer, `false` for none (offline). */
    fun answer(answered: Boolean = true) {
        questions.last { it.isOut }.answer.complete(answered)
    }

    override suspend fun search(hikeId: HikeId, route: List<RouteCoordinate>, keeps: () -> Boolean): Boolean {
        val question = Question(hikeId, route, keeps)
        questions.add(question)
        return try {
            question.answer.await()
        } catch (cancelled: CancellationException) {
            question.isWithdrawn = true
            throw cancelled
        }
    }
}
