package app.openhikes.core.common

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.TileAddress
import app.openhikes.core.testing.PlaceLabelTileFixture
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class RecordingStartTownTest {
    // A car park on the edge of Bad Reichenhall, about a kilometer from the town's middle.
    private val trailhead = GeoCoordinate(latitude = 47.7150, longitude = 12.8650)

    @Test
    fun readsTheStartsTileAndTheThreeTowardItsNearestCorner() {
        val tiles = RecordingStartTown.tilesAround(trailhead)
        val own = TileAddress(11, 1097, 714)
        assertThat(tiles).hasSize(4)
        assertThat(tiles.first()).isEqualTo(own)
        assertThat(tiles.map { it.z }.toSet()).containsExactly(RecordingStartTown.TILE_ZOOM)
        assertThat(tiles.map { it.x }.toSet()).hasSize(2)
        assertThat(tiles.map { it.y }.toSet()).hasSize(2)
        assertThat(tiles.all { it.isValid }).isTrue()
    }

    @Test
    fun tilesWrapAtTheAntimeridianAndStopAtThePoles() {
        val fiji = RecordingStartTown.tilesAround(GeoCoordinate(latitude = -16.5, longitude = 179.99))
        assertThat(fiji.map { it.x }.toSet()).containsExactly(2047, 0)
        assertThat(fiji.all { it.isValid }).isTrue()

        val svalbard = RecordingStartTown.tilesAround(GeoCoordinate(latitude = 89.0, longitude = 15.0))
        assertThat(svalbard).hasSize(2)
        assertThat(svalbard.all { it.isValid }).isTrue()
    }

    @Test
    fun namesTheNearestCityTownOrVillageInTheHikersLanguage() {
        val own = TileAddress(11, 1097, 714)
        val tiles = mapOf(
            own to tile(
                own,
                place("Bad Reichenhall", "town", 47.7223, 12.8761),
                place("Kirchberg", "quarter", 47.7155, 12.8640, kind = "macrohood"),
                place("Stadtberg", "locality", 47.7140, 12.8660),
                place("Meßner", "isolated_dwelling", 47.7148, 12.8655),
                place("Hallthurm", "hamlet", 47.7152, 12.8645),
                place("Nonn", "village", 47.7365, 12.8652, names = mapOf("name:en" to "Nonn Village"))
            )
        )
        // A quarter, a named spot, a farm and a hamlet are all nearer, but none is the town.
        assertThat(RecordingStartTown.townName(tiles, trailhead, language = "de")).isEqualTo("Bad Reichenhall")
        val nearNonn = GeoCoordinate(latitude = 47.7360, longitude = 12.8650)
        assertThat(RecordingStartTown.townName(tiles, nearNonn, language = "en")).isEqualTo("Nonn Village")
        assertThat(RecordingStartTown.townName(tiles, nearNonn, language = "fr")).isEqualTo("Nonn")
    }

    @Test
    fun aTownInTheNeighboursTileStillCountsAcrossABorder() {
        // Großgmain lies in Austria, a step across the border from a start on the German side.
        val atTheBorder = GeoCoordinate(latitude = 47.7240, longitude = 12.9000)
        val (own, neighbour) = RecordingStartTown.tilesAround(atTheBorder)
        val tiles = mapOf(
            own to tile(own, place("Bad Reichenhall", "town", 47.7223, 12.8761)),
            neighbour to tile(neighbour, place("Großgmain", "village", 47.7252, 12.9076))
        )
        assertThat(RecordingStartTown.townName(tiles, atTheBorder, language = "en")).isEqualTo("Großgmain")
    }

    @Test
    fun farFromAnyTownOrAtSeaThereIsNoTown() {
        val own = TileAddress(11, 1097, 714)
        val far = mapOf(own to tile(own, place("Bad Reichenhall", "town", 47.7223, 12.8761)))
        // Some 15 km from the only town on the tiles.
        val deepInTheHills = GeoCoordinate(latitude = 47.60, longitude = 12.75)
        assertThat(RecordingStartTown.townName(far, deepInTheHills, language = "en")).isNull()

        // The sea has no tiles at all, or tiles with no places.
        assertThat(RecordingStartTown.townName(emptyMap(), trailhead, language = "en")).isNull()
        assertThat(RecordingStartTown.townName(mapOf(own to ByteArray(0)), trailhead, language = "en")).isNull()
    }

    @Test
    fun aTileThatCannotBeReadIsSkipped() {
        val (own, neighbour) = RecordingStartTown.tilesAround(trailhead)
        val tiles = mapOf(
            own to byteArrayOf(0x1a, 0x7f, 0x01),
            neighbour to tile(neighbour, place("Großgmain", "village", 47.7252, 12.9076))
        )
        assertThat(RecordingStartTown.townName(tiles, trailhead, language = "en")).isEqualTo("Großgmain")
    }

    @Test
    fun aTileTooLargeToBeTheMapsIsSkippedUnread() {
        val (own, neighbour) = RecordingStartTown.tilesAround(trailhead)
        // A readable tile that a name the size of a book pushes past the limit.
        val bloated = place(
            "Far",
            "village",
            47.75,
            12.90,
            names = mapOf("name:de" to "x".repeat(RecordingStartTown.MAX_TILE_BYTES))
        )
        val tiles = mapOf(
            own to tile(own, place("Bad Reichenhall", "town", 47.7223, 12.8761), bloated),
            neighbour to tile(neighbour, place("Großgmain", "village", 47.7252, 12.9076))
        )
        assertThat(tiles.getValue(own).size).isGreaterThan(RecordingStartTown.MAX_TILE_BYTES)
        assertThat(RecordingStartTown.townName(tiles, trailhead, language = "en")).isEqualTo("Großgmain")
    }

    @Test
    fun rightToLeftNamesComeBackAsTheMapWritesThem() {
        val jerusalem = GeoCoordinate(latitude = 31.7780, longitude = 35.2350)
        val own = RecordingStartTown.tilesAround(jerusalem).first()
        val tiles = mapOf(
            own to tile(
                own,
                place("ירושלים", "city", 31.7788, 35.2257, names = mapOf("name:ar" to "القدس"))
            )
        )
        assertThat(RecordingStartTown.townName(tiles, jerusalem, language = "ar")).isEqualTo("القدس")
        assertThat(RecordingStartTown.townName(tiles, jerusalem, language = "hu")).isEqualTo("ירושלים")
    }

    private fun place(
        name: String,
        detail: String,
        latitude: Double,
        longitude: Double,
        kind: String = "locality",
        names: Map<String, String> = emptyMap()
    ) = PlaceLabelTileFixture.Label(name, detail, latitude, longitude, kind, names)

    private fun tile(address: TileAddress, vararg labels: PlaceLabelTileFixture.Label): ByteArray =
        PlaceLabelTileFixture.tileBytes(address, *labels)
}
