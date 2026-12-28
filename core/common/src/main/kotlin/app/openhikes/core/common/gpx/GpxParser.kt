package app.openhikes.core.common.gpx

import app.openhikes.core.model.GpxFileContents
import app.openhikes.core.model.GpxFileTrack
import app.openhikes.core.model.GpxImportFailure
import app.openhikes.core.model.GpxImportLimits
import app.openhikes.core.model.GpxTrack
import app.openhikes.core.model.PlausibleElevation
import app.openhikes.core.model.PlausibleTimestamp
import app.openhikes.core.model.RouteCoordinate
import java.io.ByteArrayInputStream
import java.io.StringReader
import javax.xml.XMLConstants
import javax.xml.parsers.SAXParserFactory
import org.xml.sax.EntityResolver
import org.xml.sax.InputSource

/**
 * Outcome of parsing a GPX document into domain tracks.
 */
sealed interface GpxParseResult<out T> {
    data class Success<T>(val value: T) : GpxParseResult<T>

    data class Failure(val reason: GpxImportFailure) : GpxParseResult<Nothing>
}

/**
 * Pure-JVM SAX-based parser of GPX 1.1 and 1.0 matching OpenHikes's iOS import guarantees:
 * bounded file/point/track/place limits, `<trkseg>` pause boundaries, placeholder filtering,
 * and grapheme-safe metadata bounding.
 *
 * A time no person can have walked at is read as missing ([PlausibleTimestamp]). `nowEpochMillis` is
 * the caller's clock, which this object never reads: every import passes it, and a caller that does
 * not leaves times still to come as the file has them.
 */
object GpxParser {
    private const val MINIMUM_LINE_POINTS = 2

    /**
     * Every track of the file, each with the places and photo markers one import of all of them
     * keeps. See [parseContents] for the file before any cap is spent.
     */
    fun parseAll(
        bytes: ByteArray,
        limits: GpxImportLimits = GpxImportLimits(),
        nowEpochMillis: Long = Long.MAX_VALUE
    ): GpxParseResult<List<GpxTrack>> = when (val result = parseContents(bytes, limits, nowEpochMillis)) {
        is GpxParseResult.Failure -> result
        is GpxParseResult.Success -> GpxParseResult.Success(
            result.value.keeping(result.value.tracks.indices.toList(), limits)
        )
    }

    /**
     * A standalone GPX import treats all-zero track heights as missing. Archives use the
     * regular parser to round-trip the exported heights, including sea-level elevations.
     */
    fun parseContentsForImport(bytes: ByteArray, nowEpochMillis: Long): GpxParseResult<GpxFileContents> =
        when (val parsed = parseContents(bytes, nowEpochMillis = nowEpochMillis)) {
            is GpxParseResult.Failure -> parsed
            is GpxParseResult.Success -> GpxParseResult.Success(
                parsed.value.copy(
                    tracks = parsed.value.tracks.map { fileTrack ->
                        val route = fileTrack.track.route
                        val cleaned = PlausibleElevation.clearingPlaceholderZeros(
                            route,
                            RouteCoordinate::elevationMeters
                        ) { it.copy(elevationMeters = null) }
                        if (cleaned === route) {
                            fileTrack
                        } else {
                            fileTrack.copy(track = fileTrack.track.copy(route = cleaned))
                        }
                    }
                )
            )
        }

    /**
     * The file as an import reads it, before the hiker chooses any of its tracks: each track with
     * every place and photo marker along it, uncapped, and how many waypoints lie on none of them.
     */
    fun parseContents(
        bytes: ByteArray,
        limits: GpxImportLimits = GpxImportLimits(),
        nowEpochMillis: Long = Long.MAX_VALUE
    ): GpxParseResult<GpxFileContents> {
        val failureReason = when {
            bytes.isEmpty() -> GpxImportFailure.UNREADABLE
            bytes.size > limits.maxFileSizeBytes -> GpxImportFailure.TOO_LARGE
            else -> null
        }
        if (failureReason != null) {
            return GpxParseResult.Failure(failureReason)
        }

        val handler = GpxSaxHandler(maximumPointCount = limits.maxPointCount, nowEpochMillis = nowEpochMillis)
        val parseOutcome = runCatching {
            val saxParser = createSafeSaxFactory().newSAXParser()
            val reader = saxParser.xmlReader
            reader.entityResolver = EntityResolver { _, _ -> InputSource(StringReader("")) }
            reader.contentHandler = handler
            reader.parse(InputSource(ByteArrayInputStream(bytes)))
        }
        return parseOutcome.fold(
            onSuccess = { extractTracks(handler.document, limits) },
            onFailure = { cause ->
                val failure = if (cause is PointLimitExceededException) {
                    GpxImportFailure.TOO_LARGE
                } else {
                    GpxImportFailure.UNREADABLE
                }
                GpxParseResult.Failure(failure)
            }
        )
    }

    private fun extractTracks(document: ParsedGpxDocument, limits: GpxImportLimits): GpxParseResult<GpxFileContents> {
        val hasGeometryOfItsOwn = document.trackSegments.any { it.points.isNotEmpty() } ||
            document.routeSegments.any { it.points.isNotEmpty() }
        val tracks = cleanedContainers(document.trackSegments, isRecordedTrack = true)
        val (containers, wordsMap) = when {
            !hasGeometryOfItsOwn -> {
                val waypoints = listOf(ParsedSegment(0, document.waypoints))
                cleanedContainers(waypoints, isRecordedTrack = false) to document.trackWords
            }
            tracks.any(::hasLine) -> tracks to document.trackWords
            else -> {
                val routes = cleanedContainers(document.routeSegments, isRecordedTrack = false)
                // Keep lone points when neither source has a line so the picker can report TOO_SHORT.
                if (tracks.isEmpty() || routes.any(::hasLine)) {
                    routes to document.routeWords
                } else {
                    tracks to document.trackWords
                }
            }
        }
        val grouped = withoutStrayPoints(containers)
        return when {
            grouped.isEmpty() -> GpxParseResult.Failure(GpxImportFailure.NO_USABLE_POINTS)
            grouped.size > limits.maxTrackCount -> GpxParseResult.Failure(GpxImportFailure.TOO_LARGE)
            else -> buildContents(document, wordsMap, grouped, hasGeometryOfItsOwn, limits)
        }
    }

    private fun cleanedContainers(
        segments: List<ParsedSegment>,
        isRecordedTrack: Boolean
    ): List<Pair<Int, List<List<ValidatedGpxPoint>>>> {
        val usableSegments = segments.mapNotNull { segment ->
            val validated = segment.points.mapNotNull(GpxPlaceholderFilter::toValidatedPoint)
            val cleaned = GpxPlaceholderFilter.dropPlaceholders(validated, isRecordedTrack)
            if (cleaned.isEmpty()) null else segment.containerIndex to cleaned
        }
        return GpxTrackAssembler.groupSegmentsByContainer(usableSegments)
    }

    private fun hasLine(container: Pair<Int, List<List<ValidatedGpxPoint>>>): Boolean =
        container.second.any { it.size >= MINIMUM_LINE_POINTS }

    private fun buildContents(
        document: ParsedGpxDocument,
        wordsMap: Map<Int, ContainerWords>,
        grouped: List<Pair<Int, List<List<ValidatedGpxPoint>>>>,
        hasGeometryOfItsOwn: Boolean,
        limits: GpxImportLimits
    ): GpxParseResult<GpxFileContents> {
        val parsedPlaces = if (hasGeometryOfItsOwn) {
            document.waypoints.mapNotNull(GpxTrackAssembler::parsePlace)
        } else {
            emptyList()
        }
        val parsedPhotos = if (hasGeometryOfItsOwn) {
            document.waypoints.mapNotNull(GpxTrackAssembler::parsePhoto)
        } else {
            emptyList()
        }
        if (limits.rejectExcessWaypoints &&
            (parsedPlaces.size > limits.maxPlaces || parsedPhotos.size > limits.maxPhotos)
        ) {
            return GpxParseResult.Failure(GpxImportFailure.TOO_LARGE)
        }
        val contents = if (grouped.size == 1) {
            val (containerIndex, segments) = grouped.first()
            val track = GpxTrackAssembler.buildSingleTrack(
                document = document,
                words = wordsMap[containerIndex] ?: ContainerWords(),
                segments = segments,
                places = parsedPlaces,
                photos = parsedPhotos
            )
            GpxFileContents(tracks = listOf(GpxFileTrack(track)))
        } else {
            GpxTrackAssembler.buildSplitTracks(
                document = document,
                wordsMap = wordsMap,
                containers = grouped,
                places = parsedPlaces,
                photos = parsedPhotos
            )
        }
        return GpxParseResult.Success(contents)
    }

    /**
     * Leaves out a container of a single point beside one with a line, which some devices write:
     * the file is then a lone track, keeping the file's own words and every place, rather than
     * a split that asks about a track that could never become a hike.
     */
    private fun withoutStrayPoints(
        containers: List<Pair<Int, List<List<ValidatedGpxPoint>>>>
    ): List<Pair<Int, List<List<ValidatedGpxPoint>>>> {
        fun pointCount(container: Pair<Int, List<List<ValidatedGpxPoint>>>) = container.second.sumOf { it.size }
        val hasLine = containers.any { pointCount(it) >= MINIMUM_LINE_POINTS }
        return if (hasLine) containers.filter { pointCount(it) >= MINIMUM_LINE_POINTS } else containers
    }

    private fun createSafeSaxFactory(): SAXParserFactory {
        val factory = SAXParserFactory.newInstance()
        factory.isNamespaceAware = true
        runCatching { factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true) }
        runCatching { factory.setFeature("http://xml.org/sax/features/external-general-entities", false) }
        runCatching { factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        runCatching { factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
        return factory
    }
}
