package app.openhikes.core.model

/**
 * Decides where the main screen's due first-run tip should be drawn over the map, if anywhere.
 *
 * Keeps placement rules pure and deterministic so unit tests cover every combination without a
 * running map or DataStore.
 */
sealed interface MapTipPlacement {
    /**
     * Positioned beside the floating map action toolbar for [FirstRunTip.RECORD_HIKE] or
     * [FirstRunTip.MAKE_TRAIL].
     */
    data class ForToolbar(val tip: FirstRunTip) : MapTipPlacement

    /**
     * Positioned beneath the Community tab's *Search This Area* pill.
     */
    data object UnderAreaSearch : MapTipPlacement

    companion object {
        /**
         * Resolves the active map tip placement for the current shell state, or `null` when no tip
         * should be rendered over the map.
         */
        fun resolve(
            dueMainTip: FirstRunTip?,
            creationTipsAreWanted: Boolean,
            isOnRoot: Boolean,
            isRecordButtonOffered: Boolean,
            areaSearchIsIdle: Boolean,
            isSheetCoveringMap: Boolean = false
        ): MapTipPlacement? {
            if (isSheetCoveringMap) return null
            return when (dueMainTip) {
                FirstRunTip.RECORD_HIKE -> if (creationTipsAreWanted && isOnRoot && isRecordButtonOffered) {
                    ForToolbar(FirstRunTip.RECORD_HIKE)
                } else {
                    null
                }
                FirstRunTip.MAKE_TRAIL -> if (creationTipsAreWanted && isOnRoot) {
                    ForToolbar(FirstRunTip.MAKE_TRAIL)
                } else {
                    null
                }
                FirstRunTip.SEARCH_THIS_AREA -> if (areaSearchIsIdle && isOnRoot) {
                    UnderAreaSearch
                } else {
                    null
                }
                FirstRunTip.COMMUNITY_TAB,
                FirstRunTip.ADD_PLACE,
                FirstRunTip.PLACES_NEARBY,
                FirstRunTip.OFFLINE_MAPS,
                FirstRunTip.MAKER_MAP_STOPS,
                FirstRunTip.MAKER_ROUTE_CHOICE,
                null -> null
            }
        }
    }
}
