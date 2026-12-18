package app.openhikes.core.model

/**
 * What a store rating prompt is asked for after: something the hiker has just finished.
 *
 * By the owner's decision, the same two moments as iOS: a recording saved under the name its Stop
 * asked for, and a walk that finished the trail it followed.
 */
enum class AppReviewMoment {
    /** A recording saved from the name question that the app's own Stop put up. */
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
 * A recording asks only after its name question's Save, and only when that question came from
 * the app's own Stop; see [namedRecordingAsks]. A Stop the tile or the watch saves under the name
 * the app offers never reaches that question, and *Retry Save* is not one of the moments: the
 * hiker is past a failure, not a finish. A walk asks only when it finished its trail; see
 * [finishedTrail].
 */
object AppReviewPolicy {
    /** Where the Stop that put a recording's name question up came from. */
    enum class StopSource {
        /** The recording screen's own Stop, or the Stop on the map's activity controls. */
        APP,

        /**
         * A Stop from outside the app's screens that still ends in the question: the Quick
         * Settings tile and the launcher shortcuts that share its path, or an exported
         * `openhikes://` link such as an Assistant link or a widget's.
         */
        OUTSIDE
    }

    /**
     * Whether a recording saved from its name question asks for the prompt: only when the app's
     * own Stop put the question up. A Stop asked for from outside the app is the hiker reaching
     * for a shortcut, not finishing in the app, as a Siri or Control Center Stop is on iOS.
     */
    fun namedRecordingAsks(stop: StopSource): Boolean = stop == StopSource.APP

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
