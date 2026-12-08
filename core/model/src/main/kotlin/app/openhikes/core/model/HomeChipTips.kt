package app.openhikes.core.model

/**
 * Decides which of the home screen's shortcut chips, if any, the due main-screen tip explains:
 * [FirstRunTip.MAKE_TRAIL] for the *Make a trail* chip and [FirstRunTip.COMMUNITY_TAB] for the
 * *Community trails* chip.
 *
 * The chips sit over the map on compact windows and inside the side panel on wide ones, so the map
 * overlay and the panel both ask here and agree on the tip without sharing layout code.
 */
object HomeChipTips {
    /**
     * The tip to show beneath the chip row, or `null` when [dueMainTip] explains something else or
     * may not be offered: the trail tip only to hikers who still want creation tips, and the
     * community tip only when the community chip is on screen.
     */
    fun dueTip(
        dueMainTip: FirstRunTip?,
        creationTipsAreWanted: Boolean,
        isCommunityChipOffered: Boolean
    ): FirstRunTip? = when (dueMainTip) {
        FirstRunTip.MAKE_TRAIL -> dueMainTip.takeIf { creationTipsAreWanted }
        FirstRunTip.COMMUNITY_TAB -> dueMainTip.takeIf { isCommunityChipOffered }
        else -> null
    }
}
