package app.openhikes.feature.community

import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.map.HikeLandings
import app.openhikes.core.map.MapFocusToken
import app.openhikes.core.model.CommonsTrailPhoto
import app.openhikes.core.model.CommunityImportOutcome
import app.openhikes.core.model.CommunityListing
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteCoordinate
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What a save writes to the library: a trail's line and photos as they stand once its photo search is over. */
internal class CommunityTrailToSave(
    val listing: CommunityListing,
    val route: List<RouteCoordinate>,
    val photos: List<CommonsTrailPhoto>
)

/** One save of a community trail, asked for at [focus]. */
internal class CommunityTrailSave(
    val title: String,
    val focus: MapFocusToken,
    private val result: Deferred<Result<CommunityImportOutcome>>
) {
    private val isSeen = AtomicBoolean(false)

    /** Waits for how the save ended. */
    suspend fun await(): Result<CommunityImportOutcome> = result.await()

    /**
     * The hiker has seen how the save ended, or is about to be told: it is said once. Answers
     * whether nobody had said so before.
     */
    fun markSeen(): Boolean = isSeen.compareAndSet(false, true)

    /** Waits until the save has ended, however it does, and so reads none of its photo files any more. */
    suspend fun join() = result.join()
}

/** A trail that could not be saved, said wherever the hiker is; [token] tells one failure from the next. */
data class CommunitySaveFailure(val token: Long, val title: String)

/**
 * Saves community trails into My Hikes, each to its end once the hiker has asked for it.
 *
 * It is the one owner of a save under way, for the life of the process: the preview that asked may
 * close, and the hiker may open the same trail's preview again, which then shows the save rather
 * than starting a second one. A save already finished is recognized by the library itself, which
 * answers with the hike it has.
 *
 * A save waits for the preview's photo search. Leaving the preview ends that search once it has
 * picked the photos, so the save goes on with those that had arrived; the hike is owed the others,
 * and offers to fetch them.
 *
 * How a save ended is this owner's to say until the hiker has seen it on the preview
 * ([CommunityTrailSave.markSeen]). If the preview closes first, or the hiker has gone on to
 * something else ([sayElsewhere]), the hike lands through [HikeLandings], and a failure waits in
 * [failures] for the app to say it.
 *
 * Nothing resumes a save the system ends the app in the middle of. The library writes a hike whole,
 * with the photos it is owed, or not at all, so what is left is the hike with photos to fetch or
 * no hike; never half of one.
 */
@Singleton
class CommunityTrailSaver @Inject constructor(
    private val hikeRepository: HikeRepository,
    private val landings: HikeLandings,
    @ApplicationScope private val applicationScope: CoroutineScope
) {
    private val savingFlow = MutableStateFlow<Set<String>>(emptySet())
    private val failuresFlow = MutableStateFlow<List<CommunitySaveFailure>>(emptyList())
    private val nextFailureToken = AtomicLong(0L)

    /** Failures nobody has read yet, oldest first; kept until [onFailureDismissed]. */
    val failures: StateFlow<List<CommunitySaveFailure>> = failuresFlow.asStateFlow()

    /** Whether the trail [listingId] is being saved, whichever preview asked for it. */
    internal fun isSaving(listingId: String): Flow<Boolean> = savingFlow.map { listingId in it }.distinctUntilChanged()

    /**
     * Saves the trail [listingId] once [photoSearch] is over, as [trail] then gives it, or answers
     * `null` if it is being saved already.
     */
    internal fun save(
        listingId: String,
        title: String,
        photoSearch: Job?,
        trail: () -> CommunityTrailToSave
    ): CommunityTrailSave? {
        val alreadySaving = savingFlow.getAndUpdate { saving -> saving + listingId }
        if (listingId in alreadySaving) return null
        val focus = landings.claim()
        val result = applicationScope.async {
            photoSearch?.join()
            write(trail())
        }
        result.invokeOnCompletion { savingFlow.update { saving -> saving - listingId } }
        return CommunityTrailSave(title, focus, result)
    }

    private suspend fun write(trail: CommunityTrailToSave): Result<CommunityImportOutcome> =
        runCatching { hikeRepository.importCommunityTrail(trail.listing, trail.route, trail.photos).getOrThrow() }
            .onFailure { error -> if (error is CancellationException) throw error }

    /** Whether the hiker is still where they asked for a hike at [focus]. */
    internal fun holds(focus: MapFocusToken): Boolean = landings.holds(focus)

    /**
     * The hiker has left the preview that asked for [save], or gone on to something else over it:
     * how it ends is said wherever they are, unless they had already seen it there.
     */
    internal fun sayElsewhere(save: CommunityTrailSave) {
        applicationScope.launch {
            val result = save.await()
            if (!save.markSeen()) return@launch
            result.fold(
                onSuccess = { saved -> land(saved.hikeId, save.focus) },
                onFailure = {
                    val failure = CommunitySaveFailure(nextFailureToken.incrementAndGet(), save.title)
                    failuresFlow.update { failures -> failures + failure }
                }
            )
        }
    }

    /** Hands over the saved hike [hikeId], asked for at [focus], to open or be said. */
    private suspend fun land(hikeId: HikeId, focus: MapFocusToken) {
        hikeRepository.hikes.first().firstOrNull { it.id == hikeId }?.let { landings.land(focus, it) }
    }

    fun onFailureDismissed(token: Long) {
        failuresFlow.update { failures -> failures.filterNot { it.token == token } }
    }
}
