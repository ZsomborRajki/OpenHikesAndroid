package app.openhikes.core.map

import app.openhikes.core.common.vectortile.OpenHikesIconTurn
import app.openhikes.core.common.vectortile.OpenHikesLabelCategory
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class OpenHikesLabelStyleTest {
    @Test
    fun namesEachCategoryInAtMostOneGroupOfEveryLook() {
        // MapLibre refuses the whole name layer over one category matched twice.
        for (groups in listOf(
            OpenHikesLabelStyle.SIZE_GROUPS,
            OpenHikesLabelStyle.INK_GROUPS,
            OpenHikesLabelStyle.FACE_GROUPS,
            listOf(OpenHikesLabelStyle.LANDMARKS)
        )) {
            val named = groups.flatten()
            assertThat(named).containsNoDuplicates()
            assertThat(OpenHikesLabelCategory.entries.map { it.key }).containsAtLeastElementsIn(named)
        }
        assertThat(OpenHikesLabelStyle.DETAILS).containsNoDuplicates()
    }

    @Test
    fun writesEveryCategoryInSomeSizeAndInk() {
        val sized = OpenHikesLabelStyle.SIZE_GROUPS.flatten() + OpenHikesLabelStyle.LANDMARKS +
            OpenHikesLabelStyle.DETAILS
        val inked = OpenHikesLabelStyle.INK_GROUPS.flatten() + OpenHikesLabelStyle.PLACES +
            OpenHikesLabelStyle.MAJOR_PLACES
        for (category in OpenHikesLabelCategory.entries) {
            assertThat(sized).contains(category.key)
            assertThat(inked).contains(category.key)
        }
    }

    @Test
    fun anEarlyTrailSignTakesNoRoomFromAnyNameOrOtherSymbol() {
        // MapLibre places the top layer's symbols first: every later slot wins its room.
        val slots = OpenHikesVectorLayerSlot.entries
        val early = slots.indexOf(OpenHikesVectorLayerSlot.EARLY_ICONS)
        for (symbols in listOf(
            OpenHikesVectorLayerSlot.ADDRESSES,
            OpenHikesVectorLayerSlot.AREA_NAMES,
            OpenHikesVectorLayerSlot.DETAILS,
            OpenHikesVectorLayerSlot.DETAIL_ICONS,
            OpenHikesVectorLayerSlot.LINE_LABELS,
            OpenHikesVectorLayerSlot.HIKING_ROUTES,
            OpenHikesVectorLayerSlot.POI_ICONS,
            OpenHikesVectorLayerSlot.NAME_LABELS
        )) {
            assertThat(slots.indexOf(symbols)).isGreaterThan(early)
        }
        assertThat(early).isGreaterThan(slots.indexOf(OpenHikesVectorLayerSlot.PATHS))
    }

    @Test
    fun everyTurnOfPointIconsIsDrawnOnceTheEarlyOnesPlacedLast() {
        // A turn no slot draws would leave its icons in the tile and off the map.
        assertThat(OpenHikesVectorLayerSlot.entries.mapNotNull { it.icons })
            .containsExactly(OpenHikesIconTurn.EARLY, OpenHikesIconTurn.LOW, OpenHikesIconTurn.MAIN).inOrder()
        assertThat(OpenHikesVectorLayerSlot.EARLY_ICONS.icons).isEqualTo(OpenHikesIconTurn.EARLY)
    }
}
