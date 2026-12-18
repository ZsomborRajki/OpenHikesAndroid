package app.openhikes.core.common

import app.openhikes.core.model.AppReviewMoment
import app.openhikes.core.model.AppReviewPolicy
import app.openhikes.core.model.HikeWalk

/**
 * The seam over the store's own rating prompt, so feature code and the walk engine ask for it
 * without knowing which store answers, and every test runs against a fake.
 *
 * In the phone app the answer is Google Play's in-app review, bound only in `:app`. It is asked
 * for at the moments [AppReviewPolicy] allows, by the owner's decision the same as iOS: after a
 * recording is named at Stop and after a walk finishes its trail.
 *
 * Asking is fire and forget, and says nothing back. The store decides whether anything shows:
 * it keeps its own quota, which is the only pacing, and it never says whether the hiker rated.
 * An implementation asks nothing when no screen of the app is in front (a walk that reached its
 * end with the phone in a pocket), under a UI-test launch, without the store, or when the store
 * refuses, and it never throws. Callers never put a question of their own in front of it, and
 * never change what they do next on account of it.
 */
interface AppReviewPrompt {
    /** Asks the store for its rating prompt after [moment]. Safe to call from any thread. */
    fun ask(moment: AppReviewMoment)
}

/**
 * A walk the engine kept, whatever closed it: asks when it reached its trail's end on its own.
 * An *End and Save Hike* reports its walk again through [walkWasEndedAndSaved].
 */
fun AppReviewPrompt.walkWasKept(walk: HikeWalk) {
    if (AppReviewPolicy.finishedTrail(walk, AppReviewPolicy.WalkEnding.OTHER)) ask(AppReviewMoment.TRAIL_FINISHED)
}

/** A walk the hiker's *End and Save Hike* kept: asks when it covered its trail. */
fun AppReviewPrompt.walkWasEndedAndSaved(walk: HikeWalk) {
    if (AppReviewPolicy.finishedTrail(walk, AppReviewPolicy.WalkEnding.END_AND_SAVE)) {
        ask(AppReviewMoment.TRAIL_FINISHED)
    }
}

/** A recording saved from its name question: asks when the app's own Stop put the question up. */
fun AppReviewPrompt.recordingWasNamed(stop: AppReviewPolicy.StopSource) {
    if (AppReviewPolicy.namedRecordingAsks(stop)) ask(AppReviewMoment.RECORDING_NAMED)
}
