package app.openhikes.core.common.vectortile

/**
 * The steps one tile's water may take to compose: a step is one edge-against-edge or
 * point-against-edge test. Cutting seasonal lakes out of water and matching waterways to the
 * extras' lines cost the product of the two sides' vertices, so a tile with a long shoreline under
 * a long seasonal edge could otherwise hold a tile worker for seconds. When the steps run out,
 * [spend] throws [VectorTileWorkBudgetExceeded] and [OpenHikesWaterTileComposer] draws the
 * basemap's water as it is.
 *
 * Not thread-safe: one budget per tile.
 */
class VectorTileWorkBudget(steps: Long) {
    private var remaining = steps

    fun spend(steps: Long) {
        remaining -= steps
        if (remaining < 0L) throw VectorTileWorkBudgetExceeded()
    }

    companion object {
        fun unlimited(): VectorTileWorkBudget = VectorTileWorkBudget(Long.MAX_VALUE)
    }
}

class VectorTileWorkBudgetExceeded : IllegalStateException("Vector tile composition ran out of steps")
