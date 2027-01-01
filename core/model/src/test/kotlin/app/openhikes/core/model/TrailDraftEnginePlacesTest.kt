package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * The places *Search This Area* finds near a drawing: kept once, offered as stops where they stand,
 * hidden under a stop made from them, and saved only when the line passes them as it is drawn now.
 */
class TrailDraftEnginePlacesTest {
    private val south = GeoCoordinate(47.7180, 12.8300)
    private val aside = GeoCoordinate(47.7200, 12.8350)
    private val north = GeoCoordinate(47.7220, 12.8300)

    /** A spring two meters off the way back from [north] to [south]. */
    private val spring = place("spring", GeoCoordinate(47.7200, 12.83003), TrailPlaceSymbol.WATER, name = "")

    /** A hut beside the first leg, from [south] to [aside]. */
    private val hut = place("hut", GeoCoordinate(47.71901, 12.8325), TrailPlaceSymbol.SHELTER, name = "Lakeshore Hut")

    /** A summit across the valley, off every leg. */
    private val summit = place("summit", GeoCoordinate(47.7300, 12.8400), TrailPlaceSymbol.SUMMIT, name = "Kopf")

    private fun triangle(): TrailDraftEngine = TrailDraftEngine().apply {
        append(south)
        append(aside)
        append(north)
    }

    private fun TrailDraftEngine.placesOnTheLine(shown: List<TrailPoint> = places): List<TrailPoint> =
        TrailDraftFoundPlaces.onTheLine(shown, TrailPlaceOrder.anchors(shown, routeCoordinates))

    @Test
    fun aPlaceIsKeptOnceWhetherFoundAgainByItsIdOrItsElement() {
        val engine = TrailDraftEngine()

        assertThat(engine.addPlaces(listOf(hut, spring))).containsExactly(hut, spring).inOrder()
        val sameHutAnotherId = hut.copy(id = "stand-in-hut")
        assertThat(engine.addPlaces(listOf(hut, sameHutAnotherId, summit))).containsExactly(summit)

        assertThat(engine.places.map { it.id }).containsExactly("hut", "spring", "summit").inOrder()
    }

    @Test
    fun theLinePassesWhatItIsDrawnPastNowIncludingTheWayBackOfALoop() {
        val engine = triangle()
        engine.addPlaces(listOf(hut, spring, summit))

        // Open, the route never comes back past the spring.
        assertThat(engine.placesOnTheLine()).containsExactly(hut)

        engine.setReturnsToStart(true)
        assertThat(engine.placesOnTheLine()).containsExactly(hut, spring).inOrder()

        // Redrawn away from the hut, the line no longer passes it.
        engine.move(waypointAt = 1, to = GeoCoordinate(47.7200, 12.8200))
        assertThat(engine.placesOnTheLine()).containsExactly(spring)

        engine.setReturnsToStart(false)
        assertThat(engine.placesOnTheLine()).isEmpty()
    }

    @Test
    fun aSpringBesideAHutAlreadyFoundIsOfferedAndKeptByTheSave() {
        val engine = triangle()
        engine.addPlaces(listOf(hut))
        val besideTheHut = place("trough", GeoCoordinate(47.71902, 12.83251), TrailPlaceSymbol.WATER, name = "")

        val offered = TrailPointRanking.offered(
            found = listOf(hut, besideTheHut),
            route = engine.routeCoordinates,
            area = null,
            excluding = engine.places
        )
        assertThat(offered).containsExactly(besideTheHut)

        engine.addPlaces(offered)
        assertThat(engine.placesOnTheLine()).containsExactly(hut, besideTheHut).inOrder()
    }

    @Test
    fun aSecondPlaceOnTheSameSpotIsKeptOnlyWithoutTheFirst() {
        val engine = triangle()
        val hutAgain = place("hut-shelter", GeoCoordinate(47.71902, 12.83251), TrailPlaceSymbol.SHELTER, name = hut.name)
        engine.addPlaces(listOf(hut, hutAgain))

        assertThat(engine.placesOnTheLine()).containsExactly(hut)
        // As with the first one's kind switched off.
        assertThat(engine.placesOnTheLine(shown = listOf(hutAgain))).containsExactly(hutAgain)
    }

    @Test
    fun aPlaceBesideTheWayBackOfALoopGoesInBeforeItAndKeepsTheLoopClosed() {
        val engine = triangle()
        engine.setReturnsToStart(true)
        engine.addPlaces(listOf(spring))

        val promise = requireNotNull(engine.stopPromise(TrailDraftSelection.Place("spring"), droppedPin = null))
        assertThat(promise.placement).isEqualTo(TrailStopPlacement.Leg(2))
        assertThat(promise.hint)
            .isEqualTo(TrailStopPlacementHint.Between(fromRole = TrailStopRole.Stop(2), toRole = TrailStopRole.Start))
        assertThat(promise.previewCoordinates).containsExactly(north, spring.coordinate, south).inOrder()

        engine.addStop(spring.coordinate, name = "Water", onLineWithinMeters = TrailDraftEngine.PLACE_ON_LINE_METERS)

        assertThat(engine.waypoints.map { it.coordinate }).containsExactly(south, aside, north, spring.coordinate)
            .inOrder()
        assertThat(engine.waypoints.last().name).isEqualTo("Water")
        assertThat(engine.returnsToStart).isTrue()
        assertThat(engine.returnLeg?.ends).isEqualTo(TrailLegEnds(spring.coordinate, south))
    }

    @Test
    fun aPlaceOffTheLineBecomesTheLastStopBeforeTheWayBack() {
        val engine = triangle()
        engine.setReturnsToStart(true)
        engine.addPlaces(listOf(summit))

        val promise = requireNotNull(engine.stopPromise(TrailDraftSelection.Place("summit"), droppedPin = null))

        assertThat(promise.placement).isEqualTo(TrailStopPlacement.End)
        assertThat(promise.hint).isEqualTo(TrailStopPlacementHint.End(beforeReturnLeg = true))
        assertThat(engine.stopPromise(TrailDraftSelection.Place("gone"), droppedPin = null)).isNull()
    }

    @Test
    fun aPlaceUnderAStopHidesItsPinUntilTheStopIsRemoved() {
        val engine = triangle()
        engine.addPlaces(listOf(hut, spring))
        val shownKinds = setOf(TrailPlaceSymbol.SHELTER, TrailPlaceSymbol.WATER)

        engine.addStop(hut.coordinate, name = hut.name, onLineWithinMeters = TrailDraftEngine.PLACE_ON_LINE_METERS)
        assertThat(engine.placesShown(shownKinds)).containsExactly(spring)
        assertThat(engine.placesShown(setOf(TrailPlaceSymbol.SHELTER))).isEmpty()
        // The hut stays found, and the line passes it, so a save keeps it.
        assertThat(engine.placesOnTheLine()).contains(hut)

        val stop = engine.waypoints.first { it.coordinate == hut.coordinate }
        engine.removeById(stop.id)

        assertThat(engine.placesShown(shownKinds)).containsExactly(hut, spring).inOrder()
    }

    @Test
    fun aPeakThatIsAViewpointTooIsDrawnAsTheKindSwitchedOn() {
        val engine = triangle()
        val kinds = listOf(TrailPlaceSymbol.SUMMIT, TrailPlaceSymbol.VIEWPOINT)
        engine.addPlaces(listOf(summit.copy(kinds = kinds)))

        for (kind in kinds) {
            assertThat(engine.placesShown(setOf(kind)).single().symbolKind).isEqualTo(kind)
            assertThat(engine.foundPlaceShown("summit", setOf(kind))?.symbolKind).isEqualTo(kind)
        }
        assertThat(engine.placesShown(setOf(TrailPlaceSymbol.WATER))).isEmpty()
        assertThat(engine.foundPlaceShown("summit", setOf(TrailPlaceSymbol.WATER))?.symbolKind)
            .isEqualTo(TrailPlaceSymbol.SUMMIT)
    }

    @Test
    fun foundPlacesAreStoredWithTheDraftAndClearedWithIt() {
        val engine = TrailDraftEngine()
        engine.addPlaces(listOf(hut))

        val stored = engine.toStoredDraft()
        assertThat(stored.isEmpty).isFalse()
        assertThat(
            stored.places.single().toTrailPoint()
        ).isEqualTo(hut.copy(hikeId = TrailDraftPlace.UNASSIGNED_HIKE_ID))

        val restored = TrailDraftEngine().apply { replace(stored) }
        assertThat(restored.places.map { it.id }).containsExactly("hut")

        restored.clear()
        assertThat(restored.places).isEmpty()
        assertThat(restored.toStoredDraft().isEmpty).isTrue()
    }

    private fun place(id: String, at: GeoCoordinate, symbol: TrailPlaceSymbol, name: String): TrailPoint = TrailPoint(
        id = id,
        hikeId = TrailDraftPlace.UNASSIGNED_HIKE_ID,
        coordinate = at,
        name = name,
        symbol = symbol.rawValue,
        osm = TrailPlaceOsm(elementType = "node", elementId = id.hashCode().toLong())
    )
}
