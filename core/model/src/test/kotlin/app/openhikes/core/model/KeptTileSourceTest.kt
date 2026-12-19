package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class KeptTileSourceTest {
    @Test
    fun onlyMapsWhoseTermsAllowOfflineKeepingKeepTiles() {
        val keeping = MapStyleCatalog.all.filter { it.keepsBrowsedTiles }.map { it.id }

        assertThat(keeping).containsExactly(
            MapStyleId.OPENHIKES,
            MapStyleId.OPENHIKES_DARK,
            MapStyleId.OPENHIKES_TERRAIN,
            MapStyleId.OPENHIKES_TERRAIN_DARK
        )
        assertThat(MapStyleCatalog.openStreetMapRaster.keepsBrowsedTiles).isFalse()
        assertThat(MapStyleCatalog.openFreeMap.keepsBrowsedTiles).isFalse()
    }

    @Test
    fun theOpenHikesMapKeepsTheTrailReadingZoomsItsServerServesAndNoDeeper() {
        assertThat(KeptTileSource.OPENHIKES_BASEMAP.keeps(14)).isTrue()
        assertThat(KeptTileSource.OPENHIKES_BASEMAP.keeps(15)).isTrue()
        assertThat(KeptTileSource.OPENHIKES_EXTRAS.keeps(15)).isTrue()
        assertThat(KeptTileSource.OPENHIKES_BASEMAP.keeps(16)).isFalse()
        assertThat(KeptTileSource.OPENHIKES_EXTRAS.keeps(16)).isFalse()
    }

    @Test
    fun theTileContainingAPlaceIsTheSlippyMapTile() {
        val zermatt = GeoCoordinate(latitude = 46.02, longitude = 7.75)

        assertThat(KeptTileKey.containing(KeptTileSource.OPENHIKES_BASEMAP, 15, zermatt))
            .isEqualTo(KeptTileKey(KeptTileSource.OPENHIKES_BASEMAP, z = 15, x = 17_089, y = 11_654))
        assertThat(KeptTileKey.containing(KeptTileSource.OPENHIKES_BASEMAP, 0, zermatt))
            .isEqualTo(KeptTileKey(KeptTileSource.OPENHIKES_BASEMAP, z = 0, x = 0, y = 0))
    }

    @Test
    fun storageNamesRoundTrip() {
        KeptTileSource.entries.forEach { source ->
            assertThat(KeptTileSource.forStorageName(source.storageName)).isEqualTo(source)
        }
        assertThat(KeptTileSource.forStorageName("osm")).isNull()
    }
}
