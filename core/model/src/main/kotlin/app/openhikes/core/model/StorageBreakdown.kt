package app.openhikes.core.model

/**
 * What OpenHikes keeps on this device, as the amounts Settings' storage section lists and the one
 * bar it draws them on.
 *
 * A value of its own because how the bar is divided is arithmetic that is easy to get wrong: a
 * country download is gigabytes and a map cache a few megabytes, so drawn to scale the smaller
 * parts would be slivers nobody could see.
 */
data class StorageBreakdown(
    val offlineMapsBytes: Long,
    val photoBytes: Long,
    val mapCacheBytes: Long,
    val hikeMapsBytes: Long = 0L
) {
    /**
     * The parts, in the order the section lists them and the bar draws them: what was downloaded
     * on purpose first, and the cache, which can always be fetched again, last.
     */
    enum class Part {
        /** The countries downloaded under *Offline Maps*. */
        OFFLINE_MAPS,

        /** The map tiles *Auto-Save Tiles* kept around the hikes. */
        HIKE_MAPS,

        /** The hikes' photos, thumbnails included. */
        PHOTOS,

        /** Map tiles and trail data the app can fetch again. */
        MAP_CACHE
    }

    val totalBytes: Long
        get() = Part.entries.sumOf(::bytesOf)

    fun bytesOf(part: Part): Long = when (part) {
        Part.OFFLINE_MAPS -> offlineMapsBytes
        Part.HIKE_MAPS -> hikeMapsBytes
        Part.PHOTOS -> photoBytes
        Part.MAP_CACHE -> mapCacheBytes
    }.coerceAtLeast(0L)

    /**
     * How much of the bar [part] takes, from 0 to 1. The shares of every part add up to 1, or to 0
     * when nothing is stored.
     *
     * A part holding nothing takes none. A part holding anything is first raised to
     * [SMALLEST_SHARE], so a few megabytes of cache beside gigabytes of countries is still a segment
     * that can be seen, and then every share is scaled so they fill the bar again. The bar is a
     * picture of what is there; the figures beside it are exact.
     */
    fun shareOf(part: Part): Double {
        val whole = Part.entries.sumOf(::raisedShareOf)
        return if (whole > 0.0) raisedShareOf(part) / whole else 0.0
    }

    private fun raisedShareOf(part: Part): Double {
        val bytes = bytesOf(part)
        val total = totalBytes
        if (bytes <= 0L || total <= 0L) return 0.0
        return maxOf(bytes.toDouble() / total.toDouble(), SMALLEST_SHARE)
    }

    companion object {
        /** The smallest share of the bar a part holding anything is drawn at, before rescaling. */
        const val SMALLEST_SHARE = 0.02
    }
}
