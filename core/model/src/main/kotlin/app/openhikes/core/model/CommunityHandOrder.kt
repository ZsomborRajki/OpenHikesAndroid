package app.openhikes.core.model

/**
 * Where the hiker has put Community rows by hand, by listing id, while comparing trails.
 *
 * Positions are keyed by listing id rather than by row, because the rows are search results that
 * are asked for again whenever the map moves: a refresh that still finds a listing finds it under
 * the same id, so a shortlist survives the answer being replaced. A listing nobody has placed has
 * no position and keeps the place the search gave it, after every placed one.
 *
 * Held in memory for the browsing session only, never on disk: an order kept past the app's
 * process would outlive the answers it described and start arranging a different set of trails.
 */
class CommunityHandOrder private constructor(private val positions: Map<String, Int>) {
    /** Whether the hiker has placed anything yet. */
    val isEmpty: Boolean
        get() = positions.isEmpty()

    /**
     * [listings] with the placed rows first, in the order they were put, and the rest after them
     * in the order they came in. Placed rows that share a position, and every unplaced row, keep
     * their incoming order: [sortedBy] is stable.
     */
    fun arranged(listings: List<CommunityListing>): List<CommunityListing> = if (positions.isEmpty()) {
        listings
    } else {
        listings.sortedBy { positions[it.id] ?: Int.MAX_VALUE }
    }

    /**
     * The order after moving [listingId] [offset] places within [displayed], the rows as the hiker
     * sees them. Every displayed row is placed where it now stands, so results a later refresh
     * adds land after the shortlist instead of between its rows. A listing that is not displayed,
     * or a move past either end, leaves the order as it is.
     */
    fun moving(displayed: List<CommunityListing>, listingId: String, offset: Int): CommunityHandOrder {
        val from = displayed.indexOfFirst { it.id == listingId }
        val to = from + offset
        if (from < 0 || offset == 0 || to !in displayed.indices) return this
        val reordered = displayed.toMutableList()
        reordered.add(to, reordered.removeAt(from))
        val next = HashMap<String, Int>(positions.size + reordered.size)
        next.putAll(positions)
        reordered.forEachIndexed { index, listing -> next[listing.id] = index }
        return CommunityHandOrder(next)
    }

    override fun equals(other: Any?): Boolean = other is CommunityHandOrder && other.positions == positions

    override fun hashCode(): Int = positions.hashCode()

    override fun toString(): String = "CommunityHandOrder($positions)"

    companion object {
        /** Nothing placed: the search's order stands. */
        val None: CommunityHandOrder = CommunityHandOrder(emptyMap())

        /** An order with the given positions, as a test or a restored session states them. */
        fun of(positions: Map<String, Int>): CommunityHandOrder = CommunityHandOrder(positions.toMap())
    }
}
