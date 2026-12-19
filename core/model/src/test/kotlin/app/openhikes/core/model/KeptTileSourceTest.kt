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
            MapStyleId.OPENHIKES_TERRAIN_DARK,
            MapStyleId.STADIA_OUTDOORS,
            MapStyleId.STAMEN_TERRAIN,
            MapStyleId.THUNDERFOREST_OUTDOORS
        )
        assertThat(MapStyleCatalog.openStreetMapRaster.keepsBrowsedTiles).isFalse()
        assertThat(MapStyleCatalog.openFreeMap.keepsBrowsedTiles).isFalse()
    }

    @Test
    fun everyKeepingRasterStyleHasItsOwnSource() {
        val rasters = MapStyleCatalog.all.filter { it.kind == MapStyleKind.RASTER_TILES }

        rasters.forEach { style ->
            val source = KeptTileSource.forRasterStyle(style)
            if (style.keepsBrowsedTiles) {
                assertThat(source).isNotNull()
                assertThat(source!!.maximumKeptZoom).isEqualTo(style.maximumZoom)
            } else {
                assertThat(source).isNull()
            }
        }
    }

    @Test
    fun bothStadiaStylesShareOneQuota() {
        val usage = KeptTileUsage(
            bytesBySource = mapOf(
                KeptTileSource.STADIA_OUTDOORS to 30_000_000L,
                KeptTileSource.STAMEN_TERRAIN to 10_000_000L,
                KeptTileSource.THUNDERFOREST_OUTDOORS to 500_000_000L
            )
        )

        assertThat(KeptTileSource.STADIA_OUTDOORS.quota).isEqualTo(KeptTileQuota.STADIA)
        assertThat(KeptTileSource.STAMEN_TERRAIN.quota).isEqualTo(KeptTileQuota.STADIA)
        assertThat(usage.bytes(KeptTileQuota.STADIA)).isEqualTo(40_000_000L)
        assertThat(KeptTileSource.THUNDERFOREST_OUTDOORS.quota).isNull()
    }

    @Test
    fun everyStadiaByteTheAppCanStoreStaysWithinTheHundredMegabytesADeviceStadiaAllows() {
        val stadiaStyles = MapStyleCatalog.all.filter { style ->
            KeptTileSource.forRasterStyle(style)?.quota == KeptTileQuota.STADIA
        }
        val sampleTiles = stadiaStyles.size * TilePreviewFrame.TILES_PER_SIDE * TilePreviewFrame.TILES_PER_SIDE
        // A 256-pixel tile, however its PNG compresses, is at most its raw RGBA pixels and its chunks.
        val largestSampleTile = 256L * 256L * 4L + 4_096L
        val stored = KeptTileQuota.STADIA.byteLimit + MAP_CACHE_BYTE_LIMIT + sampleTiles * largestSampleTile

        assertThat(KeptTileQuota.STADIA.deviceByteLimit).isEqualTo(100_000_000L)
        assertThat(KeptTileQuota.STADIA.byteLimit).isEqualTo(45_000_000L)
        assertThat(stadiaStyles.map { it.id }).containsExactly(MapStyleId.STADIA_OUTDOORS, MapStyleId.STAMEN_TERRAIN)
        assertThat(stored).isAtMost(KeptTileQuota.STADIA.deviceByteLimit)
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
    fun onlyThunderforestTilesAreKeptJustUntilAFreshCopyComes() {
        assertThat(KeptTileSource.entries.filter { it.keptOnlyUntilFresh })
            .containsExactly(KeptTileSource.THUNDERFOREST_OUTDOORS)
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
