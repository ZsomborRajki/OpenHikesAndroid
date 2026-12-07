package app.openhikes.core.data

import app.openhikes.core.model.FirstRunTip
import app.openhikes.core.model.FirstRunTipsState
import kotlinx.coroutines.flow.StateFlow

/**
 * Coordinates first-run onboarding tip queues, existing-hiker creation-tip retirement, and
 * device-local persistence across the adaptive map shell and feature screens.
 */
interface FirstRunTipsRepository {
    /**
     * Current reactive snapshot of enabled status, retired tips, and creation-tip audience state.
     */
    val state: StateFlow<FirstRunTipsState>

    /**
     * Reports whether the hiker's saved library currently holds at least one finished hike
     * (excluding in-progress recording drafts).
     */
    fun onLibraryObserved(holdsAHike: Boolean)

    /**
     * Retires [tip] (either [FirstRunTip.RECORD_HIKE] or [FirstRunTip.MAKE_TRAIL]) after a tap on
     * its map toolbar button, persisting `isNewHiker = true` when the library is known to be empty.
     */
    fun onCreationPillUsed(tip: FirstRunTip)

    /**
     * Permanently retires [tip] because the hiker performed the action it explains.
     */
    fun markUsed(tip: FirstRunTip)

    /**
     * Permanently retires [tip] because the hiker tapped its close button.
     */
    fun dismiss(tip: FirstRunTip)
}
