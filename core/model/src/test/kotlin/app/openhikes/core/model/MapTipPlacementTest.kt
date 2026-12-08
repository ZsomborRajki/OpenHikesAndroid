package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class MapTipPlacementTest {
    @Test
    fun creationTipsPlaceBesideTheirOwnControlWhenWantedAndOffered() {
        assertThat(
            MapTipPlacement.resolve(
                dueMainTip = FirstRunTip.RECORD_HIKE,
                creationTipsAreWanted = true,
                isOnRoot = true,
                isRecordButtonOffered = true,
                areaSearchIsIdle = false
            )
        ).isEqualTo(MapTipPlacement.BesideRecordButton)

        assertThat(
            MapTipPlacement.resolve(
                dueMainTip = FirstRunTip.MAKE_TRAIL,
                creationTipsAreWanted = true,
                isOnRoot = true,
                isRecordButtonOffered = false,
                areaSearchIsIdle = false,
                areHomeChipsOverMap = true
            )
        ).isEqualTo(MapTipPlacement.UnderHomeChips(FirstRunTip.MAKE_TRAIL))
    }

    @Test
    fun communityTipPlacesUnderTheHomeChipsOnlyWhileItsChipIsOffered() {
        assertThat(chipTip(FirstRunTip.COMMUNITY_TAB, isCommunityChipOffered = true))
            .isEqualTo(MapTipPlacement.UnderHomeChips(FirstRunTip.COMMUNITY_TAB))
        assertThat(chipTip(FirstRunTip.COMMUNITY_TAB, isCommunityChipOffered = false)).isNull()
        // Unlike the trail tip, it is not a creation tip: hikers with a library still get it.
        assertThat(chipTip(FirstRunTip.COMMUNITY_TAB, isCommunityChipOffered = true, creationTipsAreWanted = false))
            .isEqualTo(MapTipPlacement.UnderHomeChips(FirstRunTip.COMMUNITY_TAB))
    }

    @Test
    fun chipTipsLeaveTheMapWhenTheChipsAreInTheSidePanelOrARouteIsOpen() {
        assertThat(chipTip(FirstRunTip.MAKE_TRAIL, areHomeChipsOverMap = false)).isNull()
        assertThat(chipTip(FirstRunTip.COMMUNITY_TAB, isCommunityChipOffered = true, areHomeChipsOverMap = false))
            .isNull()
        assertThat(chipTip(FirstRunTip.MAKE_TRAIL, isOnRoot = false)).isNull()
        assertThat(chipTip(FirstRunTip.COMMUNITY_TAB, isCommunityChipOffered = true, isOnRoot = false)).isNull()
    }

    @Test
    fun creationTipsHideWhenNotWantedOrOffRootOrRecordButtonHidden() {
        assertThat(
            MapTipPlacement.resolve(
                dueMainTip = FirstRunTip.RECORD_HIKE,
                creationTipsAreWanted = false,
                isOnRoot = true,
                isRecordButtonOffered = true,
                areaSearchIsIdle = true
            )
        ).isNull()

        assertThat(
            MapTipPlacement.resolve(
                dueMainTip = FirstRunTip.MAKE_TRAIL,
                creationTipsAreWanted = true,
                isOnRoot = false,
                isRecordButtonOffered = true,
                areaSearchIsIdle = true,
                areHomeChipsOverMap = true
            )
        ).isNull()
        assertThat(chipTip(FirstRunTip.MAKE_TRAIL, creationTipsAreWanted = false)).isNull()

        assertThat(
            MapTipPlacement.resolve(
                dueMainTip = FirstRunTip.RECORD_HIKE,
                creationTipsAreWanted = true,
                isOnRoot = true,
                isRecordButtonOffered = false,
                areaSearchIsIdle = false
            )
        ).isNull()
    }

    @Test
    fun searchThisAreaTipPlacesUnderPillOnlyWhenIdleAndOnRoot() {
        assertThat(
            MapTipPlacement.resolve(
                dueMainTip = FirstRunTip.SEARCH_THIS_AREA,
                creationTipsAreWanted = false,
                isOnRoot = true,
                isRecordButtonOffered = true,
                areaSearchIsIdle = true
            )
        ).isEqualTo(MapTipPlacement.UnderAreaSearch)

        assertThat(
            MapTipPlacement.resolve(
                dueMainTip = FirstRunTip.SEARCH_THIS_AREA,
                creationTipsAreWanted = false,
                isOnRoot = true,
                isRecordButtonOffered = true,
                areaSearchIsIdle = false
            )
        ).isNull()

        assertThat(
            MapTipPlacement.resolve(
                dueMainTip = FirstRunTip.SEARCH_THIS_AREA,
                creationTipsAreWanted = false,
                isOnRoot = false,
                isRecordButtonOffered = true,
                areaSearchIsIdle = true
            )
        ).isNull()
    }

    @Test
    fun mapTipsHideWhileSheetCoversMap() {
        assertThat(
            MapTipPlacement.resolve(
                dueMainTip = FirstRunTip.RECORD_HIKE,
                creationTipsAreWanted = true,
                isOnRoot = true,
                isRecordButtonOffered = true,
                areaSearchIsIdle = false,
                isSheetCoveringMap = true
            )
        ).isNull()

        assertThat(
            MapTipPlacement.resolve(
                dueMainTip = FirstRunTip.SEARCH_THIS_AREA,
                creationTipsAreWanted = false,
                isOnRoot = true,
                isRecordButtonOffered = true,
                areaSearchIsIdle = true,
                isSheetCoveringMap = true
            )
        ).isNull()
    }

    @Test
    fun creationTipsHideWhileTopSearchPillIsVisible() {
        assertThat(
            MapTipPlacement.resolve(
                dueMainTip = FirstRunTip.RECORD_HIKE,
                creationTipsAreWanted = true,
                isOnRoot = true,
                isRecordButtonOffered = true,
                areaSearchIsIdle = true,
                hasVisibleTopSearchPill = true
            )
        ).isNull()

        assertThat(
            MapTipPlacement.resolve(
                dueMainTip = FirstRunTip.MAKE_TRAIL,
                creationTipsAreWanted = true,
                isOnRoot = true,
                isRecordButtonOffered = true,
                areaSearchIsIdle = true,
                hasVisibleTopSearchPill = true,
                areHomeChipsOverMap = true
            )
        ).isNull()
        assertThat(
            chipTip(FirstRunTip.COMMUNITY_TAB, isCommunityChipOffered = true, hasVisibleTopSearchPill = true)
        ).isNull()

        assertThat(
            MapTipPlacement.resolve(
                dueMainTip = FirstRunTip.SEARCH_THIS_AREA,
                creationTipsAreWanted = false,
                isOnRoot = true,
                isRecordButtonOffered = true,
                areaSearchIsIdle = true,
                hasVisibleTopSearchPill = true
            )
        ).isEqualTo(MapTipPlacement.UnderAreaSearch)
    }

    @Test
    fun minReadableBubbleWidthScalesWithFontScale() {
        val normalWidth = MapTipPlacement.minReadableBubbleWidthDp(1.0f)
        val mediumWidth = MapTipPlacement.minReadableBubbleWidthDp(1.5f)
        val largeWidth = MapTipPlacement.minReadableBubbleWidthDp(2.0f)

        assertThat(normalWidth).isGreaterThan(180f)
        assertThat(mediumWidth).isGreaterThan(normalWidth)
        assertThat(largeWidth).isGreaterThan(mediumWidth)
        assertThat(MapTipPlacement.minReadableBubbleWidthDp(0.85f)).isEqualTo(normalWidth)
        assertThat(MapTipPlacement.minReadableBubbleWidthDp(2.5f)).isEqualTo(largeWidth)
    }

    @Test
    fun nonMapTipsNeverResolveToMapPlacement() {
        val nonMapTips = listOf(
            FirstRunTip.ADD_PLACE,
            FirstRunTip.PLACES_NEARBY,
            FirstRunTip.OFFLINE_MAPS,
            FirstRunTip.MAKER_MAP_STOPS,
            FirstRunTip.MAKER_ROUTE_CHOICE,
            null
        )
        for (tip in nonMapTips) {
            assertThat(
                MapTipPlacement.resolve(
                    dueMainTip = tip,
                    creationTipsAreWanted = true,
                    isOnRoot = true,
                    isRecordButtonOffered = true,
                    areaSearchIsIdle = true,
                    areHomeChipsOverMap = true,
                    isCommunityChipOffered = true
                )
            ).isNull()
        }
    }

    private fun chipTip(
        tip: FirstRunTip,
        creationTipsAreWanted: Boolean = true,
        isOnRoot: Boolean = true,
        hasVisibleTopSearchPill: Boolean = false,
        areHomeChipsOverMap: Boolean = true,
        isCommunityChipOffered: Boolean = false
    ): MapTipPlacement? = MapTipPlacement.resolve(
        dueMainTip = tip,
        creationTipsAreWanted = creationTipsAreWanted,
        isOnRoot = isOnRoot,
        isRecordButtonOffered = true,
        areaSearchIsIdle = false,
        hasVisibleTopSearchPill = hasVisibleTopSearchPill,
        areHomeChipsOverMap = areHomeChipsOverMap,
        isCommunityChipOffered = isCommunityChipOffered
    )
}
