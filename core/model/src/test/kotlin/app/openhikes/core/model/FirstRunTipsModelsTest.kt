package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class FirstRunTipsModelsTest {
    @Test
    fun eachTipKeepsPinnedStableStorageId() {
        assertThat(FirstRunTip.RECORD_HIKE.stableId).isEqualTo("record-hike")
        assertThat(FirstRunTip.MAKE_TRAIL.stableId).isEqualTo("make-trail")
        assertThat(FirstRunTip.COMMUNITY_TAB.stableId).isEqualTo("community-tab")
        assertThat(FirstRunTip.SEARCH_THIS_AREA.stableId).isEqualTo("search-this-area")
        assertThat(FirstRunTip.ADD_PLACE.stableId).isEqualTo("recording-add-place")
        assertThat(FirstRunTip.PLACES_NEARBY.stableId).isEqualTo("recording-places-nearby")
        assertThat(FirstRunTip.OFFLINE_MAPS.stableId).isEqualTo("map-modes-offline-maps")
        assertThat(FirstRunTip.MAKER_MAP_STOPS.stableId).isEqualTo("maker-map-stops")
        assertThat(FirstRunTip.MAKER_ROUTE_CHOICE.stableId).isEqualTo("maker-route-choice")
    }

    @Test
    fun allTipIdsAreDistinctAndRoundTripThroughLookup() {
        val ids = FirstRunTip.entries.map { it.stableId }
        assertThat(ids).hasSize(9)
        assertThat(ids.toSet()).hasSize(ids.size)
        for (tip in FirstRunTip.entries) {
            assertThat(FirstRunTip.fromStableId(tip.stableId)).isEqualTo(tip)
        }
        assertThat(FirstRunTip.fromStableId("unknown-tip-id")).isNull()
    }

    @Test
    fun queuesCoverExpectedOrderedTipsAndOfflineMapsIsStandalone() {
        assertThat(FirstRunTipQueue.MAIN.tips).containsExactly(
            FirstRunTip.RECORD_HIKE,
            FirstRunTip.MAKE_TRAIL,
            FirstRunTip.COMMUNITY_TAB,
            FirstRunTip.SEARCH_THIS_AREA
        ).inOrder()
        assertThat(FirstRunTipQueue.RECORDING.tips).containsExactly(
            FirstRunTip.ADD_PLACE,
            FirstRunTip.PLACES_NEARBY
        ).inOrder()
        assertThat(FirstRunTipQueue.MAKER.tips).containsExactly(
            FirstRunTip.MAKER_MAP_STOPS,
            FirstRunTip.MAKER_ROUTE_CHOICE
        ).inOrder()
        assertThat(FirstRunTip.OFFLINE_MAPS.queue).isNull()
    }

    @Test
    fun disabledStateOffersNoDueTips() {
        val state = FirstRunTipsState.Disabled
        assertThat(state.currentMainTip).isNull()
        assertThat(state.currentRecordingTip).isNull()
        assertThat(state.currentMakerTip).isNull()
        for (tip in FirstRunTip.entries) {
            assertThat(state.isDue(tip)).isFalse()
        }
    }

    @Test
    fun orderedQueuesAdvanceOneAtATimeAndSkipAlreadyRetiredLaterTips() {
        val initial = FirstRunTipsState(isEnabled = true)
        assertThat(initial.currentMainTip).isEqualTo(FirstRunTip.RECORD_HIKE)
        assertThat(initial.isDue(FirstRunTip.RECORD_HIKE)).isTrue()
        assertThat(initial.isDue(FirstRunTip.MAKE_TRAIL)).isFalse()
        assertThat(initial.isDue(FirstRunTip.OFFLINE_MAPS)).isTrue()

        val afterSkippingCommunityEarly = FirstRunTipsState(
            isEnabled = true,
            retiredTips = setOf(
                FirstRunTip.RECORD_HIKE,
                FirstRunTip.MAKE_TRAIL,
                FirstRunTip.COMMUNITY_TAB
            )
        )
        assertThat(afterSkippingCommunityEarly.currentMainTip).isEqualTo(FirstRunTip.SEARCH_THIS_AREA)
        assertThat(afterSkippingCommunityEarly.isDue(FirstRunTip.SEARCH_THIS_AREA)).isTrue()
        assertThat(afterSkippingCommunityEarly.isDue(FirstRunTip.COMMUNITY_TAB)).isFalse()

        val afterRetiringOffline = afterSkippingCommunityEarly.copy(
            retiredTips = afterSkippingCommunityEarly.retiredTips + FirstRunTip.OFFLINE_MAPS
        )
        assertThat(afterRetiringOffline.isDue(FirstRunTip.OFFLINE_MAPS)).isFalse()
    }

    @Test
    fun storageSnapshotIgnoresUnknownIds() {
        val snapshot = FirstRunTipsStorageSnapshot(
            retiredTipIds = setOf("record-hike", "removed-legacy-tip", "maker-map-stops"),
            isNewHiker = true
        )
        assertThat(snapshot.retiredTips).containsExactly(
            FirstRunTip.RECORD_HIKE,
            FirstRunTip.MAKER_MAP_STOPS
        )
    }
}
