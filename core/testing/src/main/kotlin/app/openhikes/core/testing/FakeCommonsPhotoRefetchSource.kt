package app.openhikes.core.testing

import app.openhikes.core.model.CommonsCopy
import app.openhikes.core.model.CommonsPhotoRefetchSource
import app.openhikes.core.model.CommonsPictureAnswer
import app.openhikes.core.model.CommonsRefetchHold
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Deterministic [CommonsPhotoRefetchSource]: answers each copy from [answersByTitle] (or
 * [defaultAnswer]), records every copy asked about, and can hold its answer until [release].
 */
class FakeCommonsPhotoRefetchSource : CommonsPhotoRefetchSource {
    val answersByTitle: MutableMap<String, CommonsPictureAnswer> = mutableMapOf()
    var defaultAnswer: CommonsPictureAnswer = CommonsPictureAnswer.Unanswered(CommonsRefetchHold.UNANSWERED)
    val askedCopies: MutableList<CommonsCopy> = mutableListOf()
    private val askCountFlow = MutableStateFlow(0)

    /** How many copies were asked about, for a test to wait on before it lets a held answer go. */
    val askCount: StateFlow<Int> = askCountFlow.asStateFlow()
    private var held: CompletableDeferred<Unit>? = null

    /** Holds every answer from now on until [release]. */
    fun hold() {
        held = CompletableDeferred()
    }

    fun release() {
        held?.complete(Unit)
        held = null
    }

    override suspend fun picture(copy: CommonsCopy): CommonsPictureAnswer {
        askedCopies += copy
        askCountFlow.value += 1
        held?.await()
        return answersByTitle[copy.fileTitle] ?: defaultAnswer
    }
}
