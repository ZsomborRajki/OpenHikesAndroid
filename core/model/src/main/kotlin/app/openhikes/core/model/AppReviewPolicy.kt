package app.openhikes.core.model

/**
 * What a store rating prompt is asked for after: something the hiker has just finished.
 *
 * By the owner's decision, the same two moments as iOS: a recording saved under the name its Stop
 * asked for, and a walk that finished the trail it followed.
 */
enum class AppReviewMoment {
    /**
     * A recording the hiker saved from the app's name question, whatever put the question up: the
     * app's own Stop, the Quick Settings tile's prompt, or an exported link that asks to stop.
     */
    RECORDING_NAMED,

    /** A walk kept because it finished its trail; see [AppReviewPolicy.finishedTrail]. */
    TRAIL_FINISHED
}

/**
 * When the store's rating prompt may be asked for, ported from iOS `AppReviewPolicy`.
 *
 * Never from a button and never at launch: the prompt follows something the hiker has just
 * finished, and the store decides whether to show it at all. Its own quota is the only pacing, so
 * the app keeps no count of its own.
 *
 * A recording asks after the hiker's Save in the app's name question, whatever put that question
 * up, exactly as iOS asks after every Save in its name alert, the one its Live Activity's Stop
 * opens included. Something that only puts the question up, such as an exported `openhikes://`
 * link, asks nothing by itself: the hiker's Save does. A Stop that saves without the question
 * never asks, as Siri, Control Center and the watch never do on iOS: the Quick Settings tile's
 * direct stop, the launcher shortcuts that share its path, and the watch save under the name the
 * app offers. Nor does *Retry Save*: the hiker is past a failure, not a finish. A walk asks only
 * when it finished its trail; see [finishedTrail].
 */
object AppReviewPolicy {
    /** What closed a kept walk, as far as the prompt is concerned. */
    enum class WalkEnding {
        /** The hiker's *End and Save Hike*, from the hike's sheet or the map's controls. */
        END_AND_SAVE,

        /**
         * Anything else: the trail's end, abandonment, a redrawn route, or a recording taking
         * over from the walk (*End Hike and Record*, *Record Instead*).
         */
        OTHER
    }

    /**
     * Whether a kept walk finished the trail it followed: it reached the end on its own, or *End
     * and Save Hike* was tapped once it covered as much as a walk that reaches the end has to
     * ([TrailWalkPolicy.REACHED_END_FRACTION]). A walk a recording took over from is ended too, but
     * by [WalkEnding.OTHER], and is no finish however much it covered: the prompt would stand over
     * the recording's start while the hiker is setting off.
     */
    fun finishedTrail(reason: TrailWalkEndReason?, coveredFraction: Double, ending: WalkEnding): Boolean =
        when (reason) {
            TrailWalkEndReason.REACHED_END -> true
            TrailWalkEndReason.ENDED ->
                ending == WalkEnding.END_AND_SAVE && coveredFraction >= TrailWalkPolicy.REACHED_END_FRACTION
            TrailWalkEndReason.ABANDONED,
            TrailWalkEndReason.RECORDED,
            TrailWalkEndReason.ROUTE_CHANGED,
            null -> false
        }

    /** [finishedTrail] for a walk the store kept. */
    fun finishedTrail(walk: HikeWalk, ending: WalkEnding): Boolean =
        finishedTrail(walk.endReason, walk.coveredFraction, ending)
}
