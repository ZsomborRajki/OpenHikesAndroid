package app.openhikes.core.common.gpx

import app.openhikes.core.common.BoundedText
import app.openhikes.core.common.TextBound
import app.openhikes.core.common.places.CommonsLicense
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
            name = nonEmpty(words.name) ?: nonEmpty(document.fileWords.name),
            trackDescription = BoundedText.bounded(
                nonEmpty(words.description) ?: nonEmpty(words.comment) ?: nonEmpty(document.fileWords.description),
                TextBound.NOTES
            ),
            author = BoundedText.bounded(document.fileWords.author, TextBound.CREDIT),
            keywords = BoundedText.bounded(document.fileWords.keywords, TextBound.KEYWORDS),
            // The file's own time only for a line with no clock, such as a planned route.
            startTimeEpochMillis = firstTime(segments) ?: document.fileWords.timeEpochMillis,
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
                author = BoundedText.bounded(document.fileWords.author, TextBound.CREDIT),
                keywords = BoundedText.bounded(document.fileWords.keywords, TextBound.KEYWORDS),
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
     * several. The file's own time ([FileWords]) is not it: GPX makes that the moment the file was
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
                name = BoundedText.boundedOrEmpty(GpxWaypointKind.placeName(raw.name, raw.symbol), TextBound.TITLE),
                symbol = GpxWaypointKind.placeSymbol(raw.symbol),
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
        if (!GpxWaypointKind.isPhotograph(raw) || !raw.isTimed) return null
        return GpxPlaceholderFilter.toValidatedPoint(raw)?.let { point ->
            val (author, license) = photoCredit(raw)
            GpxPhotoWaypoint(
                coordinate = point.coordinate,
                capturedAtEpochMillis = raw.timestampEpochMillis,
                authorName = BoundedText.bounded(author, TextBound.CREDIT),
                sourceUrl = raw.firstHttpsLinkHref,
                licenseName = BoundedText.bounded(license, TextBound.CREDIT),
                archiveHref = raw.firstRelativeLinkHref
            )
        }
    }

    /**
     * Only the last dot can introduce a license. OpenHikes writes a source link with a license,
     * but older files can also name a Commons license without a link. Recognize even restricted
     * variants here so archive restore can reject a credit it cannot keep.
     */
    private fun photoCredit(raw: RawGpxPoint): Pair<String?, String?> {
        val note = raw.note.orEmpty().trim()
        return when {
            note.startsWith(CREDIT_LICENSE_PREFIX) -> null to note.removePrefix(CREDIT_LICENSE_PREFIX)
            note.startsWith(CREDIT_AUTHOR_PREFIX) -> {
                val byline = note.removePrefix(CREDIT_AUTHOR_PREFIX)
                val suffix = byline.substringAfterLast(CREDIT_SEPARATOR, "").trim()
                val licensed = suffix.isNotEmpty() &&
                    (raw.firstHttpsLinkHref != null || CommonsLicense.recognizes(suffix))
                if (licensed) byline.substringBeforeLast(CREDIT_SEPARATOR) to suffix else byline to null
            }
            else -> null to null
        }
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
