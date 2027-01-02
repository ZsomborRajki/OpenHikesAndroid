package app.openhikes.feature.trailmaker

import app.openhikes.core.model.HikeId

/**
 * Where a drawing is on its way out of Trail Maker, one state at a time: nothing is both being saved
 * and already left. [TrailDraftExit] alone moves between them.
 *
 * What is only asked or said over the drawing is no state of its own, since two can be up together: a
 * save storage refused stays explained while Back says that the drawing could not be stored either.
 */
internal sealed interface TrailDraftExitState {
    /** Nothing is being saved or left, and the drawing is the hiker's. */
    data object Editing : TrailDraftExitState

    /** As [Editing], with a [way] out that did not happen, for Try Again to finish. */
    data class Refused(val way: TrailDraftWayOut) : TrailDraftExitState

    /** A save was asked for while paths were still out: the line is not final until they are in. */
    data object WaitingForPaths : TrailDraftExitState

    /** The hike is being written, and the stored drawing cleared after it. */
    data object Saving : TrailDraftExitState

    /** What a way out leaves behind is being written. */
    data object Leaving : TrailDraftExitState

    /** A stored drawing that cannot be read is being cleared, to draw a new trail in its place. */
    data object StartingFresh : TrailDraftExitState

    /** Done, and the screen still has to go: to the saved [hikeId], or back when there is none. */
    data class Left(val hikeId: HikeId? = null) : TrailDraftExitState

    val isSaving: Boolean
        get() = this is WaitingForPaths || this is Saving

    val isClosing: Boolean
        get() = this is Leaving || this is StartingFresh || this is Left

    /** Nothing is edited, and Back waits; see [TrailMakerUiState.holdsBack]. */
    val isBusy: Boolean
        get() = isSaving || isClosing
}

/** A way of leaving Trail Maker, kept after a refused write so Try Again can finish it. */
internal sealed interface TrailDraftWayOut {
    data object KeepForLater : TrailDraftWayOut

    data object Discard : TrailDraftWayOut

    /** The drawing is the hike [hikeId] already, and only its stored copy is left to clear. */
    data class FinishSave(val hikeId: HikeId) : TrailDraftWayOut
}
