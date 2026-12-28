package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import org.junit.Test

class TrailPlaceCorridorTimeoutTest {
    @Test
    fun afterATimeoutTheStretchesLeftAreReadWithoutOverpass() {
        val source = SilentOverpass()

        lateinit var outcome: TrailPlaceCorridorSearch.Outcome
        // The source never suspends, so the search is over when this returns.
        suspend { TrailPlaceCorridorSearch.search(ROUTE, emptyList(), source, setOf(TrailPlaceSymbol.SUMMIT)) }
            .startCoroutine(Continuation(EmptyCoroutineContext) { outcome = it.getOrThrow() })

        val stretches = TrailPlaceCorridorSearch.areas(ROUTE)
        assertThat(stretches.size).isGreaterThan(2)
        assertThat(source.asked).containsExactly(stretches.first())
        assertThat(source.askedWithoutOverpass).containsExactlyElementsIn(stretches.drop(1)).inOrder()
        assertThat(outcome.places).hasSize(stretches.size)
        assertThat(outcome.cachedIds).containsExactly("cached-only", "osm-node-2")
        assertThat(outcome.places.single { it.osm?.elementId == 1L }.name).isEqualTo("Summit 1")
        assertThat(outcome.outage).isEqualTo(PlaceSearchOutage.UNAVAILABLE)
    }

    /** Never answers an Overpass request, and has a summit in its squares for every area. */
    private class SilentOverpass : TrailPointSource {
        val asked = ArrayList<PlaceSearchArea>()
        val askedWithoutOverpass = ArrayList<PlaceSearchArea>()
        override val isAvailable: Boolean = true

        override suspend fun places(area: PlaceSearchArea, symbols: Set<TrailPlaceSymbol>): TrailPointSearchResult {
            asked.add(area)
            return TrailPointSearchResult.Failed(PlaceSearchOutage.UNAVAILABLE, hasTimedOut = true)
        }

        override suspend fun cachedPlaces(
            area: PlaceSearchArea,
            symbols: Set<TrailPlaceSymbol>,
            limit: Int
        ): List<TrailPoint> {
            val cached = TrailPoint(
                id = "cached-only",
                hikeId = HikeId("unassigned"),
                coordinate = area.center,
                name = "Cached summit",
                symbol = TrailPlaceSymbol.SUMMIT.rawValue,
                osm = TrailPlaceOsm(elementType = "node", elementId = 100L)
            )
            return listOf(cached, cached.copy(id = "old", osm = TrailPlaceOsm("node", 1L)))
        }

        override suspend fun placesWithoutOverpass(
            area: PlaceSearchArea,
            symbols: Set<TrailPlaceSymbol>
        ): TrailPointSearchResult {
            askedWithoutOverpass.add(area)
            val id = askedWithoutOverpass.size.toLong()
            return TrailPointSearchResult.Places(
                listOf(
                    TrailPoint(
                        id = "osm-node-$id",
                        hikeId = HikeId("unassigned"),
                        coordinate = area.center,
                        name = "Summit $id",
                        symbol = TrailPlaceSymbol.SUMMIT.rawValue,
                        osm = TrailPlaceOsm(elementType = "node", elementId = id)
                    )
                ),
                cachedIds = if (id == 2L) setOf("osm-node-2") else emptySet()
            )
        }
    }

    private companion object {
        /** Some 33 km due north, cut into several stretches. */
        val ROUTE = List(31) { step -> RouteCoordinate(latitude = 47.50 + step * 0.01, longitude = 12.50) }
    }
}
