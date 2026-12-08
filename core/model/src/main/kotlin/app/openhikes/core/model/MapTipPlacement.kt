package app.openhikes.core.model

/**
 * Decides where the main screen's due first-run tip should be drawn over the map, if anywhere.
 *
 * Keeps placement rules pure and deterministic so unit tests cover every combination without a
 * running map or DataStore.
 */
sealed interface MapTipPlacement {
    /**
     * Positioned beside the primary Record button at the bottom trailing edge of the map for
     * [FirstRunTip.RECORD_HIKE].
     */
    data object BesideRecordButton : MapTipPlacement

    /**
     * Positioned beneath the home chip row floating over the top of the map, explaining the chip
     * that [tip] belongs to ([FirstRunTip.MAKE_TRAIL] or [FirstRunTip.COMMUNITY_TAB]).
     */
    data class UnderHomeChips(val tip: FirstRunTip) : MapTipPlacement

    /**
     * Positioned beneath the Community tab's *Search This Area* pill.
     */
    data object UnderAreaSearch : MapTipPlacement

    companion object {
        private const val BUBBLE_CHROME_WIDTH_DP = 129f
        private const val MIN_TEXT_WIDTH_AT_NORMAL_SCALE_DP = 80f
        private const val MIN_TEXT_WIDTH_AT_LARGE_SCALE_DP = 120f
        private const val MIN_FONT_SCALE = 1f
        private const val MAX_FONT_SCALE = 2f

        /**
         * Minimum horizontal space (in dp) needed to render a floating map tip bubble with readable
         * title and body copy alongside its leading badge, Close button, and directional pointer.
         */
        fun minReadableBubbleWidthDp(fontScale: Float = 1f): Float {
            val clampedScale = fontScale.coerceIn(MIN_FONT_SCALE, MAX_FONT_SCALE)
            val minTextWidthDp = MIN_TEXT_WIDTH_AT_NORMAL_SCALE_DP +
                (clampedScale - MIN_FONT_SCALE) *
                (MIN_TEXT_WIDTH_AT_LARGE_SCALE_DP - MIN_TEXT_WIDTH_AT_NORMAL_SCALE_DP)
            return BUBBLE_CHROME_WIDTH_DP + minTextWidthDp
        }

        /**
         * Resolves the active map tip placement for the current shell state, or `null` when no tip
         * should be rendered over the map.
         *
         * [areHomeChipsOverMap] is whether the home chip row floats over the map (compact
         * windows). On wide windows the chips, and their tips, live inside the side panel instead.
         */
        fun resolve(
            dueMainTip: FirstRunTip?,
            creationTipsAreWanted: Boolean,
            isOnRoot: Boolean,
            isRecordButtonOffered: Boolean,
            areaSearchIsIdle: Boolean,
            isSheetCoveringMap: Boolean = false,
            hasVisibleTopSearchPill: Boolean = false,
            areHomeChipsOverMap: Boolean = false,
            isCommunityChipOffered: Boolean = false
        ): MapTipPlacement? {
            if (isSheetCoveringMap) return null
            val canOfferCreationTip = creationTipsAreWanted && isOnRoot && !hasVisibleTopSearchPill
            val canOfferChipTip = areHomeChipsOverMap && isOnRoot && !hasVisibleTopSearchPill
            return when (dueMainTip) {
                FirstRunTip.RECORD_HIKE -> if (canOfferCreationTip && isRecordButtonOffered) {
                    BesideRecordButton
                } else {
                    null
                }
                FirstRunTip.MAKE_TRAIL,
                FirstRunTip.COMMUNITY_TAB ->
                    HomeChipTips
                        .dueTip(dueMainTip, creationTipsAreWanted, isCommunityChipOffered)
                        ?.takeIf { canOfferChipTip }
                        ?.let(::UnderHomeChips)
                FirstRunTip.SEARCH_THIS_AREA -> if (areaSearchIsIdle && isOnRoot) {
                    UnderAreaSearch
                } else {
                    null
                }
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
