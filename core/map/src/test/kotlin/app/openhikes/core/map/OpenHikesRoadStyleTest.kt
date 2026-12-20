package app.openhikes.core.map

import app.openhikes.core.model.OpenHikesVectorPaletteId
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class OpenHikesRoadStyleTest {
    @Test
    fun roadHierarchyWidensWithZoomAndMotorwaysStayWiderThanMinorStreets() {
        val zooms = listOf(10f, 12f, 14f, 16f, 18f)
        for (roadClass in OpenHikesRoadClass.entries) {
            var previous = 0f
            for (zoom in zooms) {
                val width = OpenHikesRoadStyle.widthAt(roadClass.widthStops, zoom)
                assertThat(width).isAtLeast(previous)
                previous = width
            }
            // Casing is wider than the fill at every surfaced zoom stop.
            for ((zoom, casingWidth) in OpenHikesRoadStyle.casingStops(roadClass)) {
                val fillWidth = OpenHikesRoadStyle.widthAt(roadClass.widthStops, zoom.toFloat())
                assertThat(casingWidth).isGreaterThan(fillWidth)
            }
        }

        for (zoom in listOf(14f, 16f, 18f)) {
            assertThat(OpenHikesRoadStyle.widthAt(OpenHikesRoadClass.MOTORWAY.widthStops, zoom))
                .isGreaterThan(OpenHikesRoadStyle.widthAt(OpenHikesRoadClass.PRIMARY.widthStops, zoom))
            assertThat(OpenHikesRoadStyle.widthAt(OpenHikesRoadClass.PRIMARY.widthStops, zoom))
                .isGreaterThan(OpenHikesRoadStyle.widthAt(OpenHikesRoadClass.SECONDARY.widthStops, zoom))
            assertThat(OpenHikesRoadStyle.widthAt(OpenHikesRoadClass.SECONDARY.widthStops, zoom))
                .isGreaterThan(OpenHikesRoadStyle.widthAt(OpenHikesRoadClass.MINOR.widthStops, zoom))
            assertThat(OpenHikesRoadStyle.widthAt(OpenHikesRoadClass.MINOR.widthStops, zoom))
                .isGreaterThan(OpenHikesRoadStyle.widthAt(OpenHikesRoadClass.SERVICE.widthStops, zoom))
        }
    }

    @Test
    fun roadClassZOrderDrawsHigherClassesOnTopOfLowerOnes() {
        val order = OpenHikesRoadClass.entries
        assertThat(order.indexOf(OpenHikesRoadClass.MOTORWAY))
            .isGreaterThan(order.indexOf(OpenHikesRoadClass.TRUNK))
        assertThat(order.indexOf(OpenHikesRoadClass.TRUNK))
            .isGreaterThan(order.indexOf(OpenHikesRoadClass.PRIMARY))
        assertThat(order.indexOf(OpenHikesRoadClass.PRIMARY))
            .isGreaterThan(order.indexOf(OpenHikesRoadClass.SECONDARY))
        assertThat(order.indexOf(OpenHikesRoadClass.SECONDARY))
            .isGreaterThan(order.indexOf(OpenHikesRoadClass.TERTIARY))
        assertThat(order.indexOf(OpenHikesRoadClass.TERTIARY))
            .isGreaterThan(order.indexOf(OpenHikesRoadClass.MINOR))
        assertThat(order.indexOf(OpenHikesRoadClass.MINOR))
            .isGreaterThan(order.indexOf(OpenHikesRoadClass.SERVICE))
    }

    @Test
    fun railwayAndPoiDetailGroupsNeverOverlapWithinASwitch() {
        val railDetails = OpenHikesRoadStyle.RAILWAY_MAIN_DETAILS +
            OpenHikesRoadStyle.RAILWAY_LIGHT_DETAILS +
            listOf(
                OpenHikesRoadStyle.RAILWAY_TRAM_DETAIL,
                OpenHikesRoadStyle.RAILWAY_SUBWAY_DETAIL,
                OpenHikesRoadStyle.RAILWAY_DISUSED_DETAIL,
                OpenHikesRoadStyle.RAILWAY_MINIATURE_DETAIL
            )
        assertThat(railDetails).containsNoDuplicates()
        assertThat(OpenHikesRoadStyle.RAILWAY_MAIN_DETAILS).contains("")
        assertThat(OpenHikesRoadStyle.RAILWAY_NOT_LIGHT_DETAILS).containsNoDuplicates()
        assertThat(OpenHikesRoadStyle.RAILWAY_NOT_LIGHT_DETAILS)
            .containsNoneIn(OpenHikesRoadStyle.RAILWAY_LIGHT_DETAILS)
        assertThat(OpenHikesRoadStyle.PEDESTRIAN_PATH_DETAILS).containsExactly("pedestrian", "pier")
        assertThat(OpenHikesPoiStyle.PRIMARY_KINDS).containsNoDuplicates()
        assertThat(OpenHikesPoiStyle.AMENITY_KINDS).containsNoDuplicates()
        assertThat(OpenHikesPoiStyle.PRIMARY_KINDS + OpenHikesPoiStyle.AMENITY_KINDS + OpenHikesPoiStyle.MICRO_KINDS)
            .containsNoDuplicates()
    }

    @Test
    fun lightTerrainAndDarkPalettesProvideDistinctRoadBuildingAndPoiColors() {
        for (id in OpenHikesVectorPaletteId.entries) {
            val palette = openHikesVectorPaletteFor(id)
            assertThat(palette.buildings).isNotEqualTo(palette.buildingOutline)
            assertThat(palette.motorway).isNotEqualTo(palette.motorwayCasing)
            assertThat(palette.primaryRoad).isNotEqualTo(palette.primaryCasing)
            assertThat(palette.roadSurface).isNotEqualTo(palette.roadCasing)
            assertThat(palette.railway).isNotEqualTo(palette.railwayDash)
            assertThat(palette.labelHouseNumber).isNotEqualTo(palette.labelHalo)
            assertThat(palette.labelBuilding).isNotEqualTo(palette.labelHalo)
            assertThat(palette.labelPark).isNotEqualTo(palette.labelHalo)
        }
        val light = openHikesVectorPaletteFor(OpenHikesVectorPaletteId.CARTO_LIGHT)
        val dark = openHikesVectorPaletteFor(OpenHikesVectorPaletteId.DARK)
        assertThat(light.earth).isNotEqualTo(dark.earth)
        assertThat(light.buildings).isNotEqualTo(dark.buildings)
        assertThat(light.buildingOutline).isNotEqualTo(dark.buildingOutline)
        assertThat(light.roadSurface).isNotEqualTo(dark.roadSurface)
        assertThat(light.labelHouseNumber).isNotEqualTo(dark.labelHouseNumber)
    }
}
