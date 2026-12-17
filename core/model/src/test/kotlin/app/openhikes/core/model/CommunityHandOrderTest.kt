package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * The order a hiker moved Community rows into, and where the rows nobody moved end up. The sort
 * compares hand positions alone and leaves every tie to a stable sort, so most cases here are ties.
 */
class CommunityHandOrderTest {
    private val found = listOf("a", "b", "c", "d", "e").map(::listing)

    @Test
    fun withNothingMovedTheSearchOrderStands() {
        assertThat(CommunityHandOrder.None.arranged(found).ids()).containsExactly("a", "b", "c", "d", "e").inOrder()
        assertThat(CommunityHandOrder.None.isEmpty).isTrue()
    }

    @Test
    fun movedRowsLeadInTheirHandOrderAndTheRestKeepTheSearchOrderAfterThem() {
        val order = CommunityHandOrder.of(mapOf("d" to 0, "b" to 1))

        assertThat(order.arranged(found).ids()).containsExactly("d", "b", "a", "c", "e").inOrder()
    }

    @Test
    fun rowsGivenTheSamePositionKeepTheSearchOrder() {
        val order = CommunityHandOrder.of(mapOf("e" to 0, "c" to 0, "a" to 1))

        assertThat(order.arranged(found).ids()).containsExactly("c", "e", "a", "b", "d").inOrder()
    }

    @Test
    fun movingUpAndDownSwapsWithTheNeighbourAsDisplayed() {
        val up = CommunityHandOrder.None.moving(found, "c", -1)
        assertThat(up.arranged(found).ids()).containsExactly("a", "c", "b", "d", "e").inOrder()

        val shown = up.arranged(found)
        val down = up.moving(shown, "a", 1)
        assertThat(down.arranged(found).ids()).containsExactly("c", "a", "b", "d", "e").inOrder()
    }

    @Test
    fun aMovePastEitherEndOrOfAnAbsentListingChangesNothing() {
        assertThat(CommunityHandOrder.None.moving(found, "a", -1)).isEqualTo(CommunityHandOrder.None)
        assertThat(CommunityHandOrder.None.moving(found, "e", 1)).isEqualTo(CommunityHandOrder.None)
        assertThat(CommunityHandOrder.None.moving(found, "z", 1)).isEqualTo(CommunityHandOrder.None)
        assertThat(CommunityHandOrder.None.moving(found, "c", 0)).isEqualTo(CommunityHandOrder.None)
    }

    @Test
    fun anOverlappingRefreshKeepsTheShortlistAheadAndAddsNewResultsInTheirSearchOrder() {
        val order = CommunityHandOrder.None.moving(found, "d", -3)
        // A refresh still finds b and d, drops a, c and e, and finds x and y, which it ranks first.
        val refreshed = listOf("x", "b", "y", "d").map(::listing)

        assertThat(order.arranged(refreshed).ids()).containsExactly("d", "b", "x", "y").inOrder()
    }

    @Test
    fun aVanishedResultThatComesBackRejoinsTheShortlistWithTiesInSearchOrder() {
        val order = CommunityHandOrder.None.moving(found, "e", -4)
        val withoutE = listOf("a", "b", "c", "d").map(::listing)
        assertThat(order.arranged(withoutE).ids()).containsExactly("a", "b", "c", "d").inOrder()

        // Moving among the rows still shown renumbers them and leaves the vanished row's place on
        // record, so when it comes back it ties with the row now first and the search breaks the tie.
        val moved = order.moving(order.arranged(withoutE), "d", -1)
        assertThat(moved.arranged(found).ids()).containsExactly("a", "e", "b", "d", "c").inOrder()
    }

    @Test
    fun movesAreValuesThatLeaveTheEarlierOrderAlone() {
        val before = CommunityHandOrder.None.moving(found, "b", -1)
        before.moving(before.arranged(found), "e", -1)

        assertThat(before.arranged(found).ids()).containsExactly("b", "a", "c", "d", "e").inOrder()
    }

    private fun listing(id: String) = CommunityListing(
        id = id,
        origin = CommunityOrigin.CURATED,
        title = id,
        distanceMeters = 1_000.0,
        trailhead = GeoCoordinate(47.0, 13.0)
    )

    private fun List<CommunityListing>.ids(): List<String> = map { it.id }
}
