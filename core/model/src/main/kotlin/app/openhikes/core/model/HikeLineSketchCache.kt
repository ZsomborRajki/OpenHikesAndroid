package app.openhikes.core.model

/**
 * Remembers each hike's [HikeLineSketch] between emissions of the library's outlines and refits
 * only the hikes whose outline changed, so a rename, a recolor, or another hike's import never
 * refits the whole list and an unchanged hike keeps the same sketch instance.
 *
 * Not thread-safe: one collector owns one cache.
 */
class HikeLineSketchCache {
    private class Entry(val runs: List<List<GeoCoordinate>>, val sketch: HikeLineSketch?)

    private var entries: Map<HikeId, Entry> = emptyMap()

    /** Returns the sketch of every line in [lines] that has one, keyed by hike. */
    fun sketches(lines: List<LibraryLine>): Map<HikeId, HikeLineSketch> {
        val nextEntries = HashMap<HikeId, Entry>(lines.size)
        val sketches = LinkedHashMap<HikeId, HikeLineSketch>(lines.size)
        for (line in lines) {
            val cached = entries[line.hikeId]
            val entry = if (cached != null && (cached.runs === line.runs || cached.runs == line.runs)) {
                cached
            } else {
                Entry(line.runs, HikeLineSketch.fit(line.runs))
            }
            nextEntries[line.hikeId] = entry
            entry.sketch?.let { sketches[line.hikeId] = it }
        }
        entries = nextEntries
        return sketches
    }
}
