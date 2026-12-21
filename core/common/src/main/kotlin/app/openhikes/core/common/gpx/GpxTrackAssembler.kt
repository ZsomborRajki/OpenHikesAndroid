package app.openhikes.core.common.gpx

import app.openhikes.core.common.BoundedText
import app.openhikes.core.common.TextBound
import app.openhikes.core.model.GpxFileContents
import app.openhikes.core.model.GpxFileTrack
import app.openhikes.core.model.GpxPhotoWaypoint
import app.openhikes.core.model.GpxTrack
import app.openhikes.core.model.GpxWaypoint
import app.openhikes.core.model.RouteBoundary
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.TrailPlaceOsm

internal object GpxTrackAssembler {
    private const val CREDIT_AUTHOR_PREFIX = "Photo by "
    private const val CREDIT_LICENSE_PREFIX = "Photo · "
    private const val CREDIT_SEPARATOR = " · "

    fun buildSingleTrack(
        document: ParsedGpxDocument,
        words: ContainerWords,
        segments: List<List<ValidatedGpxPoint>>,
        places: List<GpxWaypoint>,
        photos: List<GpxPhotoWaypoint> = emptyList()
    ): GpxTrack {
        val route = buildRoute(segments)
        return GpxTrack(
            name = nonEmpty(words.name) ?: nonEmpty(document.metadataName),
            trackDescription = BoundedText.bounded(
                nonEmpty(words.description) ?: nonEmpty(words.comment) ?: nonEmpty(document.metadataDescription),
                TextBound.NOTES
            ),
            author = BoundedText.bounded(document.metadataAuthor, TextBound.CREDIT),
            keywords = BoundedText.bounded(document.metadataKeywords, TextBound.KEYWORDS),
            // The file's own time only for a line with no clock, such as a planned route.
            startTimeEpochMillis = firstTime(segments) ?: document.metadataTimeEpochMillis,
            route = route,
            distanceMeters = RouteGeometry.routeLengthMeters(route),
            places = places,
            photos = photos
        )
    }

    /**
     * One track per container, each with its own words and start. The file's loose waypoints go to
     * the track they lie along, uncapped, each remembering where it stands in the file; one that
     * lies along none is counted in [GpxFileContents.waypointsOffTrack] and left out.
     */
    fun buildSplitTracks(
        document: ParsedGpxDocument,
        wordsMap: Map<Int, ContainerWords>,
        containers: List<Pair<Int, List<List<ValidatedGpxPoint>>>>,
        places: List<GpxWaypoint>,
        photos: List<GpxPhotoWaypoint> = emptyList()
    ): GpxFileContents {
        val routes = containers.map { (_, segments) -> buildRoute(segments) }
        val placeOffsets = GpxWaypointSpatialIndex.assignIndices(places.map { it.coordinate }, routes)
        val photoOffsets = GpxWaypointSpatialIndex.assignIndices(photos.map { it.coordinate }, routes)
        val tracks = containers.mapIndexed { index, (containerIndex, segments) ->
            val words = wordsMap[containerIndex] ?: ContainerWords()
            val route = routes[index]
            val track = GpxTrack(
                name = nonEmpty(words.name),
                trackDescription = BoundedText.bounded(
                    nonEmpty(words.description) ?: nonEmpty(words.comment),
                    TextBound.NOTES
                ),
                author = BoundedText.bounded(document.metadataAuthor, TextBound.CREDIT),
                keywords = BoundedText.bounded(document.metadataKeywords, TextBound.KEYWORDS),
                startTimeEpochMillis = firstTime(segments),
                route = route,
                distanceMeters = RouteGeometry.routeLengthMeters(route),
                places = placeOffsets[index].map { places[it] },
                photos = photoOffsets[index].map { photos[it] }
            )
            GpxFileTrack(
                track = track,
                placeOffsets = placeOffsets[index],
                photoOffsets = photoOffsets[index],
                numberInFile = containerIndex + 1
            )
        }
        val placed = placeOffsets.sumOf { it.size } + photoOffsets.sumOf { it.size }
        return GpxFileContents(tracks = tracks, waypointsOffTrack = places.size + photos.size - placed)
    }

    /**
     * When a timed track began, and so its hike's date, whether it is alone in its file or one of
     * several. The file's `<metadata>` time is not it: GPX makes that the moment the file was
     * written, which put a New Year's Eve walk exported in June in June, while the History and
     * Totals, which read the line's first time, had it in December.
     */
    private fun firstTime(segments: List<List<ValidatedGpxPoint>>): Long? =
        segments.asSequence().flatten().firstNotNullOfOrNull { it.timestampEpochMillis }

    fun groupSegmentsByContainer(
        usableSegments: List<Pair<Int, List<ValidatedGpxPoint>>>
    ): List<Pair<Int, List<List<ValidatedGpxPoint>>>> {
        val grouped = ArrayList<Pair<Int, MutableList<List<ValidatedGpxPoint>>>>()
        for ((containerIndex, points) in usableSegments) {
            val last = grouped.lastOrNull()
            if (last != null && last.first == containerIndex) {
                last.second.add(points)
            } else {
                grouped.add(containerIndex to mutableListOf(points))
            }
        }
        return grouped
    }

    fun parsePlace(raw: RawGpxPoint): GpxWaypoint? {
        val point = if (!GpxWaypointKind.isPhotograph(raw)) GpxPlaceholderFilter.toValidatedPoint(raw) else null
        return point?.let { validated ->
            GpxWaypoint(
                coordinate = validated.coordinate,
                elevationMeters = validated.elevationMeters,
                name = BoundedText.boundedOrEmpty(raw.name, TextBound.TITLE),
                symbol = raw.symbol?.trim()?.takeIf { it.isNotEmpty() },
                note = BoundedText.boundedOrEmpty(raw.note, TextBound.NOTES),
                osm = TrailPlaceOsm.fromUrl(raw.linkHref)
            )
        }
    }

    /**
     * A photo marker needs a time in the file. One a camera with an unset clock wrote is read as
     * missing but keeps the marker, since the file still says where the photo was taken, whose it
     * is, and in a hike archive which picture it is.
     */
    fun parsePhoto(raw: RawGpxPoint): GpxPhotoWaypoint? {
        val isTimed = raw.timestampEpochMillis != null || raw.hasImplausibleTime
        if (!GpxWaypointKind.isPhotograph(raw) || !isTimed) return null
        return GpxPlaceholderFilter.toValidatedPoint(raw)?.let { point ->
            GpxPhotoWaypoint(
                coordinate = point.coordinate,
                capturedAtEpochMillis = raw.timestampEpochMillis,
                authorName = extractPhotoAuthor(raw.note),
                sourceUrl = raw.firstHttpsLinkHref,
                licenseName = extractPhotoLicense(raw.note),
                archiveHref = raw.firstRelativeLinkHref
            )
        }
    }

    private fun extractPhotoAuthor(note: String?): String? {
        val trimmed = note?.trim()?.takeIf { it.startsWith(CREDIT_AUTHOR_PREFIX) }
        return trimmed?.let {
            BoundedText.bounded(
                it.removePrefix(CREDIT_AUTHOR_PREFIX).substringBefore(CREDIT_SEPARATOR).trim(),
                TextBound.CREDIT
            )
        }
    }

    /** The license a credit line (`Photo by <author> · <license>` or `Photo · <license>`) names, if any. */
    private fun extractPhotoLicense(note: String?): String? {
        val trimmed = note?.trim()?.takeIf { credit ->
            val isCredit = credit.startsWith(CREDIT_AUTHOR_PREFIX) ||
                credit.startsWith(CREDIT_LICENSE_PREFIX)
            isCredit && credit.contains(CREDIT_SEPARATOR)
        }
        return trimmed?.let { BoundedText.bounded(it.substringAfterLast(CREDIT_SEPARATOR).trim(), TextBound.CREDIT) }
    }

    private fun buildRoute(segments: List<List<ValidatedGpxPoint>>): List<RouteCoordinate> {
        val total = segments.sumOf { it.size }
        val result = ArrayList<RouteCoordinate>(total)
        segments.forEachIndexed { segIndex, segment ->
            segment.forEachIndexed { ptIndex, pt ->
                result.add(
                    RouteCoordinate(
                        latitude = pt.coordinate.latitude,
                        longitude = pt.coordinate.longitude,
                        elevationMeters = pt.elevationMeters,
                        timestampEpochMillis = pt.timestampEpochMillis,
                        boundary = if (segIndex > 0 && ptIndex == 0) RouteBoundary.PAUSED else null
                    )
                )
            }
        }
        return result
    }

    private fun nonEmpty(value: String?): String? = value?.trim()?.takeIf { it.isNotEmpty() }
}
