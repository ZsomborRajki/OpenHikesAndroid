package app.openhikes.core.model

/**
 * Pure domain state machine deciding whether the two hike-creation tips ([FirstRunTip.RECORD_HIKE]
 * and [FirstRunTip.MAKE_TRAIL]) belong to this hiker.
 *
 * An existing hiker who already has a saved hike in their library is never told how to create one:
 * observing a finished hike retires both tips together so the main ordered queue immediately
 * advances to [FirstRunTip.COMMUNITY_TAB].
 *
 * The sole exception is a new hiker who taps Record or Make a Trail while their library is known
 * to be empty: saving that first hike is the tip working, not evidence of an existing hiker, so
 * [isNewHiker] is persisted once and keeps the sibling creation tip eligible until dismissed or
 * used. Recording drafts (`isRecording == true`) are never counted as finished hikes.
 */
data class CreationTipsAudience(
    val isNewHiker: Boolean = false,
    val library: LibraryStatus = LibraryStatus.NOT_LOADED
) {
    /**
     * Last observed status of the hiker's saved hike library.
     *
     * [NOT_LOADED] withholds creation tips unless [isNewHiker] is already persisted so an existing
     * hiker never sees a creation tip flash before Room emits the initial library snapshot.
     */
    enum class LibraryStatus {
        NOT_LOADED,
        EMPTY,
        HAS_HIKES
    }

    /**
     * Outcome of reporting whether the saved hike library currently holds any finished hike.
     */
    data class LibraryLoadOutcome(val audience: CreationTipsAudience, val retiresCreationTips: Boolean)

    /**
     * Outcome of tapping the Record or Make a Trail toolbar button.
     */
    data class CreationPillOutcome(val audience: CreationTipsAudience, val becameNewHiker: Boolean)

    /**
     * Whether the map shell is currently allowed to draw [FirstRunTip.RECORD_HIKE] or
     * [FirstRunTip.MAKE_TRAIL].
     */
    val wantsTips: Boolean
        get() = isNewHiker || library == LibraryStatus.EMPTY

    /**
     * Processes a library observation and reports whether the two hike-creation tips should be
     * permanently retired.
     */
    fun onLibraryLoaded(holdsAHike: Boolean): LibraryLoadOutcome {
        val reported = if (holdsAHike) LibraryStatus.HAS_HIKES else LibraryStatus.EMPTY
        if (library == reported) {
            return LibraryLoadOutcome(audience = this, retiresCreationTips = false)
        }
        val next = copy(library = reported)
        return LibraryLoadOutcome(
            audience = next,
            retiresCreationTips = holdsAHike && !isNewHiker
        )
    }

    /**
     * Records a tap on the Record or Make a Trail toolbar button and reports whether this tap just
     * established [isNewHiker] for persistence.
     */
    fun onCreationPillUsed(): CreationPillOutcome {
        if (library != LibraryStatus.EMPTY || isNewHiker) {
            return CreationPillOutcome(audience = this, becameNewHiker = false)
        }
        return CreationPillOutcome(
            audience = copy(isNewHiker = true),
            becameNewHiker = true
        )
    }

    companion object {
        val CreationTips: Set<FirstRunTip> = setOf(FirstRunTip.RECORD_HIKE, FirstRunTip.MAKE_TRAIL)

        /**
         * Returns `true` when [hikes] contains at least one finished hike (ignoring in-progress
         * recording drafts whose `isRecording` flag is `true`).
         */
        fun holdsAHike(hikes: List<HikeSummary>): Boolean = hikes.any { !it.isRecording }

        /**
         * Returns `true` when [hikes] contains at least one finished full [Hike] record.
         */
        fun holdsAFinishedHike(hikes: List<Hike>): Boolean = hikes.any { !it.isRecording }
    }
}
