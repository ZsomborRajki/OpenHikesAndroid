package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import kotlin.random.Random
import org.junit.Test

class CachedPlaceStandInTest {
    @Test
    fun aSummitBeyondMoreCarParksThanTheLimitStandsInWhenOnlySummitsAreShown() {
        val (parking, summit) = denseValley()

        val standIn = CachedPlaceStandIn.merged(
            kept = parking + summit,
            stored = emptyList(),
            center = CENTER,
            symbols = setOf(TrailPlaceSymbol.SUMMIT),
            limit = TrailPointQuery.MAXIMUM_STORED_RESULTS
        )

        assertThat(standIn).containsExactly(summit)
    }

    @Test
    fun withEveryKindShownTheNearestCarParksFillTheLimitNearestFirst() {
        val (parking, summit) = denseValley()

        val standIn = CachedPlaceStandIn.merged(
            kept = listOf(summit) + parking,
            stored = emptyList(),
            center = CENTER,
            symbols = TrailPlaceSymbol.entries.toSet(),
            limit = TrailPointQuery.MAXIMUM_STORED_RESULTS
        )

        assertThat(standIn).hasSize(TrailPointQuery.MAXIMUM_STORED_RESULTS)
        assertThat(standIn).doesNotContain(summit)
        val distances = standIn.map { RouteGeometry.distanceMeters(CENTER, it.coordinate) }
        assertThat(distances).isInOrder()
        val farthestKept = distances.last()
        val dropped = parking - standIn.toSet()
        assertThat(dropped.minOf { RouteGeometry.distanceMeters(CENTER, it.coordinate) })
            .isAtLeast(farthestKept)
    }

    @Test
    fun anElementBothSourcesHoldIsOfferedOnceFromItsSquare() {
        val fromSquare = place(id = 7L, latitude = 47.621, symbol = TrailPlaceSymbol.VIEWPOINT, name = "Square")
        val fromStore = fromSquare.copy(name = "Store", coordinate = GeoCoordinate(47.6205, 12.97))
        val ownPin = TrailPoint(
            id = "own",
            hikeId = HikeId("h"),
            coordinate = GeoCoordinate(47.6202, 12.97),
            name = "Boathouse"
        )
        val storedOnly = place(id = 8L, latitude = 47.623, symbol = TrailPlaceSymbol.WATER, name = "Spring")

        val standIn = CachedPlaceStandIn.merged(
            kept = listOf(fromSquare),
            stored = listOf(fromStore, ownPin, storedOnly),
            center = CENTER,
            symbols = setOf(TrailPlaceSymbol.VIEWPOINT, TrailPlaceSymbol.WATER),
            limit = 10
        )

        assertThat(standIn.map { it.name }).containsExactly("Boathouse", "Square", "Spring").inOrder()
    }

    @Test
    fun placesDrawnAsNoKnownSymbolAreKeptWhateverIsShown() {
        val unknown = place(id = 9L, latitude = 47.621, symbol = null, name = "Unknown")
        val parking = place(id = 10L, latitude = 47.6201, symbol = TrailPlaceSymbol.PARKING, name = "Lot")

        val standIn = CachedPlaceStandIn.merged(
            kept = listOf(parking, unknown),
            stored = emptyList(),
            center = CENTER,
            symbols = setOf(TrailPlaceSymbol.SUMMIT),
            limit = 10
        )

        assertThat(standIn).containsExactly(unknown)
    }

    @Test
    fun nearestKeepsWhatAStableSortAndTakeKeepsInBoundedMemory() {
        val random = Random(seed = 192)
        repeat(20) { round ->
            // Whole hundred-meter steps so many places share a distance and ties are exercised.
            val places = List(300) { index ->
                place(
                    id = index + 1L,
                    latitude = CENTER.latitude + random.nextInt(0, 40) * 0.0009,
                    symbol = TrailPlaceSymbol.PARKING,
                    name = "P$index"
                )
            }
            val limit = round * 15
            val nearest = NearestTrailPoints(CENTER, limit)
            places.forEach(nearest::offer)

            val expected = places.sortedBy { RouteGeometry.distanceMeters(CENTER, it.coordinate) }.take(limit)
            assertThat(nearest.nearestFirst()).containsExactlyElementsIn(expected).inOrder()
        }
    }

    @Test
    fun aRefusedStretchOfPlacesAroundTrailAsksTheStandInForTheKindsShown() {
        val (parking, summit) = denseValley()
        val source = RefusingSource(stored = parking + summit)
        val route = listOf(
            RouteCoordinate(CENTER.latitude, CENTER.longitude),
            RouteCoordinate(summit.coordinate.latitude, summit.coordinate.longitude)
        )

        val outcome = runSuspending {
            TrailPlaceCorridorSearch.search(
                route = route,
                excluding = emptyList(),
                source = source,
                symbols = setOf(TrailPlaceSymbol.SUMMIT)
            )
        }

        assertThat(source.askedKinds).isNotEmpty()
        assertThat(source.askedKinds.toSet()).containsExactly(setOf(TrailPlaceSymbol.SUMMIT))
        assertThat(outcome.places).containsExactly(summit)
        assertThat(outcome.outage).isEqualTo(PlaceSearchOutage.OFFLINE)
    }

    /** Refuses every live search and stands in as the device sources do. */
    private class RefusingSource(private val stored: List<TrailPoint>) : TrailPointSource {
        val askedKinds = ArrayList<Set<TrailPlaceSymbol>>()
        override val isAvailable: Boolean = true

        override suspend fun places(area: PlaceSearchArea, symbols: Set<TrailPlaceSymbol>): TrailPointSearchResult =
            TrailPointSearchResult.Failed(PlaceSearchOutage.OFFLINE)

        override suspend fun cachedPlaces(
            area: PlaceSearchArea,
            symbols: Set<TrailPlaceSymbol>,
            limit: Int
        ): List<TrailPoint> {
            askedKinds.add(symbols)
            return CachedPlaceStandIn.merged(
                kept = stored.filter { area.contains(it.coordinate) },
                stored = emptyList(),
                center = area.center,
                symbols = symbols,
                limit = limit
            )
        }
    }

    private companion object {
        val CENTER = GeoCoordinate(latitude = 47.62, longitude = 12.97)
        const val CAR_PARKS = TrailPointQuery.MAXIMUM_STORED_RESULTS + 50

        /** More car parks round the middle than a stand-in reads, and one summit 2.45 km out. */
        fun denseValley(): Pair<List<TrailPoint>, TrailPoint> {
            val parking = List(CAR_PARKS) { index ->
                TrailPoint(
                    id = "osm-node-${1_000 + index}",
                    hikeId = HikeId("unassigned"),
                    coordinate = GeoCoordinate(
                        latitude = CENTER.latitude + (index % 10) * 0.0004,
                        longitude = CENTER.longitude - (index / 10) * 0.0004
                    ),
                    symbol = TrailPlaceSymbol.PARKING.rawValue,
                    osm = TrailPlaceOsm(elementType = "node", elementId = 1_000L + index)
                )
            }
            val summit = place(id = 1L, latitude = CENTER.latitude + 0.022, symbol = TrailPlaceSymbol.SUMMIT, "Peak")
            return parking to summit
        }

        fun place(id: Long, latitude: Double, symbol: TrailPlaceSymbol?, name: String): TrailPoint = TrailPoint(
            id = "osm-node-$id",
            hikeId = HikeId("unassigned"),
            coordinate = GeoCoordinate(latitude = latitude, longitude = CENTER.longitude),
            name = name,
            symbol = symbol?.rawValue,
            osm = TrailPlaceOsm(elementType = "node", elementId = id)
        )

        /** Runs a suspending call whose fakes never suspend, with no coroutine library. */
        fun <T> runSuspending(block: suspend () -> T): T {
            var outcome: Result<T>? = null
            block.startCoroutine(Continuation(EmptyCoroutineContext) { outcome = it })
            return checkNotNull(outcome) { "the call suspended" }.getOrThrow()
        }
    }
}
