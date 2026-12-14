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
    private const val PHOTOGRAPH_MARKER = "Photo"
    private const val CREDIT_AUTHOR_PREFIX = "Photo by "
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
            startTimeEpochMillis = document.metadataTimeEpochMillis
                ?: segments.asSequence().flatten().firstOrNull { it.timestampEpochMillis != null }
                    ?.timestampEpochMillis,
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
                startTimeEpochMillis = segments.asSequence().flatten()
                    .firstOrNull { it.timestampEpochMillis != null }?.timestampEpochMillis,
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
        val point = if (!isPhotographMarker(raw)) GpxPlaceholderFilter.toValidatedPoint(raw) else null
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

    fun parsePhoto(raw: RawGpxPoint): GpxPhotoWaypoint? {
        val timestamp = raw.timestampEpochMillis
        if (!isPhotographMarker(raw) || timestamp == null) return null
        return GpxPlaceholderFilter.toValidatedPoint(raw)?.let { point ->
            GpxPhotoWaypoint(
                coordinate = point.coordinate,
                capturedAtEpochMillis = timestamp,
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
                credit.startsWith(PHOTOGRAPH_MARKER + CREDIT_SEPARATOR)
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

    private fun isPhotographMarker(raw: RawGpxPoint): Boolean =
        raw.symbol.equals(PHOTOGRAPH_MARKER, ignoreCase = true) ||
            raw.name.equals(PHOTOGRAPH_MARKER, ignoreCase = true)

    private fun nonEmpty(value: String?): String? = value?.trim()?.takeIf { it.isNotEmpty() }
}
