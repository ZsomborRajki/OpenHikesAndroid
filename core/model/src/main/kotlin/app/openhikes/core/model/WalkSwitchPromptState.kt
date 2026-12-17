package app.openhikes.core.model

/**
 * State machine for *End Hike and Record* confirmation and storage-refusal retry, pinning
 * [askedWalk] so delayed or stale answers never end a different walk.
 */
data class EndWalkForRecordingPromptState(
    val askedWalk: AskedWalkKey? = null,
    val trailTitle: String = "",
    val isAsking: Boolean = false,
    val isRefused: Boolean = false,
    val inFlightWalks: Set<AskedWalkKey> = emptySet()
) {
    val isShowingDialog: Boolean
        get() = askedWalk != null && (isAsking || isRefused)

    fun isStillAskedFor(currentWalk: AskedWalkKey?): Boolean = askedWalk != null && askedWalk == currentWalk

    fun openAsk(walk: AskedWalkKey, trailTitle: String): EndWalkForRecordingPromptState {
        if (walk in inFlightWalks) return this
        return copy(
            askedWalk = walk,
            trailTitle = trailTitle,
            isAsking = true,
            isRefused = false
        )
    }

    fun beginConfirm(
        currentWalk: AskedWalkKey?,
        expectedWalk: AskedWalkKey? = null
    ): Pair<EndWalkForRecordingPromptState, AskedWalkKey?> {
        val target = askedWalk
        return when {
            target == null -> this to null
            expectedWalk != null && target != expectedWalk -> this to null
            target != currentWalk -> dismissDialog() to null
            (!isAsking && !isRefused) || target in inFlightWalks -> this to null
            else -> copy(
                isAsking = false,
                isRefused = false,
                inFlightWalks = inFlightWalks + target
            ) to target
        }
    }

    fun showRefused(walk: AskedWalkKey, trailTitle: String): EndWalkForRecordingPromptState = copy(
        askedWalk = walk,
        trailTitle = trailTitle,
        isAsking = false,
        isRefused = true,
        inFlightWalks = inFlightWalks - walk
    )

    fun finishInFlight(walk: AskedWalkKey): EndWalkForRecordingPromptState = copy(
        askedWalk = if (askedWalk == walk) null else askedWalk,
        trailTitle = if (askedWalk == walk) "" else trailTitle,
        isAsking = if (askedWalk == walk) false else isAsking,
        isRefused = if (askedWalk == walk) false else isRefused,
        inFlightWalks = inFlightWalks - walk
    )

    fun syncActiveWalk(currentWalk: AskedWalkKey?): EndWalkForRecordingPromptState =
        if (askedWalk != null && askedWalk != currentWalk) {
            dismissDialog()
        } else {
            this
        }

    fun dismissDialog(): EndWalkForRecordingPromptState = copy(
        askedWalk = null,
        trailTitle = "",
        isAsking = false,
        isRefused = false
    )
}

/**
 * In-flight and storage-refusal retry state for *Record Instead* from an off-trail prompt,
 * keyed by [AskedWalkKey] so stale completions never touch another walk.
 */
data class OffTrailSwitchPromptState(
    val inFlightWalks: Set<AskedWalkKey> = emptySet(),
    val refusedWalk: AskedWalkKey? = null,
    val refusedTrailTitle: String = ""
) {
    fun beginInFlight(walk: AskedWalkKey): OffTrailSwitchPromptState {
        if (walk in inFlightWalks) return this
        val clearedRefusal = refusedWalk == walk
        return copy(
            inFlightWalks = inFlightWalks + walk,
            refusedWalk = if (clearedRefusal) null else refusedWalk,
            refusedTrailTitle = if (clearedRefusal) "" else refusedTrailTitle
        )
    }

    fun showRefused(walk: AskedWalkKey, trailTitle: String): OffTrailSwitchPromptState = copy(
        inFlightWalks = inFlightWalks - walk,
        refusedWalk = walk,
        refusedTrailTitle = trailTitle
    )

    fun clearFor(walk: AskedWalkKey): OffTrailSwitchPromptState {
        val clearedRefusal = refusedWalk == walk
        return copy(
            inFlightWalks = inFlightWalks - walk,
            refusedWalk = if (clearedRefusal) null else refusedWalk,
            refusedTrailTitle = if (clearedRefusal) "" else refusedTrailTitle
        )
    }

    fun syncActiveWalk(currentWalk: AskedWalkKey?): OffTrailSwitchPromptState =
        if (refusedWalk != null && refusedWalk != currentWalk) {
            copy(refusedWalk = null, refusedTrailTitle = "")
        } else {
            this
        }
}
