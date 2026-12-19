package app.openhikes.core.model

/**
 * Which of the watch's kept walks its own recorder still holds back from the phone, as the watch
 * on iOS does (`WatchQueueHold`, OpenHikes #1572).
 *
 * ## A kept walk can still be the recorder's
 *
 * Stop keeps the walk for the phone before it lets the journal go, so a process killed between the
 * two (or a journal that would not go) leaves both, and the next start asks the kept walks whether
 * the journal's walk already went. A round of sending that delivered the walk meanwhile, and let it
 * go, makes the journal look like a walk interrupted; carried on, it would reach the phone again
 * longer under the same id. So nothing is sent while the start reads the journal or cannot read it,
 * and never the walk the recorder holds: from the moment its journal names it, through the hiker's
 * answer and a walk carried on, until the recorder's own walk of it is kept or thrown away.
 *
 * ## Everything, until the journal is read
 *
 * A round can start as the app starts (the phone in reach, or asking), and until the journal has
 * been read nothing says which walk it names. So every walk waits for that read, and a round that
 * had to leave a walk behind runs again once the hold lets go ([releases]): a phone that stayed in
 * reach sends no change that would start one.
 */
sealed interface WatchQueueHold {
    /** Whether a round must leave the walk [walkId] where it is, unsent. */
    fun holds(walkId: String): Boolean

    /** Every walk, while the journal the last process left is being read, or cannot be. */
    data object Everything : WatchQueueHold {
        override fun holds(walkId: String): Boolean = true
    }

    /** None: every kept walk may go. */
    data object None : WatchQueueHold {
        override fun holds(walkId: String): Boolean = false
    }

    /**
     * The one walk the recorder is recording, saving, or waiting on the hiker about, with every
     * version of it kept under an id derived from its own ([WatchWalk.derivedIdPrefix]): a Save
     * may write one, and none goes before the journal it came from does.
     */
    data class Walk(val walkId: String) : WatchQueueHold {
        override fun holds(walkId: String): Boolean = WatchWalk.isSameOrDerivedId(walkId, this.walkId)
    }

    /** Whether changing to [next] lets go of a walk this hold kept back: a round has to run again. */
    fun releases(next: WatchQueueHold): Boolean = when (this) {
        Everything -> next != Everything
        None -> false
        is Walk -> !next.holds(walkId)
    }
}
