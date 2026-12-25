package app.openhikes.core.map

import app.openhikes.core.model.TileAddress
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.maplibre.compose.sources.TileCoordinate

class ExtrasTileTest {
    @Test
    fun aTileDownToTheDeepestZoomOfTheExtrasIsItsOwn() {
        val shallow = TileCoordinate(zoomLevel = 3, x = 4, y = 2)
        val deepest = TileCoordinate(zoomLevel = 14, x = 8551, y = 5789)

        assertThat(shallow.extrasTile(extrasMaxZoom = 14)).isEqualTo(shallow)
        assertThat(deepest.extrasTile(extrasMaxZoom = 14)).isEqualTo(deepest)
    }

    @Test
    fun aDeeperTileTakesTheExtrasOfTheTileItLiesIn() {
        val holding = TileCoordinate(zoomLevel = 14, x = 8551, y = 5789)
        val children = listOf(0L to 0L, 1L to 0L, 0L to 1L, 1L to 1L).map { (dx, dy) ->
            TileCoordinate(zoomLevel = 15, x = 8551L * 2 + dx, y = 5789L * 2 + dy)
        }

        children.forEach { child -> assertThat(child.extrasTile(extrasMaxZoom = 14)).isEqualTo(holding) }
        assertThat(TileCoordinate(zoomLevel = 18, x = 8551L * 16 + 15, y = 5789L * 16).extrasTile(extrasMaxZoom = 14))
            .isEqualTo(holding)
    }

    @Test
    fun aTilesAddressIsTheSameSquare() {
        assertThat(TileCoordinate(zoomLevel = 14, x = 8551, y = 5789).toTileAddress())
            .isEqualTo(TileAddress(z = 14, x = 8551, y = 5789))
    }
}
