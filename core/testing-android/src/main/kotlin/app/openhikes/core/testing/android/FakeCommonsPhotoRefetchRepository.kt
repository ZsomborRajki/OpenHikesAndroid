package app.openhikes.core.testing.android

import app.openhikes.core.data.CommonsPhotoRefetchRepository
import app.openhikes.core.model.CommonsCopy
import app.openhikes.core.model.CommonsPhotoRefetchOutcome
import app.openhikes.core.model.CommonsRefetchHold
import app.openhikes.core.model.HikePhoto
import kotlinx.coroutines.CompletableDeferred

/**
 * Deterministic [CommonsPhotoRefetchRepository]: answers with the next of [nextOutcomes] (or
 * [defaultOutcome]), records every request, and can hold its answer until [release]. A photo that
 * is no Commons copy is answered [CommonsPhotoRefetchOutcome.NotACommonsCopy] and not recorded,
 * as the real repository never asks Commons about one. [onRestored] runs before a
 * [CommonsPhotoRefetchOutcome.Restored] answer, so a test can put the picture's bytes in place.
 */
class FakeCommonsPhotoRefetchRepository(private val onRestored: (HikePhoto) -> Unit = {}) :
    CommonsPhotoRefetchRepository {
    val nextOutcomes: ArrayDeque<CommonsPhotoRefetchOutcome> = ArrayDeque()
    var defaultOutcome: CommonsPhotoRefetchOutcome = CommonsPhotoRefetchOutcome.NotNow(CommonsRefetchHold.UNANSWERED)
    val requestedPhotoIds: MutableList<String> = mutableListOf()
    private var held: CompletableDeferred<Unit>? = null

    /** Holds every answer from now on until [release]. */
    fun hold() {
        held = CompletableDeferred()
    }

    fun release() {
        held?.complete(Unit)
        held = null
    }

    override suspend fun refetch(photo: HikePhoto): CommonsPhotoRefetchOutcome {
        if (CommonsCopy.of(photo) == null) return CommonsPhotoRefetchOutcome.NotACommonsCopy
        requestedPhotoIds += photo.id
        held?.await()
        val outcome = nextOutcomes.removeFirstOrNull() ?: defaultOutcome
        if (outcome == CommonsPhotoRefetchOutcome.Restored) onRestored(photo)
        return outcome
    }
}
