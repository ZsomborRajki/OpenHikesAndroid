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

    /**
     * Whether the tip is shown at the top of the home sheet instead of over the map: always in the
     * side panel, whose chips sit inside it, and on compact windows while the fully expanded sheet
     * covers the map, since that sheet stops directly beneath the floating chips.
     *
     * [MapTipPlacement.resolve] offers the tip over the map only when neither holds, so a due tip
     * never vanishes just because the sheet was raised, and is never shown twice.
     */
    fun showsInSheet(chipsDockInSidePanel: Boolean, isSheetCoveringMap: Boolean): Boolean =
        chipsDockInSidePanel || isSheetCoveringMap
}
