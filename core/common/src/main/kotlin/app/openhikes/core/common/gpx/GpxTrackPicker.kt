package app.openhikes.core.common.gpx

import app.openhikes.core.common.HikeTitle
import app.openhikes.core.common.HikeTitleWords
import app.openhikes.core.model.GpxFileContents
import app.openhikes.core.model.GpxImportFailure
import app.openhikes.core.model.GpxImportLimits
import app.openhikes.core.model.GpxImportResult
import app.openhikes.core.model.GpxTrack
import app.openhikes.core.model.GpxTrackChoiceQuestion
import app.openhikes.core.model.GpxTrackChooser
import app.openhikes.core.model.GpxTrackOption
import app.openhikes.core.model.HikeSummary

/** One chosen track, with the hike title it gets. */
data class PickedGpxTrack(val title: String, val track: GpxTrack)

/**
 * What one import of a GPX file keeps: the chosen tracks in the file's order (none when the hiker
 * chose none), how many tracks the file offered, how many of its waypoints lie on none of them,
 * and how many places and photo markers on the chosen tracks the import's caps left out, each
 * against its own cap.
 */
data class GpxTrackPick(
    val tracks: List<PickedGpxTrack>,
    val offeredTrackCount: Int,
    val waypointsOffTrack: Int,
    val placesPastLimit: Int,
    val photoMarkersPastLimit: Int = 0
) {
    /** The import's outcome once [importedHikes] are kept; an import that kept nothing left nothing out. */
    fun result(importedHikes: List<HikeSummary>): GpxImportResult.Success {
        val keptAny = importedHikes.isNotEmpty()
        return GpxImportResult.Success(
            importedHikes = importedHikes,
            offeredTrackCount = offeredTrackCount,
            waypointsOffTrack = if (keptAny) waypointsOffTrack else 0,
            placesPastLimit = if (keptAny) placesPastLimit else 0,
            photoMarkersPastLimit = if (keptAny) photoMarkersPastLimit else 0
        )
    }
}

/**
 * Decides which tracks of a read GPX file become hikes, and what each is called.
 *
 * A file of one track imports exactly as it always has, and nothing is asked. A file of several
 * asks [GpxTrackChooser] which to keep; each kept track becomes a hike of its own, and an unnamed
 * one is named for the file and its place in it ([HikeTitle.imported]).
 */
object GpxTrackPicker {
    private const val MINIMUM_ROUTE_POINTS = 2

    /**
     * Picks the tracks of [contents] to import. Fails with [GpxImportFailure.TOO_SHORT] when no
     * track has the two points a route needs; such a track is never offered.
     */
    suspend fun pick(
        contents: GpxFileContents,
        fileName: String?,
        chooser: GpxTrackChooser,
        words: HikeTitleWords,
        limits: GpxImportLimits = GpxImportLimits()
    ): GpxParseResult<GpxTrackPick> {
        val offered = GpxFileContents(
            tracks = contents.tracks.filter { it.track.route.size >= MINIMUM_ROUTE_POINTS },
            waypointsOffTrack = contents.waypointsOffTrack
        )
        if (offered.tracks.isEmpty()) return GpxParseResult.Failure(GpxImportFailure.TOO_SHORT)
        val asks = offered.tracks.size > 1
        val chosen = if (asks) {
            val question = question(offered, fileName, words, limits)
            chooser.choose(question).filterTo(LinkedHashSet()) { it in offered.tracks.indices }
        } else {
            setOf(0)
        }
        val ordered = chosen.sorted()
        val kept = offered.keeping(ordered, limits)
        val picked = ordered.zip(kept) { index, track ->
            PickedGpxTrack(title = titleOf(track, fileName, numberOf(offered, index), asks, words), track = track)
        }
        val chosenTracks = ordered.map { offered.tracks[it].track }
        return GpxParseResult.Success(
            GpxTrackPick(
                tracks = picked,
                offeredTrackCount = offered.tracks.size,
                waypointsOffTrack = offered.waypointsOffTrack,
                placesPastLimit = chosenTracks.sumOf { it.places.size } - kept.sumOf { it.places.size },
                photoMarkersPastLimit = chosenTracks.sumOf { it.photos.size } - kept.sumOf { it.photos.size }
            )
        )
    }

    /** What a file of several tracks asks: each track by the title it would get, all of them on offer. */
    fun question(
        contents: GpxFileContents,
        fileName: String?,
        words: HikeTitleWords,
        limits: GpxImportLimits = GpxImportLimits()
    ): GpxTrackChoiceQuestion = GpxTrackChoiceQuestion(
        fileName = fileName,
        tracks = contents.tracks.mapIndexed { index, fileTrack ->
            val track = fileTrack.track
            GpxTrackOption(
                index = index,
                title = titleOf(track, fileName, numberOf(contents, index), isOneOfSeveral = true, words = words),
                distanceMeters = track.distanceMeters,
                pointCount = track.route.size,
                startTimeEpochMillis = track.startTimeEpochMillis,
                placeCount = track.places.size,
                photoCount = track.photos.size
            )
        },
        waypointsOffTrack = contents.waypointsOffTrack,
        maxPlaces = limits.maxPlaces,
        maxPhotos = limits.maxPhotos
    )

    /**
     * The number an unnamed track is called by: its place among the file's tracks as written, so
     * one after an unusable track is not renumbered into that track's place.
     */
    private fun numberOf(contents: GpxFileContents, index: Int): Int =
        contents.tracks[index].numberInFile ?: (index + 1)

    private fun titleOf(
        track: GpxTrack,
        fileName: String?,
        number: Int,
        isOneOfSeveral: Boolean,
        words: HikeTitleWords
    ): String =
        if (isOneOfSeveral) {
            HikeTitle.imported(track.name, fileName, trackNumber = number, words = words)
        } else {
            HikeTitle.imported(track.name, fileName)
        }
}
