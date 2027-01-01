package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class TrailPlaceModelsTest {
    private val hikeId = HikeId("hike-1")

    @Test
    fun symbolParsingMatchesStoredIdsInAnyCaseAndRejectsUnknown() {
        assertThat(TrailPlaceSymbol.fromStoredId("Shelter")).isEqualTo(TrailPlaceSymbol.SHELTER)
        assertThat(TrailPlaceSymbol.fromStoredId("Water")).isEqualTo(TrailPlaceSymbol.WATER)
        assertThat(TrailPlaceSymbol.fromStoredId("Viewpoint")).isEqualTo(TrailPlaceSymbol.VIEWPOINT)
        assertThat(TrailPlaceSymbol.fromStoredId("water")).isEqualTo(TrailPlaceSymbol.WATER)
        assertThat(TrailPlaceSymbol.fromStoredId("SUMMIT")).isEqualTo(TrailPlaceSymbol.SUMMIT)
        assertThat(TrailPlaceSymbol.fromStoredId("unknown")).isNull()
        assertThat(TrailPlaceSymbol.fromStoredId("Waterfall")).isNull()
        assertThat(TrailPlaceSymbol.fromStoredId(" ")).isNull()
        assertThat(TrailPlaceSymbol.fromStoredId(null)).isNull()
    }

    @Test
    fun osmUrlAndWikidataParsersEnforceStrictFormat() {
        val node = TrailPlaceOsm.fromUrl("https://www.openstreetmap.org/node/123456")
        assertThat(node).isEqualTo(TrailPlaceOsm(elementType = "node", elementId = 123456L))
        assertThat(node?.url).isEqualTo("https://www.openstreetmap.org/node/123456")

        assertThat(TrailPlaceOsm.fromUrl("https://openstreetmap.org/way/42")).isEqualTo(
            TrailPlaceOsm(elementType = "way", elementId = 42L)
        )
        assertThat(TrailPlaceOsm.fromUrl("https://www.openstreetmap.org/relation/7/history")).isNull()
        assertThat(TrailPlaceOsm.fromUrl("https://example.com/node/123")).isNull()
        assertThat(TrailPlaceOsm.fromUrl("https://www.openstreetmap.org/node/0")).isNull()
        assertThat(TrailPlaceOsm.fromUrl("https://www.openstreetmap.org/node/-5")).isNull()

        assertThat(TrailPlaceOsm.wikidataItem("Q4115189")).isEqualTo("Q4115189")
        assertThat(TrailPlaceOsm.wikidataItem("  q42  ")).isEqualTo("Q42")
        assertThat(TrailPlaceOsm.wikidataItem("Q0")).isNull()
        assertThat(TrailPlaceOsm.wikidataItem("Q12abc")).isNull()
        assertThat(TrailPlaceOsm.wikidataItem("P18")).isNull()
    }

    @Test
    fun factExtractionPreservesCanonicalOrderAndFallbackTagKeys() {
        val facts = TrailPlaceFact.facts(
            tags = mapOf(
                "contact:website" to "https://hut.example.org",
                "contact:phone" to "+49 8651 1234",
                "ele" to "1450",
                "description" to "Wooden alpine shelter",
                "operator" to "DAV",
                "fee" to "   "
            ),
            boundValue = { raw -> raw?.trim()?.takeIf(String::isNotEmpty) }
        )

        assertThat(facts).containsExactly(
            TrailPlaceFact(TrailPlaceFact.Kind.ELEVATION, "1450"),
            TrailPlaceFact(TrailPlaceFact.Kind.DESCRIPTION, "Wooden alpine shelter"),
            TrailPlaceFact(TrailPlaceFact.Kind.OPERATOR_NAME, "DAV"),
            TrailPlaceFact(TrailPlaceFact.Kind.PHONE, "+49 8651 1234"),
            TrailPlaceFact(TrailPlaceFact.Kind.WEBSITE, "https://hut.example.org")
        ).inOrder()
    }

    @Test
    fun onlyAPhoneNumberAndAWebsiteLeadSomewhere() {
        val number = "+49 8651 1234"
        val page = "https://hut.example.org"

        val dialed = TrailPlaceFact.Kind.entries.associateWith { TrailPlaceFact(it, number).link }
        val opened = TrailPlaceFact.Kind.entries.associateWith { TrailPlaceFact(it, page).link }

        assertThat(dialed.filterValues { it != null })
            .containsExactly(TrailPlaceFact.Kind.PHONE, "tel:+4986511234")
        assertThat(opened.filterValues { it != null })
            .containsExactly(TrailPlaceFact.Kind.WEBSITE, page)
    }

    @Test
    fun placeOrderingRespectsRouteProgressAndNeverBridgesPauseBoundaries() {
        val route = listOf(
            RouteCoordinate(47.7000, 12.8000),
            RouteCoordinate(47.7020, 12.8000),
            // Large pause jump across 47.7100 -> 47.7200
            RouteCoordinate(47.7200, 12.8000, boundary = RouteBoundary.PAUSED),
            RouteCoordinate(47.7220, 12.8000)
        )
        val firstRunPlace = TrailPoint(
            id = "p1",
            hikeId = hikeId,
            coordinate = GeoCoordinate(47.7010, 12.8000),
            name = "Start Spring"
        )
        val pausedGapPlace = TrailPoint(
            id = "p-gap",
            hikeId = hikeId,
            coordinate = GeoCoordinate(47.7110, 12.8000),
            name = "Mid-Gap Point"
        )
        val secondRunPlace = TrailPoint(
            id = "p2",
            hikeId = hikeId,
            coordinate = GeoCoordinate(47.7210, 12.8000),
            name = "Second Run Hut"
        )

        val ordered = TrailPlaceOrder.ordered(listOf(secondRunPlace, pausedGapPlace, firstRunPlace), route)

        assertThat(ordered.map { it.id }).containsExactly("p1", "p2", "p-gap").inOrder()
        assertThat(ordered[0].isOnTheLine).isTrue()
        assertThat(ordered[1].isOnTheLine).isTrue()
        assertThat(ordered[2].anchor).isNull()
        assertThat(ordered[1].anchor!!.distanceAlongRouteMeters)
            .isGreaterThan(ordered[0].anchor!!.distanceAlongRouteMeters)
    }

    @Test
    fun holdingDetectsSameOsmElementAndNearbyDuplicateWithinTwentyFiveMeters() {
        val heldOsm = TrailPoint(
            id = "h1",
            hikeId = hikeId,
            coordinate = GeoCoordinate(47.7185, 12.8318),
            name = "Spring",
            osm = TrailPlaceOsm("node", 123456L)
        )
        val heldOwn = TrailPoint(
            id = "h2",
            hikeId = hikeId,
            coordinate = GeoCoordinate(47.7200, 12.8300),
            name = "Bench"
        )
        val sameOsmDifferentCoord = TrailPoint(
            id = "c1",
            hikeId = hikeId,
            coordinate = GeoCoordinate(47.7250, 12.8350),
            name = "Spring",
            osm = TrailPlaceOsm("node", 123456L)
        )
        val nearbyOwn = TrailPoint(
            id = "c2",
            hikeId = hikeId,
            coordinate = GeoCoordinate(47.72005, 12.83005),
            name = "Same Bench"
        )
        val distinct = TrailPoint(
            id = "c3",
            hikeId = hikeId,
            coordinate = GeoCoordinate(47.7240, 12.8290),
            name = "Lakeshore Hut",
            osm = TrailPlaceOsm("node", 999L)
        )

        val unheld = TrailPlaceHolding.unheld(
            found = listOf(sameOsmDifferentCoord, nearbyOwn, distinct),
            held = listOf(heldOsm, heldOwn)
        )
        assertThat(unheld.map { it.id }).containsExactly("c3")
    }

    @Test
    fun twoElementsAreTwoPlacesHoweverNearButAPlaceWithoutOneGuardsTheSpotAroundIt() {
        val hut = TrailPoint(
            id = "h1:osm-node-1",
            hikeId = hikeId,
            coordinate = GeoCoordinate(47.7200, 12.8300),
            name = "Hut",
            osm = TrailPlaceOsm("node", 1L)
        )
        // 11 m north of the hut.
        val spring = TrailPoint(
            id = "osm-node-2",
            hikeId = hikeId,
            coordinate = GeoCoordinate(47.7201, 12.8300),
            name = "Spring",
            osm = TrailPlaceOsm("node", 2L)
        )
        val ownPin = hut.copy(id = "own", osm = null)

        assertThat(TrailPlaceHolding.unheld(found = listOf(spring), held = listOf(hut))).containsExactly(spring)
        assertThat(TrailPlaceHolding.holds(spring, listOf(hut))).isFalse()

        assertThat(TrailPlaceHolding.unheld(found = listOf(spring), held = listOf(hut, ownPin))).isEmpty()
        assertThat(TrailPlaceHolding.holds(spring, listOf(ownPin))).isTrue()
    }

    @Test
    fun aHutMappedAgainAsItsBuildingIsOnePlaceOnlyWithTheSameNameAndKindNearby() {
        val hut = TrailPoint(
            id = "h1:osm-node-1",
            hikeId = hikeId,
            coordinate = GeoCoordinate(47.7200, 12.8300),
            name = "Hut",
            symbol = TrailPlaceSymbol.SHELTER.rawValue,
            osm = TrailPlaceOsm("node", 1L)
        )
        // 11 m north of the hut.
        val building = hut.copy(
            id = "osm-way-2",
            coordinate = GeoCoordinate(47.7201, 12.8300),
            osm = TrailPlaceOsm("way", 2L)
        )

        assertThat(TrailPlaceHolding.holds(building, listOf(hut))).isTrue()
        val suggested = NearbyPlaceSuggestions.suggestions(listOf(building), hut.coordinate, held = listOf(hut))
        assertThat(suggested.single().isAdded).isTrue()

        val others = listOf(
            building.copy(name = "Winter Room"),
            building.copy(symbol = TrailPlaceSymbol.WATER.rawValue),
            building.copy(coordinate = GeoCoordinate(47.7204, 12.8300))
        )
        for (other in others) assertThat(TrailPlaceHolding.holds(other, listOf(hut))).isFalse()
        assertThat(TrailPlaceHolding.holds(building.copy(name = ""), listOf(hut.copy(name = "")))).isFalse()
    }

    @Test
    fun aroundListingSeparatesOnTrailAndNearbyEntries() {
        val onTrailPlace = TrailPoint(
            id = "p-on",
            hikeId = hikeId,
            coordinate = GeoCoordinate(47.7010, 12.8000),
            name = "On Trail"
        )
        val nearbyPlace = TrailPoint(
            id = "p-near",
            hikeId = hikeId,
            coordinate = GeoCoordinate(47.7010, 12.8050),
            name = "Nearby"
        )
        val onTrailRow = TrailPlaceRow(
            place = onTrailPlace,
            anchor = TrailPlaceAnchor(distanceAlongRouteMeters = 100.0, offRouteMeters = 10.0)
        )
        val nearbyRow = TrailPlaceRow(
            place = nearbyPlace,
            anchor = TrailPlaceAnchor(distanceAlongRouteMeters = 120.0, offRouteMeters = 350.0)
        )
        val listing = TrailPlaceAroundListing.from(
            held = listOf(onTrailRow),
            candidates = listOf(nearbyRow)
        )

        assertThat(listing.onTrail.map { it.id to it.isAdded }).containsExactly("p-on" to true)
        assertThat(listing.nearby.map { it.id to it.isAdded }).containsExactly("p-near" to false)
    }

    @Test
    fun aListedPlaceKeepsItsRowKeyOnceItIsAddedToTheHike() {
        val found = spring(id = "osm-node-7")
        val added = spring(id = "h1:osm-node-7")

        val before = TrailPlaceAroundEntry.listed(held = emptyList(), candidates = listOf(found)).single()
        val after = TrailPlaceAroundEntry.listed(held = listOf(added), candidates = emptyList()).single()

        assertThat(after.id).isNotEqualTo(before.id)
        assertThat(after.rowKey).isEqualTo(before.rowKey)
    }

    @Test
    fun noTwoListedPlacesShareARowKeyEvenWithOneElementBetweenThem() {
        val bench = TrailPlaceRow(
            place = TrailPoint(id = "bench", hikeId = hikeId, coordinate = GeoCoordinate(47.7200, 12.8300)),
            anchor = null
        )

        val entries = TrailPlaceAroundEntry.listed(
            held = listOf(spring(id = "h1:osm-node-7"), spring(id = "imported"), bench),
            candidates = listOf(spring(id = "osm-node-7"))
        )

        assertThat(entries.map { it.rowKey }).containsNoDuplicates()
        assertThat(entries.map { it.id }).containsExactly("h1:osm-node-7", "imported", "bench", "osm-node-7").inOrder()
        assertThat(entries.first { it.id == "bench" }.rowKey).isEqualTo("bench")
    }

    private fun spring(id: String) = TrailPlaceRow(
        place = TrailPoint(
            id = id,
            hikeId = hikeId,
            coordinate = GeoCoordinate(47.7185, 12.8318),
            osm = TrailPlaceOsm(elementType = "node", elementId = 7L)
        ),
        anchor = null
    )
}
