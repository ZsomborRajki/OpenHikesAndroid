package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class MapTipPlacementTest {
    @Test
    fun creationTipsPlaceBesideToolbarWhenWantedAndOffered() {
        assertThat(
            MapTipPlacement.resolve(
                dueMainTip = FirstRunTip.RECORD_HIKE,
                creationTipsAreWanted = true,
                isOnRoot = true,
                isRecordButtonOffered = true,
                areaSearchIsIdle = false
            )
        ).isEqualTo(MapTipPlacement.ForToolbar(FirstRunTip.RECORD_HIKE))

        assertThat(
            MapTipPlacement.resolve(
                dueMainTip = FirstRunTip.MAKE_TRAIL,
                creationTipsAreWanted = true,
                isOnRoot = true,
                isRecordButtonOffered = false,
                areaSearchIsIdle = false
            )
        ).isEqualTo(MapTipPlacement.ForToolbar(FirstRunTip.MAKE_TRAIL))

        assertThat(MapTipPlacement.ForToolbar(FirstRunTip.RECORD_HIKE))
            .isNotEqualTo(MapTipPlacement.ForToolbar(FirstRunTip.MAKE_TRAIL))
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
                areaSearchIsIdle = true
            )
        ).isNull()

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
                hasVisibleTopSearchPill = true
            )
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
            FirstRunTip.COMMUNITY_TAB,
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
                    areaSearchIsIdle = true
                )
            ).isNull()
        }
    }
}
