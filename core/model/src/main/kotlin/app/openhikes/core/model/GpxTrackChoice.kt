package app.openhikes.core.model

import kotlin.math.max

/**
 * One track of a GPX file read for import, before any of it is kept.
 *
 * [track] carries every place and photo marker that lies along it, uncapped. [placeOffsets] and
 * [photoOffsets] say where each of them stands among the file's places and photo markers, in
 * ascending order, so one import's cap can be spent in the file's order on the tracks the hiker
 * keeps, and only on those (see [GpxFileContents.keeping]). [numberInFile] is its 1-based place
 * among the file's tracks as written, counting ones too short to offer, which an unnamed track's
 * title shows; `null` falls back to its place among the tracks offered.
 */
data class GpxFileTrack(
    val track: GpxTrack,
    val placeOffsets: List<Int> = track.places.indices.toList(),
    val photoOffsets: List<Int> = track.photos.indices.toList(),
    val numberInFile: Int? = null
)

/**
 * A GPX file read for import: its tracks in the file's order, and how many of its waypoints lie on
 * none of them, which no hike takes.
 */
data class GpxFileContents(val tracks: List<GpxFileTrack>, val waypointsOffTrack: Int = 0) {
    /**
     * The tracks at [chosen], in the file's order, each with the places and photo markers one
     * import keeps: the file's first [GpxImportLimits.maxPlaces] places and
     * [GpxImportLimits.maxPhotos] photo markers among the chosen tracks' own.
     *
     * Spent on the chosen tracks alone, so a place on a track left out never takes the slot of one
     * on a track kept, and a kept track whose places come late in the file still gets them.
     */
    fun keeping(chosen: Collection<Int>, limits: GpxImportLimits = GpxImportLimits()): List<GpxTrack> {
        val picked = chosen.filter { it in tracks.indices }.distinct().sorted().map { tracks[it] }
        val placesKept = keptCounts(picked.map { it.placeOffsets }, limits.maxPlaces)
        val photosKept = keptCounts(picked.map { it.photoOffsets }, limits.maxPhotos)
        return picked.mapIndexed { index, fileTrack ->
            fileTrack.track.copy(
                places = fileTrack.track.places.take(placesKept[index]),
                photos = fileTrack.track.photos.take(photosKept[index])
            )
        }
    }

    private companion object {
        /**
         * How many of each ascending offset list one import keeps: those before the file's first
         * offset past [limit] among all of them. Each list's first `limit + 1` are the only
         * candidates for that cut, which bounds the sort by the cap rather than by the file.
         */
        fun keptCounts(offsets: List<List<Int>>, limit: Int): List<Int> {
            val total = offsets.sumOf { it.size }
            return when {
                total <= limit -> offsets.map { it.size }
                limit <= 0 -> offsets.map { 0 }
                else -> {
                    val firstCut = offsets.flatMap { it.take(limit + 1) }.sorted()[limit]
                    offsets.map { list -> list.count { it < firstCut } }
                }
            }
        }
    }
}

/**
 * One track of a multi-track GPX file, as the track choice lists it. [index] is its place among
 * the file's tracks, which is what the choice is answered in; [title] is the hike title it gets.
 * [placeCount] and [photoCount] are the places and photo markers along it, before any cap.
 */
data class GpxTrackOption(
    val index: Int,
    val title: String,
    val distanceMeters: Double,
    val pointCount: Int,
    val startTimeEpochMillis: Long? = null,
    val placeCount: Int = 0,
    val photoCount: Int = 0
)

/**
 * What a GPX file holding several tracks asks before any of them become hikes: each track, and how
 * many of the file's waypoints lie on none of them and come with no hike.
 */
data class GpxTrackChoiceQuestion(
    val fileName: String?,
    val tracks: List<GpxTrackOption>,
    val waypointsOffTrack: Int = 0,
    val maxPlaces: Int = GpxImportLimits.STANDARD_MAX_PLACES,
    val maxPhotos: Int = GpxImportLimits.STANDARD_MAX_PLACES
) {
    val allTrackIndices: Set<Int>
        get() = tracks.mapTo(LinkedHashSet()) { it.index }

    /**
     * How many places on the [chosen] tracks one import leaves out past [maxPlaces], which is
     * spent on the chosen tracks alone: leaving a track out gives its places' slots to the others.
     */
    fun placesPastLimit(chosen: Set<Int>): Int =
        max(0, tracks.filter { it.index in chosen }.sumOf { it.placeCount } - maxPlaces)

    /** Like [placesPastLimit], for photo markers against their own cap, [maxPhotos]. */
    fun photoMarkersPastLimit(chosen: Set<Int>): Int =
        max(0, tracks.filter { it.index in chosen }.sumOf { it.photoCount } - maxPhotos)
}

/**
 * Answers which tracks of a GPX file holding several become hikes: the chosen
 * [GpxTrackOption.index] values, or none to import nothing. Never asked about a one-track file.
 */
fun interface GpxTrackChooser {
    suspend fun choose(question: GpxTrackChoiceQuestion): Set<Int>

    companion object {
        /** Keeps every track, for an import with no one to ask. */
        val EveryTrack: GpxTrackChooser = GpxTrackChooser { question -> question.allTrackIndices }
    }
}
