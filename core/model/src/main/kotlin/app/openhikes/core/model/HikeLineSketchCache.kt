package app.openhikes.core.model

/**
 * Remembers each row's [HikeLineSketch] between emissions of the lines a list holds, and refits
 * only the rows whose source line changed, so a rename, a recolor, another hike's import, or a new
 * search that keeps a listing never refits the whole list, and an unchanged row keeps the same
 * sketch instance.
 *
 * Keyed by whatever names a row: a saved hike by [HikeId] ([forLibrary], fitted from the outline
 * the library thins for the map), a community listing by its listing id ([forRoutes], fitted from
 * the route the listing carries).
 *
 * Not thread-safe: one collector owns one cache.
 */
class HikeLineSketchCache<K : Any, S : Any>(private val fit: (S) -> HikeLineSketch?) {
    private class Entry<S>(val source: S, val sketch: HikeLineSketch?)

    private var entries: Map<K, Entry<S>> = emptyMap()

    /**
     * Returns the sketch of every source in [sources] that has a line, keyed and ordered as given.
     *
     * [beforeFit] runs before each line that has to be fitted afresh, so a caller can give up
     * between lines by throwing (a coroutine checking for cancellation when a new search replaces
     * the results). Giving up that way keeps every line fitted so far as well as those cached
     * before, so the search that replaced these results, which mostly still lists them, does not
     * fit them again; the next call that runs to the end forgets whatever it does not list.
     */
    fun sketches(sources: Map<K, S>, beforeFit: () -> Unit = {}): Map<K, HikeLineSketch> {
        val nextEntries = HashMap<K, Entry<S>>(sources.size)
        val sketches = LinkedHashMap<K, HikeLineSketch>(sources.size)
        var finished = false
        try {
            for ((key, source) in sources) {
                val cached = entries[key]
                val entry = if (cached != null && (cached.source === source || cached.source == source)) {
                    cached
                } else {
                    beforeFit()
                    Entry(source, fit(source))
                }
                nextEntries[key] = entry
                entry.sketch?.let { sketches[key] = it }
            }
            finished = true
        } finally {
            entries = if (finished) nextEntries else entries + nextEntries
        }
        return sketches
    }

    companion object {
        /** Saved hikes' rows, fitted from the outlines the library already thins for the map. */
        fun forLibrary(): HikeLineSketchCache<HikeId, List<List<GeoCoordinate>>> =
            HikeLineSketchCache(HikeLineSketch::fit)

        /** Rows fitted from a whole route, such as the one a community listing carries. */
        fun <K : Any> forRoutes(): HikeLineSketchCache<K, List<RouteCoordinate>> =
            HikeLineSketchCache(HikeLineSketch::fitRoute)
    }
}

/** The library's outlines keyed by hike, in library order: what [HikeLineSketchCache.forLibrary] fits. */
fun List<LibraryLine>.outlinesByHike(): Map<HikeId, List<List<GeoCoordinate>>> =
    associateTo(LinkedHashMap(size)) { it.hikeId to it.runs }
