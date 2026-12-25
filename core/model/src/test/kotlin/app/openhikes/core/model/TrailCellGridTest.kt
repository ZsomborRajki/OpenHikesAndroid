package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class TrailCellGridTest {
    @Test
    fun recordNameRoundTrip() {
        val cell = TrailCell(row = 550, column = 772)
        val name = TrailCellGrid.recordName(cell)
        assertThat(name).isEqualTo("trails1_550_772")
        assertThat(TrailCellGrid.cellNamed(name)).isEqualTo(cell)
        assertThat(TrailCellGrid.cellNamed("trails2_550_772")).isNull()
        assertThat(TrailCellGrid.cellNamed("trails1_999_772")).isNull()
    }

    @Test
    fun cellsReachingExpandsAcrossCellNeighborsAndWrapsAntimeridian() {
        val box = CuratedTrailBoundingBox(south = 47.65, west = 13.01, north = 47.68, east = 13.04)
        val center = TrailCell(row = 550, column = 772)
        val reaching = TrailCellGrid.cellsReaching(box)
        assertThat(reaching.size).isGreaterThan(1)
        assertThat(reaching).contains(center)

        val antimeridianBox = CuratedTrailBoundingBox(south = -17.0, west = 179.9, north = -16.9, east = 180.0)
        val wrapped = TrailCellGrid.cellsReaching(antimeridianBox)
        assertThat(wrapped.map { it.column }).contains(0)
        assertThat(wrapped.map { it.column }).contains(TrailCellGrid.COLUMN_COUNT - 1)
    }

    @Test
    fun manifestResolvesTrailsArchiveAndOfflineTrailsRole() {
        val manifest = VectorTileArchiveManifest(
            version = 1,
            revision = 3,
            basemaps = listOf(
                VectorTileArchiveManifest.BasemapArchive("basemap-20260401", schema = 4, maximumZoom = 14)
            ),
            trails = listOf(
                VectorTileArchiveManifest.SquareArchive("trails-20260401", generation = 1, zoom = 11)
            )
        )
        val source = manifest.sourceOn("https://tiles.openhikes.app/")
        assertThat(source?.trails?.squareTileUrl(TrailCell(row = 550, column = 772)))
            .isEqualTo("https://tiles.openhikes.app/trails-20260401/11/772/550.bin")

        assertThat(OfflineFileRole.fromWireNameOrNull("trails")).isEqualTo(OfflineFileRole.TRAILS)
        assertThat(OfflineFileRole.TRAILS.isOptional).isFalse()
        assertThat(OfflineFileRole.TRAILS.isDetail).isFalse()
        assertThat(OfflineFileRole.TRAILS.isElevation).isFalse()
    }
}
