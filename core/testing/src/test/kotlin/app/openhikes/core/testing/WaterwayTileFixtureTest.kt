package app.openhikes.core.testing

import app.openhikes.core.common.pmtiles.PMTilesArchive
import app.openhikes.core.common.vectortile.MapboxVectorTile
import app.openhikes.core.common.vectortile.OpenHikesWaterTileComposer
import app.openhikes.core.testing.pmtiles.InMemoryPMTilesByteReader
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class WaterwayTileFixtureTest {
    @Test
    fun fixtureProvidesStreamCrossingPathRiverEnteringLakeAndSeasonalReachesOnlineAndOffline() {
        val tile = WaterwayTileFixture.TILE_ADDRESS
        val basemapArchive = PMTilesArchive.open(
            InMemoryPMTilesByteReader(WaterwayTileFixture.basemapPmtilesArchiveBytes(tile))
        )
        val extrasArchive = PMTilesArchive.open(
            InMemoryPMTilesByteReader(WaterwayTileFixture.extrasPmtilesArchiveBytes(tile))
        )

        val basemapBytes = checkNotNull(basemapArchive.tile(tile.z, tile.x, tile.y))
        val extrasBytes = checkNotNull(extrasArchive.tile(tile.z, tile.x, tile.y))

        val composed = OpenHikesWaterTileComposer.compose(
            tileZoom = tile.z,
            basemapBytes = basemapBytes,
            extrasBytes = extrasBytes
        )
        val decoded = MapboxVectorTile.decode(composed)
        val lines = decoded.layers.getValue(OpenHikesWaterTileComposer.OUTPUT_WATER_LINES).features

        assertThat(lines.any { it.string("kind") == "river" && !it.boolean("intermittent") }).isTrue()
        assertThat(lines.any { it.string("kind") == "stream" && it.boolean("intermittent") }).isTrue()
        assertThat(lines.any { it.string("kind") == "stream" && it.boolean("culvert") }).isTrue()
        assertThat(lines.any { it.string("kind") == "stream" && !it.boolean("intermittent") && !it.boolean("culvert") })
            .isTrue()
        assertThat(decoded.layers.getValue(OpenHikesWaterTileComposer.OUTPUT_WATER_AREAS).features).hasSize(1)
        assertThat(decoded.layers.getValue(OpenHikesWaterTileComposer.OUTPUT_INTERMITTENT_AREAS).features).hasSize(1)
    }
}
