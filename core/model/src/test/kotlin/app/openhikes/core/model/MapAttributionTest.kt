package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class MapAttributionTest {
    @Test
    fun openFreeMapIncludesOpenMapTilesOpenStreetMapAndWaymarkedWhenHikingRoutesShown() {
        val attribution = MapAttribution.forOpenFreeMap(showsHikingRoutes = true)

        assertThat(attribution.credits.map { it.compactTitle }).containsExactly(
            "OpenFreeMap",
            "OpenMapTiles",
            "OpenStreetMap",
            "Waymarked Trails"
        ).inOrder()
        assertThat(attribution.compactText)
            .isEqualTo("© OpenFreeMap, OpenMapTiles, OpenStreetMap, Waymarked Trails")
        assertThat(attribution.plainText).contains("Maps © OpenFreeMap")
        assertThat(attribution.plainText).contains("© OpenMapTiles")
        assertThat(attribution.plainText).contains("Data © OpenStreetMap contributors")
        assertThat(attribution.plainText).contains("Hiking routes © Waymarked Trails")
        assertThat(attribution.credits.first { it.compactTitle == "OpenMapTiles" }.url)
            .isEqualTo("https://www.openmaptiles.org/")
    }

    @Test
    fun openFreeMapOmitsWaymarkedWhenHikingRoutesHidden() {
        val attribution = MapAttribution.forOpenFreeMap(showsHikingRoutes = false)

        assertThat(attribution.credits.map { it.compactTitle }).containsExactly(
            "OpenFreeMap",
            "OpenMapTiles",
            "OpenStreetMap"
        ).inOrder()
        assertThat(attribution.compactText)
            .isEqualTo("© OpenFreeMap, OpenMapTiles, OpenStreetMap")
    }

    @Test
    fun openHikesIncludesOsmWorldCoverAndWaymarkedWhenHikingRoutesShown() {
        val attribution = MapAttribution.forOpenHikes(showsHikingRoutes = true)

        assertThat(attribution.credits.map { it.compactTitle }).containsExactly(
            "OpenStreetMap",
            "ESA WorldCover",
            "Waymarked Trails"
        ).inOrder()
        assertThat(attribution.compactText)
            .isEqualTo("© OpenStreetMap, ESA WorldCover, Waymarked Trails")
    }

    @Test
    fun rasterAndCommercialStylesCarryRequiredCreditsAndOptionalHikingRoutes() {
        assertThat(MapAttribution.forStyle(MapStyleId.OSM_RASTER, showsHikingRoutes = false).compactText)
            .isEqualTo("© OpenStreetMap")
        assertThat(MapAttribution.forStyle(MapStyleId.OSM_RASTER, showsHikingRoutes = true).compactText)
            .isEqualTo("© OpenStreetMap, Waymarked Trails")

        assertThat(
            MapAttribution.forStyle(MapStyleId.STADIA_OUTDOORS, showsHikingRoutes = false).credits.map {
                it.compactTitle
            }
        )
            .containsExactly("Stadia Maps", "OpenMapTiles", "OpenStreetMap")
            .inOrder()
        assertThat(
            MapAttribution.forStyle(MapStyleId.STAMEN_TERRAIN, showsHikingRoutes = false).credits.map {
                it.compactTitle
            }
        )
            .containsExactly("Stadia Maps", "Stamen Design", "OpenMapTiles", "OpenStreetMap")
            .inOrder()
        assertThat(
            MapAttribution.forStyle(MapStyleId.THUNDERFOREST_OUTDOORS, showsHikingRoutes = false).credits.map {
                it.compactTitle
            }
        ).containsExactly("Thunderforest", "OpenStreetMap").inOrder()
    }

    @Test
    fun openHikesTerrainAndDarkTerrainCreditCopernicusDem() {
        val lightTerrain = MapAttribution.forStyle(MapStyleId.OPENHIKES_TERRAIN, showsHikingRoutes = false)
        assertThat(lightTerrain.credits.map { it.compactTitle }).containsExactly(
            "OpenStreetMap",
            "ESA WorldCover",
            "Copernicus"
        ).inOrder()
        assertThat(lightTerrain.compactText).isEqualTo("© OpenStreetMap, ESA WorldCover, Copernicus")
        assertThat(lightTerrain.credits.last().title).isEqualTo(ElevationCredit.SOURCE_NAME)
        assertThat(lightTerrain.credits.last().url).isEqualTo(ElevationCredit.PRODUCT_PAGE_URL)

        val darkTerrain = MapAttribution.forStyle(MapStyleId.OPENHIKES_TERRAIN_DARK, showsHikingRoutes = true)
        assertThat(darkTerrain.compactText).isEqualTo("© OpenStreetMap, ESA WorldCover, Copernicus, Waymarked Trails")

        val darkPlain = MapAttribution.forStyle(MapStyleId.OPENHIKES_DARK, showsHikingRoutes = false)
        assertThat(darkPlain.compactText).isEqualTo("© OpenStreetMap, ESA WorldCover")
    }

    @Test
    fun mapModesAttributionMergesSelectedUsableCardsAndSampleRouteCreditsWithoutDuplicates() {
        val usable = MapStyleCatalog.usableStyles(MapProviderKeys.Empty)
        val attribution = MapAttribution.forMapModes(
            selected = MapStyleCatalog.openHikes,
            showsHikingRoutes = false,
            picturedStyles = usable
        )

        assertThat(attribution.credits.map { it.compactTitle }).containsExactly(
            "OpenStreetMap",
            "ESA WorldCover",
            "Copernicus",
            "OpenFreeMap",
            "OpenMapTiles",
            "Waymarked Trails"
        ).inOrder()
        assertThat(attribution.credits.map { it.url }).containsNoDuplicates()
    }

    @Test
    fun stadiaSatelliteCreditsTheImageryInStadiasWordsAheadOfTheStylesOwnCredits() {
        val attribution = MapAttribution.forStyle(MapStyleId.STADIA_SATELLITE, showsHikingRoutes = false)

        // The imagery credit Stadia's attribution page asks for, word for word.
        assertThat(attribution.credits.first().plainText)
            .isEqualTo("© CNES, Distribution Airbus DS, © Airbus DS, © PlanetObserver (Contains Copernicus Data)")
        assertThat(attribution.credits.first().printedText)
            .isEqualTo("© CNES, Distribution Airbus DS, © Airbus DS, © PlanetObserver (Contains Copernicus Data)")
        assertThat(attribution.credits.first().url).isEqualTo("https://stadiamaps.com/attribution/#satellite-imagery")
        assertThat(attribution.credits.map { it.plainText }).containsExactly(
            "© CNES, Distribution Airbus DS, © Airbus DS, © PlanetObserver (Contains Copernicus Data)",
            "© Stadia Maps",
            "© OpenMapTiles",
            "Data © OpenStreetMap contributors"
        ).inOrder()
        assertThat(attribution.compactText)
            .isEqualTo("© CNES, Airbus DS, PlanetObserver, Stadia Maps, OpenMapTiles, OpenStreetMap")
        assertThat(attribution.credits.map { it.url }).containsNoDuplicates()

        val withRoutes = MapAttribution.forStyle(MapStyleId.STADIA_SATELLITE, showsHikingRoutes = true)
        assertThat(withRoutes.credits.dropLast(1)).isEqualTo(attribution.credits)
        assertThat(withRoutes.credits.last().compactTitle).isEqualTo("Waymarked Trails")
    }

    @Test
    fun mapModesCreditsThePicturedSatelliteCardOnce() {
        val keys = MapProviderKeys(stadiaApiKey = "stadia")
        val attribution = MapAttribution.forMapModes(
            selected = MapStyleCatalog.stadiaSatellite,
            showsHikingRoutes = true,
            picturedStyles = MapStyleCatalog.usableStyles(keys)
        )

        assertThat(attribution.credits.map { it.compactTitle }).containsAtLeast(
            "CNES, Airbus DS, PlanetObserver",
            "Stadia Maps",
            "OpenMapTiles",
            "OpenStreetMap",
            "Waymarked Trails"
        ).inOrder()
        assertThat(attribution.credits.map { it.url }).containsNoDuplicates()
    }
}
