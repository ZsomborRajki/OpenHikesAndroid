package app.openhikes.core.network

import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.PlaceSearchArea
import app.openhikes.core.model.PlaceSearchBox
import app.openhikes.core.model.PlaceSearchOutage
import app.openhikes.core.model.TrailPlaceOsm
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.model.TrailPointSearchResult
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test

class LaunchAwareTrailPointSourceTest {
    @Test
    fun theStandInAsksBothDeviceSourcesForTheKindsShownAndOffersEachElementOnceFromItsSquare() = runTest {
        val squares = RecordingSquares(
            kept = listOf(place(1L, 47.6205, TrailPlaceSymbol.SUMMIT, "Square summit"))
        )
        val overpass = RecordingOverpass(
            stored = listOf(
                place(1L, 47.6201, TrailPlaceSymbol.SUMMIT, "Cached summit"),
                place(2L, 47.6210, TrailPlaceSymbol.WATER, "Spring")
            )
        )
        val source = LaunchAwareTrailPointSource(squares, overpass, LaunchConfigHolder(LaunchConfig()))
        val shown = setOf(TrailPlaceSymbol.SUMMIT, TrailPlaceSymbol.WATER)

        val standIn = source.cachedPlaces(AREA, shown, limit = 5)

        assertThat(squares.asked).containsExactly(Ask(shown, 5))
        assertThat(overpass.asked).containsExactly(Ask(shown, 5))
        assertThat(standIn.map { it.name }).containsExactly("Square summit", "Spring").inOrder()
    }

    @Test
    fun theMergedStandInKeepsTheLimitNearestTheCenter() = runTest {
        val squares = RecordingSquares(kept = listOf(place(1L, 47.6230, TrailPlaceSymbol.SUMMIT, "Far")))
        val overpass = RecordingOverpass(
            stored = listOf(
                place(2L, 47.6201, TrailPlaceSymbol.SUMMIT, "Near"),
                place(3L, 47.6210, TrailPlaceSymbol.SUMMIT, "Middle")
            )
        )
        val source = LaunchAwareTrailPointSource(squares, overpass, LaunchConfigHolder(LaunchConfig()))

        val standIn = source.cachedPlaces(AREA, setOf(TrailPlaceSymbol.SUMMIT), limit = 2)

        assertThat(standIn.map { it.name }).containsExactly("Near", "Middle").inOrder()
    }

    @Test
    fun noKindsShownOrADormantUiTestReadsNothing() = runTest {
        val squares = RecordingSquares(kept = listOf(place(1L, 47.6205, TrailPlaceSymbol.SUMMIT, "Summit")))
        val overpass = RecordingOverpass(stored = emptyList())
        val awake = LaunchAwareTrailPointSource(squares, overpass, LaunchConfigHolder(LaunchConfig()))
        val dormant = LaunchAwareTrailPointSource(
            squares,
            overpass,
            LaunchConfigHolder(LaunchConfig(isUiTesting = true))
        )

        assertThat(awake.cachedPlaces(AREA, emptySet(), limit = 5)).isEmpty()
        assertThat(dormant.cachedPlaces(AREA, setOf(TrailPlaceSymbol.SUMMIT), limit = 5)).isEmpty()
        assertThat(squares.asked).isEmpty()
        assertThat(overpass.asked).isEmpty()
    }

    @Test
    fun aSearchDoneWithOverpassStillReadsTheSquaresAndIsRefusedWhereTheyDoNotReach() = runTest {
        val summit = place(1L, 47.6205, TrailPlaceSymbol.SUMMIT, "Summit")
        val squares = RecordingSquares(kept = emptyList())
        val overpass = RecordingOverpass(stored = emptyList())
        val source = LaunchAwareTrailPointSource(squares, overpass, LaunchConfigHolder(LaunchConfig()))
        val kinds = setOf(TrailPlaceSymbol.SUMMIT)

        squares.answer = PlaceSquaresAnswer.Places(listOf(summit), cachedIds = setOf(summit.id))
        val stored = TrailPointSearchResult.Places(listOf(summit), cachedIds = setOf(summit.id))
        assertThat(source.placesWithoutOverpass(AREA, kinds)).isEqualTo(stored)
        assertThat(source.places(AREA, kinds)).isEqualTo(stored)
        squares.answer = PlaceSquaresAnswer.Uncovered
        assertThat(source.placesWithoutOverpass(AREA, kinds))
            .isEqualTo(TrailPointSearchResult.Failed(PlaceSearchOutage.UNAVAILABLE))

        assertThat(overpass.queryCount).isEqualTo(0)
        source.places(AREA, kinds)
        assertThat(overpass.queryCount).isEqualTo(1)
    }

    private data class Ask(val symbols: Set<TrailPlaceSymbol>, val limit: Int)

    private class RecordingSquares(private val kept: List<TrailPoint>) : PlaceSquareDataSource {
        val asked = ArrayList<Ask>()
        var answer: PlaceSquaresAnswer = PlaceSquaresAnswer.Uncovered

        override suspend fun placesInBoxes(
            boxes: List<PlaceSearchBox>,
            symbols: Set<TrailPlaceSymbol>
        ): PlaceSquaresAnswer = answer

        override suspend fun cachedPlacesNear(
            area: PlaceSearchArea,
            symbols: Set<TrailPlaceSymbol>,
            limit: Int
        ): List<TrailPoint> {
            asked.add(Ask(symbols, limit))
            return kept
        }
    }

    private class RecordingOverpass(private val stored: List<TrailPoint>) : OverpassPlaceDataSource {
        val asked = ArrayList<Ask>()
        var queryCount = 0
            private set

        override suspend fun queryPlaces(
            boxes: List<PlaceSearchBox>,
            symbols: Set<TrailPlaceSymbol>
        ): TrailPointSearchResult {
            queryCount += 1
            return TrailPointSearchResult.Places(emptyList())
        }

        override suspend fun readCachedPlaces(
            area: PlaceSearchArea,
            symbols: Set<TrailPlaceSymbol>,
            limit: Int
        ): List<TrailPoint> {
            asked.add(Ask(symbols, limit))
            return stored
        }
    }

    private companion object {
        val AREA = PlaceSearchArea(center = GeoCoordinate(47.62, 12.5), radiusMeters = 4_000.0)

        fun place(id: Long, latitude: Double, symbol: TrailPlaceSymbol, name: String): TrailPoint = TrailPoint(
            id = "osm-node-$id",
            hikeId = HikeId("unassigned"),
            coordinate = GeoCoordinate(latitude = latitude, longitude = 12.5),
            name = name,
            symbol = symbol.rawValue,
            osm = TrailPlaceOsm(elementType = "node", elementId = id)
        )
    }
}
