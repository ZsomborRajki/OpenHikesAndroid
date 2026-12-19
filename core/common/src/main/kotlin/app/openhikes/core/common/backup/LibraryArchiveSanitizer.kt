package app.openhikes.core.common.backup

import app.openhikes.core.common.BoundedText
import app.openhikes.core.common.HikeTitle
import app.openhikes.core.common.HikeTitleWords
import app.openhikes.core.common.TextBound
import app.openhikes.core.model.HikePhotoLicense
import app.openhikes.core.model.PhotoMatchEvidence
import app.openhikes.core.model.RouteAssembly
import app.openhikes.core.model.RouteBorder
import app.openhikes.core.model.RouteBoundary
import app.openhikes.core.model.RouteEdit
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.RouteLinePattern
import app.openhikes.core.model.RouteStyleUpdate
import app.openhikes.core.model.RouteTint
import app.openhikes.core.model.TrailPlaceFact
import app.openhikes.core.model.TrailPlaceOsm
import app.openhikes.core.model.TrailWalkEndReason

/**
 * Validation for [ArchivedHike] records read from an untrusted backup, applying the bounds GPX
 * import applies to a track: titles and notes are cut on grapheme boundaries, coordinates must be
 * on Earth, numbers must be finite, and route, place, walk, and photo counts are capped.
 */
object LibraryArchiveSanitizer {
    /**
     * Ids name files and rows, so they stay short and filename-safe and can never be `.` or `..`.
     * `:` is allowed because places from OpenStreetMap are keyed `<hikeId>:osm-<type>-<id>`.
     */
    private val SAFE_ID = Regex("^[A-Za-z0-9][A-Za-z0-9._:-]{0,255}$")
    private val HEX_COLOR = Regex("^#[0-9A-Fa-f]{6}([0-9A-Fa-f]{2})?$")
    private val PHOTO_EXTENSIONS = setOf("jpeg", "jpg", "png", "webp", "heic", "gif")
    private const val MAX_BREAKDOWN_ENTRIES = 64
    private const val MAX_BREAKDOWN_KEY_CHARACTERS = 64
    private const val MAX_SYMBOL_CHARACTERS = 64
    private const val MAX_COVERED_INTERVALS = 20_000

    fun isSafeId(id: String): Boolean = SAFE_ID.matches(id)

    fun withinItemLimits(hike: ArchivedHike, limits: LibraryArchiveLimits): Boolean =
        maxOf(hike.route.size, hike.originalRoute.size, hike.rawRoute.size) <= limits.maxRoutePoints &&
            hike.places.size <= limits.maxPlacesPerHike &&
            hike.walks.size <= limits.maxWalksPerHike &&
            hike.photos.size <= limits.maxPhotosPerHike &&
            hike.pendingCommunityPhotos.size <= limits.maxPhotosPerHike

    /**
     * [hike] with every field brought within bounds, or `null` when the record cannot be restored:
     * its id is unsafe, or it carries more route points, places, walks, or photos than [limits] allow.
     * Route points and places off the globe are dropped, as GPX import drops them. A record without
     * a title takes [words]' restored-hike title, in the language of the restore.
     */
    fun sanitize(hike: ArchivedHike, limits: LibraryArchiveLimits, words: HikeTitleWords): ArchivedHike? {
        if (!isSafeId(hike.id) || !withinItemLimits(hike, limits)) return null
        val places = hike.places.mapNotNull(::sanitizePlace)
        val placeIds = places.mapTo(HashSet()) { it.id }
        val sanitizedRoute = sanitizeRoute(hike.route)
        val sanitizedOriginalRoute = sanitizeRoute(hike.originalRoute)
        val sanitizedRawRoute = sanitizeRoute(hike.rawRoute)
        val routeDropped = sanitizedRoute.size != hike.route.size
        val anyRouteDropped = routeDropped ||
            sanitizedOriginalRoute.size != hike.originalRoute.size ||
            sanitizedRawRoute.size != hike.rawRoute.size
        val distanceMeters = if (routeDropped) {
            RouteGeometry.routeLengthMeters(sanitizedRoute.map(ArchivedRoutePoint::toRouteCoordinate))
        } else {
            nonNegative(hike.distanceMeters) ?: 0.0
        }
        val routeEdit = if (anyRouteDropped) {
            null
        } else {
            hike.routeEdit?.takeIf { raw ->
                val decoded = LibraryArchiveCodec.decodeRouteEdit(raw) ?: return@takeIf false
                isRouteEditCoherent(decoded, sanitizedRoute, sanitizedOriginalRoute, sanitizedRawRoute)
            }
        }
        return hike.copy(
            title = HikeTitle.bounded(hike.title) ?: words.restoredHike(),
            customName = HikeTitle.bounded(hike.customName),
            distanceMeters = distanceMeters,
            durationSeconds = nonNegative(hike.durationSeconds),
            style = sanitizeStyle(hike.style),
            trackDescription = BoundedText.bounded(hike.trackDescription, TextBound.NOTES),
            author = BoundedText.bounded(hike.author, TextBound.CREDIT),
            keywords = BoundedText.bounded(hike.keywords, TextBound.KEYWORDS),
            importedFromListingId = reference(hike.importedFromListingId),
            routeEdit = routeEdit,
            surfaceMetersByCategory = sanitizeBreakdown(hike.surfaceMetersByCategory),
            difficultyMetersByGrade = sanitizeBreakdown(hike.difficultyMetersByGrade),
            route = sanitizedRoute,
            originalRoute = sanitizedOriginalRoute,
            rawRoute = sanitizedRawRoute,
            places = places,
            walks = hike.walks.map(::sanitizeWalk),
            photos = hike.photos.map { photo -> sanitizePhoto(photo, placeIds) },
            pendingCommunityPhotos = hike.pendingCommunityPhotos
                .mapNotNull(::sanitizePendingCommunityPhoto)
                .distinctBy { it.commonsId }
        )
    }

    /**
     * A photo a community import still owes: kept only with a usable id and a spot on the globe.
     * Its download URL is checked again by the Commons client before anything is fetched.
     */
    private fun sanitizePendingCommunityPhoto(photo: ArchivedPendingCommunityPhoto): ArchivedPendingCommunityPhoto? {
        val usable = isOnGlobe(photo.latitude, photo.longitude) &&
            reference(photo.commonsId) != null &&
            reference(photo.thumbnailUrl) != null &&
            photo.creditJson.length <= MAX_REFERENCE_CHARACTERS
        return if (usable) {
            photo.copy(distanceAlongRouteMeters = nonNegative(photo.distanceAlongRouteMeters))
        } else {
            null
        }
    }

    /**
     * Drops off-globe points while carrying any [RouteBoundary.PAUSED] marker forward onto the next
     * usable point so a dropped break never bridges a transfer into a walked leg.
     */
    private fun sanitizeRoute(points: List<ArchivedRoutePoint>): List<ArchivedRoutePoint> {
        val result = ArrayList<ArchivedRoutePoint>(points.size)
        var pendingBreak = false
        for (point in points) {
            if (isOnGlobe(point.latitude, point.longitude)) {
                val boundary = if (pendingBreak) RouteBoundary.PAUSED else point.boundary
                pendingBreak = false
                result.add(
                    point.copy(
                        elevationMeters = point.elevationMeters?.takeIf { it.isFinite() },
                        boundary = boundary
                    )
                )
            } else if (result.isNotEmpty() && point.boundary == RouteBoundary.PAUSED) {
                pendingBreak = true
            }
        }
        return result
    }

    private fun isRouteEditCoherent(
        edit: RouteEdit,
        route: List<ArchivedRoutePoint>,
        originalRoute: List<ArchivedRoutePoint>,
        rawRoute: List<ArchivedRoutePoint>
    ): Boolean {
        val assembly = edit.assembly
        return when {
            edit.original != null && originalRoute.isEmpty() -> false
            assembly == null -> true
            else -> {
                val savedSize = if (originalRoute.isNotEmpty()) originalRoute.size else route.size
                val piecesValid = assembly.pieces.all { piece ->
                    when (piece) {
                        is RouteAssembly.Piece.Kept -> piece.range.isValidFor(savedSize)
                        is RouteAssembly.Piece.Check -> true
                    }
                }
                val checksValid = assembly.checks.all { check ->
                    check.savedRange.isValidFor(savedSize) && check.rawRange.isValidFor(rawRoute.size)
                }
                piecesValid && checksValid
            }
        }
    }

    private fun sanitizeStyle(style: ArchivedRouteStyle): ArchivedRouteStyle = ArchivedRouteStyle(
        tintHex = style.tintHex.takeIf(HEX_COLOR::matches) ?: RouteTint.DEFAULT_HEX,
        borderHex = style.borderHex.takeIf { it == RouteBorder.NONE_HEX || HEX_COLOR.matches(it) }
            ?: RouteBorder.NONE_HEX,
        widthDp = style.widthDp.takeIf { it.isFinite() }
            ?.coerceIn(RouteStyleUpdate.MIN_ROUTE_WIDTH_DP, RouteStyleUpdate.MAX_ROUTE_WIDTH_DP)
            ?: ArchivedRouteStyle().widthDp,
        linePattern = RouteLinePattern.fromStoredId(style.linePattern).id
    )

    private fun sanitizeBreakdown(meters: Map<String, Double>): Map<String, Double> = meters.entries
        .filter { (key, value) -> key.isNotBlank() && key.length <= MAX_BREAKDOWN_KEY_CHARACTERS && value > 0.0 }
        .filter { it.value.isFinite() }
        .take(MAX_BREAKDOWN_ENTRIES)
        .associate { it.key to it.value }

    private fun sanitizePlace(place: ArchivedPlace): ArchivedPlace? = if (isOnGlobe(place.latitude, place.longitude)) {
        place.copy(
            elevationMeters = place.elevationMeters?.takeIf { it.isFinite() },
            name = BoundedText.boundedOrEmpty(place.name, TextBound.TITLE),
            symbol = place.symbol?.takeIf { it.isNotBlank() && it.length <= MAX_SYMBOL_CHARACTERS },
            note = BoundedText.boundedOrEmpty(place.note, TextBound.NOTES),
            osm = place.osm?.let(
                LibraryArchiveCodec::decodeOsm
            )?.let(::sanitizeOsm)?.let(LibraryArchiveCodec::encodeOsm)
        )
    } else {
        null
    }

    private fun sanitizeWalk(walk: ArchivedWalk): ArchivedWalk = walk.copy(
        distanceMeters = nonNegative(walk.distanceMeters) ?: 0.0,
        durationSeconds = nonNegative(walk.durationSeconds) ?: 0.0,
        coveredIntervals = walk.coveredIntervals.filter { it.isFinite() }.take(MAX_COVERED_INTERVALS),
        furthestDistanceMeters = nonNegative(walk.furthestDistanceMeters) ?: 0.0,
        routeDistanceMeters = nonNegative(walk.routeDistanceMeters) ?: 0.0,
        endReason = (TrailWalkEndReason.fromStoredId(walk.endReason) ?: TrailWalkEndReason.ENDED).storedId,
        routeRevision = reference(walk.routeRevision)
    )

    private fun sanitizePhoto(photo: ArchivedPhoto, placeIds: Set<String>): ArchivedPhoto {
        val hasCoordinate = photo.latitude != null &&
            photo.longitude != null &&
            isOnGlobe(photo.latitude, photo.longitude)
        return photo.copy(
            pathExtension = photo.pathExtension.lowercase().takeIf { it in PHOTO_EXTENSIONS } ?: "jpeg",
            latitude = photo.latitude.takeIf { hasCoordinate },
            longitude = photo.longitude.takeIf { hasCoordinate },
            matchEvidence = PhotoMatchEvidence.fromStoredId(photo.matchEvidence)?.storedId,
            importedFromListingId = reference(photo.importedFromListingId),
            importedAuthorName = BoundedText.bounded(photo.importedAuthorName, TextBound.CREDIT),
            placeId = photo.placeId?.takeIf { it in placeIds },
            license = photo.license?.let(::sanitizeLicense),
            file = photo.file?.takeUnless { photo.isPlaceOnly }?.let(LibraryArchiveReader::relativePath)
        )
    }
}

private fun sanitizeOsm(osm: TrailPlaceOsm): TrailPlaceOsm? =
    if (osm.elementType in TrailPlaceOsm.ELEMENT_TYPES && osm.elementId > 0L) {
        TrailPlaceOsm(
            elementType = osm.elementType,
            elementId = osm.elementId,
            facts = osm.facts.mapNotNull { fact ->
                BoundedText.bounded(fact.value, TextBound.KEYWORDS)?.let { TrailPlaceFact(fact.kind, it) }
            },
            wikidata = TrailPlaceOsm.wikidataItem(osm.wikidata)
        )
    } else {
        null
    }

private fun sanitizeLicense(license: HikePhotoLicense): HikePhotoLicense? {
    val name = BoundedText.bounded(license.name, TextBound.CREDIT)
    val sourceUrl = reference(license.sourceUrl)
    return if (name != null && sourceUrl != null) {
        HikePhotoLicense(
            name = name,
            url = reference(license.url),
            sourceUrl = sourceUrl,
            fileSha1 = reference(license.fileSha1)
        )
    } else {
        null
    }
}

private fun isOnGlobe(latitude: Double, longitude: Double): Boolean = latitude.isFinite() &&
    longitude.isFinite() &&
    latitude in -MAX_LATITUDE..MAX_LATITUDE &&
    longitude in -MAX_LONGITUDE..MAX_LONGITUDE

private fun nonNegative(value: Double?): Double? = value?.takeIf { it.isFinite() && it >= 0.0 }

/** Ids and URLs pointing outside the hike: kept verbatim when short and non-blank. */
private fun reference(value: String?): String? =
    value?.takeIf { it.isNotBlank() && it.length <= MAX_REFERENCE_CHARACTERS }

private const val MAX_LATITUDE = 90.0
private const val MAX_LONGITUDE = 180.0
private const val MAX_REFERENCE_CHARACTERS = 2_048
