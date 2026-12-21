package app.openhikes.core.map

import app.openhikes.core.model.OpenHikesVectorPaletteId
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class OpenHikesGroundPatternsTest {
    @Test
    fun groundPatternKindGroupsAreDistinctAndNonEmpty() {
        val groups = listOf(
            OpenHikesGroundPatternStyle.FOREST_KINDS,
            OpenHikesGroundPatternStyle.WETLAND_KINDS,
            OpenHikesGroundPatternStyle.GRASS_KINDS,
            OpenHikesGroundPatternStyle.SCRUB_KINDS,
            OpenHikesGroundPatternStyle.ROCK_KINDS,
            OpenHikesGroundPatternStyle.ORCHARD_KINDS
        )
        for (group in groups) {
            assertThat(group).isNotEmpty()
        }
        assertThat(groups.flatten()).containsNoDuplicates()
    }

    @Test
    fun everyPaletteProvidesTranslucentNaturalPatternInksForLightTerrainAndDarkModes() {
        for (id in OpenHikesVectorPaletteId.entries) {
            val palette = openHikesVectorPaletteFor(id)
            for (ink in listOf(
                palette.patternForest,
                palette.patternWetland,
                palette.patternScrub,
                palette.patternRock,
                palette.patternOrchard
            )) {
                assertThat(ink.alpha).isGreaterThan(0f)
                assertThat(ink).isNotEqualTo(palette.earth)
            }
        }
        val light = openHikesVectorPaletteFor(OpenHikesVectorPaletteId.CARTO_LIGHT)
        val dark = openHikesVectorPaletteFor(OpenHikesVectorPaletteId.DARK)
        assertThat(light.patternForest).isNotEqualTo(dark.patternForest)
        assertThat(light.patternWetland).isNotEqualTo(dark.patternWetland)
    }
}
