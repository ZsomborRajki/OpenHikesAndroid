package app.openhikes.core.map

import app.openhikes.core.common.vectortile.OpenHikesLineLabelCategory
import app.openhikes.core.model.OpenHikesVectorPaletteId
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class OpenHikesLineLabelStyleTest {
    @Test
    fun namesEachCategoryInAtMostOneGroupOfEveryLook() {
        // MapLibre refuses the whole layer over one category matched twice in one `match`.
        val keys = OpenHikesLineLabelCategory.entries.map { it.key }
        for (group in listOf(
            OpenHikesLineLabelStyle.ROAD_INK,
            OpenHikesLineLabelStyle.WATERWAYS,
            OpenHikesLineLabelStyle.ROAD_INK + OpenHikesLineLabelStyle.WATERWAYS,
            OpenHikesLineLabelStyle.NUMBERS,
            OpenHikesLineLabelStyle.ITALIC,
            OpenHikesLineLabelStyle.BESIDE,
            listOf(OpenHikesLineLabelCategory.MAJOR_ROAD.key)
        )) {
            assertThat(group).containsNoDuplicates()
            assertThat(keys).containsAtLeastElementsIn(group)
        }
    }

    @Test
    fun linesAreNamedAfterThePathsAndBeforeEveryRouteSignIconAndPlaceName() {
        val slots = OpenHikesVectorLayerSlot.entries
        val lines = slots.indexOf(OpenHikesVectorLayerSlot.LINE_LABELS)
        // MapLibre places the top layer's symbols first: every later slot wins its room.
        assertThat(lines).isGreaterThan(slots.indexOf(OpenHikesVectorLayerSlot.PATHS))
        assertThat(lines).isGreaterThan(slots.indexOf(OpenHikesVectorLayerSlot.DETAILS))
        assertThat(lines).isLessThan(slots.indexOf(OpenHikesVectorLayerSlot.DETAIL_ICONS))
        assertThat(slots.indexOf(OpenHikesVectorLayerSlot.DETAIL_ICONS))
            .isLessThan(slots.indexOf(OpenHikesVectorLayerSlot.HIKING_ROUTES))
        assertThat(lines).isLessThan(slots.indexOf(OpenHikesVectorLayerSlot.HIKING_ROUTES))
        assertThat(lines).isLessThan(slots.indexOf(OpenHikesVectorLayerSlot.POI_ICONS))
        assertThat(lines).isLessThan(slots.indexOf(OpenHikesVectorLayerSlot.NAME_LABELS))
    }

    @Test
    fun everyArrowPointsRightAlongItsLineFromItsMiddle() {
        for (outline in OneWayArrowOutline.entries) {
            val tip = outline.points.maxBy { it.first }
            assertThat(tip.first).isEqualTo(outline.widthDp)
            assertThat(tip.second).isEqualTo(outline.heightDp / 2)
            assertThat(outline.points.all { (x, y) -> x in 0f..outline.widthDp && y in 0f..outline.heightDp }).isTrue()
        }
        // A walker's arrow is the larger and barbed, so it reads apart from a street's.
        assertThat(OpenHikesLineLabelStyle.WALKERS_ARROW.heightDp)
            .isGreaterThan(OpenHikesLineLabelStyle.TRAFFIC_ARROW.heightDp)
    }

    @Test
    fun everyPaletteTellsAWalkersArrowFromTrafficAndAPlateFromItsInk() {
        for (id in OpenHikesVectorPaletteId.entries) {
            val palette = openHikesVectorPaletteFor(id)
            assertThat(palette.onewayWalkers).isNotEqualTo(palette.onewayTraffic)
            assertThat(palette.roadNumberInk).isNotEqualTo(palette.roadNumberFill)
            assertThat(palette.labelRoad).isNotEqualTo(palette.labelHalo)
            assertThat(palette.labelPath).isNotEqualTo(palette.labelHalo)
        }
    }
}
