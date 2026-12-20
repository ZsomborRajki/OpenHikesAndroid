package app.openhikes.core.map

import androidx.compose.ui.graphics.compositeOver
import app.openhikes.core.common.vectortile.OpenHikesProtectedAreaKind
import app.openhikes.core.model.OpenHikesVectorPaletteId
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class OpenHikesProtectedAreaStyleTest {
    @Test
    fun outlinesLieOverTheGroundReliefAndWaterAndUnderWhatIsBuiltAndWalked() {
        val slots = OpenHikesVectorLayerSlot.entries
        val edges = slots.indexOf(OpenHikesVectorLayerSlot.PROTECTED_AREAS)
        assertThat(edges).isGreaterThan(slots.indexOf(OpenHikesVectorLayerSlot.GROUND))
        assertThat(edges).isGreaterThan(slots.indexOf(OpenHikesVectorLayerSlot.RELIEF))
        assertThat(edges).isGreaterThan(slots.indexOf(OpenHikesVectorLayerSlot.WATER))
        assertThat(edges).isLessThan(slots.indexOf(OpenHikesVectorLayerSlot.BUILT))
        assertThat(edges).isLessThan(slots.indexOf(OpenHikesVectorLayerSlot.PATHS))
    }

    @Test
    fun areaNamesGiveWayToEveryOtherNameIconAndSign() {
        val slots = OpenHikesVectorLayerSlot.entries
        val names = slots.indexOf(OpenHikesVectorLayerSlot.AREA_NAMES)
        // MapLibre places the top layer's symbols first: every later slot wins its room.
        assertThat(names).isGreaterThan(slots.indexOf(OpenHikesVectorLayerSlot.PATHS))
        for (later in listOf(
            OpenHikesVectorLayerSlot.LINE_LABELS,
            OpenHikesVectorLayerSlot.HIKING_ROUTES,
            OpenHikesVectorLayerSlot.POI_ICONS,
            OpenHikesVectorLayerSlot.NAME_LABELS
        )) {
            assertThat(names).isLessThan(slots.indexOf(later))
        }
    }

    @Test
    fun everydayDetailsGiveWayToHikingRouteSigns() {
        val slots = OpenHikesVectorLayerSlot.entries
        val signs = slots.indexOf(OpenHikesVectorLayerSlot.HIKING_ROUTES)
        // A house number, building name, or restaurant icon at a sign's anchor never takes its place.
        assertThat(slots.indexOf(OpenHikesVectorLayerSlot.ADDRESSES)).isLessThan(signs)
        assertThat(slots.indexOf(OpenHikesVectorLayerSlot.DETAILS)).isLessThan(signs)
    }

    @Test
    fun theBandStaysInsideTheLineItLiesAlong() {
        // A positive offset insets a polygon's line by half the band, so the band's outer side runs
        // along the edge and the whole band lies inside the area.
        val bands = OpenHikesProtectedAreaStyle.BAND_WIDTHS
        assertThat(bands.first().first).isEqualTo(OpenHikesProtectedAreaStyle.BAND_FIRST_ZOOM)
        assertThat(bands.map { it.first }).isInStrictOrder()
        assertThat(bands.map { it.second }).isInOrder()
        // The archive cuts an area 8 pixels of a 256-pixel tile outside it: 16 dp of a 512 dp tile,
        // further out than the band reaches in, so the cut is never drawn inside a tile.
        assertThat(bands.maxOf { it.second }).isLessThan(16f)
        assertThat(OpenHikesProtectedAreaStyle.LINE_WIDTHS.maxOf { it.second }).isLessThan(16f)
        val aboriginalLands = OpenHikesProtectedAreaKind.ABORIGINAL_LANDS.key
        assertThat(OpenHikesProtectedAreaStyle.ABORIGINAL_LANDS).isEqualTo(aboriginalLands)
    }

    @Test
    fun everyPaletteDrawsTheEdgeAndItsNameLegiblyOverEveryGround() {
        for (id in OpenHikesVectorPaletteId.entries) {
            val palette = openHikesVectorPaletteFor(id)
            val grounds = listOf(
                palette.earth,
                palette.forest,
                palette.meadow,
                palette.scrub,
                palette.bareRock,
                palette.glacier,
                palette.farmland,
                palette.parks
            ).map { it.copy(alpha = GROUND_OPACITY).compositeOver(palette.earth) }
            for (edge in listOf(palette.protectedAreaEdge, palette.aboriginalLandsEdge)) {
                for (ground in grounds) {
                    assertThat(strokeContrast(edge, OpenHikesProtectedAreaStyle.LINE_OPACITY, ground))
                        .isAtLeast(COUNTRY_OUTLINE_MIN_CONTRAST)
                }
            }
            for (ink in listOf(palette.labelProtectedArea, palette.labelAboriginalLands)) {
                assertThat(strokeContrast(ink, 1f, palette.labelHalo.copy(alpha = 1f))).isAtLeast(TEXT_CONTRAST)
            }
            // Not the country border's purple, nor told from aboriginal lands by nothing.
            assertThat(palette.protectedAreaEdge).isNotEqualTo(palette.boundaries)
            assertThat(palette.protectedAreaEdge).isNotEqualTo(palette.aboriginalLandsEdge)
        }
    }

    private companion object {
        /** The landcover's opacity over the earth. */
        const val GROUND_OPACITY = 0.85f

        /** WCAG 2's contrast for text. */
        const val TEXT_CONTRAST = 4.5
    }
}
