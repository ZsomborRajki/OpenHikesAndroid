package app.openhikes.core.model

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Geotagged Wikimedia Commons file returned by `list=geosearch`.
 */
data class CommonsPhotoCandidate(val pageId: Int, val coordinate: GeoCoordinate, val title: String? = null)

/**
 * Validated Wikimedia Commons photograph metadata returned by `prop=imageinfo`.
 */
data class CommonsPhotoFile(
    val pageId: Int,
    val thumbnailUrl: String,
    val capturedAtEpochMillis: Long,
    val credit: CommonsPhotoCredit
)

/**
 * Display-ready photograph attached to a community trail preview or a browsed map area: an openly
 * licensed Wikimedia Commons file, or, when [sharedBy] is set, a photo another hiker published.
 *
 * A shared photo has no Commons page, license or source link: its [credit] names the hiker and
 * nothing else, and it is credited as theirs rather than as a licensed file.
 */
data class CommonsTrailPhoto(
    val id: String,
    val pageId: Int,
    val coordinate: GeoCoordinate,
    val capturedAtEpochMillis: Long,
    val thumbnailUrl: String,
    val credit: CommonsPhotoCredit,
    val localFilePath: String? = null,
    val distanceAlongRouteMeters: Double? = null,
    val sharedBy: SharedPhotoAuthor? = null
) {
    /** Whether another hiker published this photo, rather than it coming from Wikimedia Commons. */
    val isShared: Boolean
        get() = sharedBy != null

    /** Where to put this photo on the map, or `null` for a shared photo whose spot did not come with it. */
    val mapCoordinate: GeoCoordinate?
        get() = if (sharedBy?.hasLocation == false) null else coordinate

    /** The license a saved copy keeps: none for a shared photo, which is its author's, not a licensed file. */
    fun toHikePhotoLicense(): HikePhotoLicense? = if (isShared) {
        null
    } else {
        HikePhotoLicense(
            name = credit.license.name,
            url = credit.license.url,
            sourceUrl = credit.license.sourceUrl,
            fileSha1 = credit.license.fileSha1
        )
    }

    companion object {
        fun idForPage(pageId: Int): String = "commons:$pageId"

        /** The credit a photo another hiker shared carries: their name, and no license. */
        fun sharedCredit(name: String): CommonsPhotoCredit = CommonsPhotoCredit(
            author = name.takeIf { it.isNotBlank() },
            license = CommonsPhotoLicense(name = "", sourceUrl = "")
        )
    }
}

/**
 * Single map pin grouping one or more area Wikimedia Commons photographs standing at the same spot.
 */
data class CommonsAreaPhotoGroup(val id: String, val coordinate: GeoCoordinate, val photos: List<CommonsTrailPhoto>) {
    val count: Int
        get() = photos.size

    val cover: CommonsTrailPhoto
        get() = photos.first()
}

/**
 * Shared per-photographer partitioning rule ensuring one uploader cannot monopolize a trail strip
 * or map area while photographs from other contributors exist.
 */
object CommonsAuthorBudget {
    data class Partition<T>(val preferred: List<T>, val heldBack: List<T>)

    fun <T> partition(
        ordered: List<T>,
        limit: Int = CommonsTrailPhotos.PER_AUTHOR_LIMIT,
        author: (T) -> String?
    ): Partition<T> {
        val counts = HashMap<String, Int>()
        val preferred = ArrayList<T>(ordered.size)
        val heldBack = ArrayList<T>()
        for (item in ordered) {
            val name = author(item)?.takeIf { it.isNotBlank() }
            if (name == null) {
                preferred.add(item)
            } else {
                val seen = counts[name] ?: 0
                if (seen < limit) {
                    counts[name] = seen + 1
                    preferred.add(item)
                } else {
                    heldBack.add(item)
                }
            }
        }
        return Partition(preferred = preferred, heldBack = heldBack)
    }
}

/**
 * Selects, spreads, and snaps geotagged Wikimedia Commons photographs along a curated trail route.
 */
object CommonsTrailPhotos {
    const val CORRIDOR_METERS = LibraryPhotoMatcher.MAXIMUM_OFF_ROUTE_METERS
    const val STRETCH_RADIUS_METERS = 1_000.0
    const val MAXIMUM_AREAS = 16
    const val MAXIMUM_RADIUS_METERS = 10_000.0
    const val PHOTO_LIMIT = 12
    const val PER_AUTHOR_LIMIT = 3

    data class Placed(
        val pageId: Int,
        val coordinate: GeoCoordinate,
        val distanceAlongRouteMeters: Double,
        val offRouteMeters: Double
    ) {
        val spot: CommonsPhotoCandidate
            get() = CommonsPhotoCandidate(pageId = pageId, coordinate = coordinate)
    }

    private val closerComparator: Comparator<Placed> =
        compareBy<Placed> { it.offRouteMeters }.thenBy { it.pageId }

    private val walkingComparator: Comparator<Placed> =
        compareBy<Placed> { it.distanceAlongRouteMeters }.thenBy { it.pageId }

    fun areas(route: List<RouteCoordinate>): List<CommunitySearchArea> = TrailPlaceCorridorSearch.areas(
        route = route,
        stretchRadius = STRETCH_RADIUS_METERS,
        margin = CORRIDOR_METERS,
        maximumAreas = MAXIMUM_AREAS,
        ceiling = MAXIMUM_RADIUS_METERS
    ).map { area ->
        CommunitySearchArea(center = area.center, radiusMeters = area.radiusMeters)
    }

    fun placed(candidates: List<CommonsPhotoCandidate>, profile: RouteProfile): List<Placed> {
        val seen = HashSet<Int>(candidates.size)
        return candidates.mapNotNull { candidate ->
            if (!seen.add(candidate.pageId)) {
                null
            } else {
                placeSingle(candidate, profile)
            }
        }
    }

    private fun placeSingle(candidate: CommonsPhotoCandidate, profile: RouteProfile): Placed? {
        val nearest = profile.nearestPoint(candidate.coordinate)?.takeIf { it.offRouteMeters <= CORRIDOR_METERS }
        val pin = nearest?.let { profile.coordinateAt(it.distanceAlongRouteMeters) }
        return if (nearest != null && pin != null) {
            Placed(
                pageId = candidate.pageId,
                coordinate = pin,
                distanceAlongRouteMeters = nearest.distanceAlongRouteMeters,
                offRouteMeters = nearest.offRouteMeters
            )
        } else {
            null
        }
    }

    fun spread(placed: List<Placed>, limit: Int, routeLengthMeters: Double): List<Placed> = when {
        limit <= 0 -> emptyList()
        placed.size <= limit -> placed.sortedWith(walkingComparator)
        else -> spreadAcrossStretches(placed, limit, routeLengthMeters)
    }

    private fun spreadAcrossStretches(placed: List<Placed>, limit: Int, routeLengthMeters: Double): List<Placed> {
        val byStretch = placed.groupBy { stretch(it, limit, routeLengthMeters) }
        val picked = ArrayList<Placed>(limit)
        for (bucket in byStretch.values) {
            bucket.minWithOrNull(closerComparator)?.let(picked::add)
        }
        if (picked.size < limit) {
            val taken = picked.mapTo(HashSet()) { it.pageId }
            val extras = placed.filter { it.pageId !in taken }
                .sortedWith(closerComparator)
                .take(limit - picked.size)
            picked.addAll(extras)
        }
        return picked.sortedWith(walkingComparator)
    }

    fun chosen(
        placed: List<Placed>,
        authors: Map<Int, String>,
        limit: Int = PHOTO_LIMIT,
        routeLengthMeters: Double
    ): List<Placed> {
        val (preferred, heldBack) = CommonsAuthorBudget.partition(
            ordered = placed.sortedWith(closerComparator),
            limit = PER_AUTHOR_LIMIT,
            author = { authors[it.pageId] }
        )
        val first = spread(preferred, limit = limit, routeLengthMeters = routeLengthMeters)
        if (first.size >= limit) return first
        val covered = first.mapTo(HashSet()) { stretch(it, limit, routeLengthMeters) }
        val gaps = heldBack
            .groupBy { stretch(it, limit, routeLengthMeters) }
            .filterKeys { it !in covered }
            .values
            .mapNotNull { it.minWithOrNull(closerComparator) }
            .sortedWith(closerComparator)
            .take(limit - first.size)
        return (first + gaps).sortedWith(walkingComparator)
    }

    private fun stretch(photo: Placed, limit: Int, length: Double): Int {
        val bucketWidth = max(length, 1.0) / limit.toDouble()
        return min(max(floor(photo.distanceAlongRouteMeters / bucketWidth).toInt(), 0), limit - 1)
    }
}

/**
 * Selects and spreads geotagged Wikimedia Commons photographs across a 2D map viewport grid.
 */
object CommonsAreaPhotos {
    const val PHOTO_LIMIT = 16
    const val CLUSTER_DISTANCE_METERS = 15.0

    private const val HALF_FACTOR = 2.0
    private const val CELL_CENTER_OFFSET = 0.5
    private const val MAX_LATITUDE = 90.0

    private data class GridCell(val column: Int, val row: Int)

    private data class LocalOffset(val east: Double, val north: Double, val distance: Double)

    fun asked(area: CommunitySearchArea): CommunitySearchArea {
        val corner = cornerOf(area)
        val radius = if (corner != null) hypot(corner.first, corner.second) else area.radiusMeters
        return area.copy(radiusMeters = min(radius, CommonsTrailPhotos.MAXIMUM_RADIUS_METERS))
    }

    fun spread(
        candidates: List<CommonsPhotoCandidate>,
        area: CommunitySearchArea,
        limit: Int = PHOTO_LIMIT
    ): List<CommonsPhotoCandidate> {
        if (limit <= 0) return emptyList()
        val reach = reachOf(area)
        val seen = HashSet<Int>(candidates.size)
        val inside = candidates.filter { candidate ->
            if (!seen.add(candidate.pageId)) return@filter false
            val offset = offsetOf(candidate, area)
            offset.distance <= area.radiusMeters &&
                abs(offset.east) <= reach.first &&
                abs(offset.north) <= reach.second
        }
        val nearer = nearerMiddleComparator(area)
        return if (inside.size <= limit) {
            inside.sortedWith(nearer)
        } else {
            spreadAcrossGrid(inside, area, limit, reach, nearer)
        }
    }

    private fun spreadAcrossGrid(
        inside: List<CommonsPhotoCandidate>,
        area: CommunitySearchArea,
        limit: Int,
        reach: Pair<Double, Double>,
        nearer: Comparator<CommonsPhotoCandidate>
    ): List<CommonsPhotoCandidate> {
        val side = max(1, ceil(sqrt(limit.toDouble())).toInt())
        val byCell = inside.groupBy { cellOf(it, area, side, reach) }
        val firstPass = byCell.map { (cell, members) ->
            members.minWith(nearerCellCenterComparator(cell, area, side, reach))
        }.sortedWith(nearer).take(limit).toMutableList()
        if (firstPass.size < limit) {
            val taken = firstPass.mapTo(HashSet()) { it.pageId }
            firstPass.addAll(
                inside.filter { it.pageId !in taken }
                    .sortedWith(nearer)
                    .take(limit - firstPass.size)
            )
        }
        return firstPass.sortedWith(nearer)
    }

    fun chosen(
        candidates: List<CommonsPhotoCandidate>,
        authors: Map<Int, String>,
        area: CommunitySearchArea,
        limit: Int = PHOTO_LIMIT
    ): List<CommonsPhotoCandidate> {
        val nearer = nearerMiddleComparator(area)
        val (preferred, heldBack) = CommonsAuthorBudget.partition(
            ordered = candidates.sortedWith(nearer),
            limit = CommonsTrailPhotos.PER_AUTHOR_LIMIT,
            author = { authors[it.pageId] }
        )
        val first = spread(preferred, area = area, limit = limit)
        if (first.size >= limit) return first
        val side = max(1, ceil(sqrt(limit.toDouble())).toInt())
        val reach = reachOf(area)
        val covered = first.mapTo(HashSet()) { cellOf(it, area, side, reach) }
        val gaps = heldBack
            .groupBy { cellOf(it, area, side, reach) }
            .filterKeys { it !in covered }
            .values
            .mapNotNull { it.minWithOrNull(nearer) }
            .sortedWith(nearer)
            .take(limit - first.size)
        return (first + gaps).sortedWith(nearer)
    }

    /**
     * Groups area photographs within [CLUSTER_DISTANCE_METERS] of a group's anchor so overlapping
     * map pins present a clean badge and open a picker grid.
     */
    fun groupNearby(
        photos: List<CommonsTrailPhoto>,
        clusterMeters: Double = CLUSTER_DISTANCE_METERS
    ): List<CommonsAreaPhotoGroup> {
        val groups = ArrayList<MutableList<CommonsTrailPhoto>>()
        for (photo in photos) {
            val match = groups.firstOrNull { group ->
                RouteGeometry.distanceMeters(group.first().coordinate, photo.coordinate) <= clusterMeters
            }
            if (match != null) {
                match.add(photo)
            } else {
                groups.add(mutableListOf(photo))
            }
        }
        return groups.map { members ->
            val first = members.first()
            CommonsAreaPhotoGroup(
                id = if (members.size == 1) first.id else "group:${first.pageId}",
                coordinate = first.coordinate,
                photos = members
            )
        }
    }

    private fun offsetOf(candidate: CommonsPhotoCandidate, area: CommunitySearchArea): LocalOffset {
        val (east, north) = RouteGeometry.localOffset(area.center, candidate.coordinate)
        return LocalOffset(east = east, north = north, distance = hypot(east, north))
    }

    private fun cornerOf(area: CommunitySearchArea): Pair<Double, Double>? {
        val span = area.visibleSpan ?: return null
        val target = GeoCoordinate(
            latitude = (area.center.latitude + span.latitudeDelta / HALF_FACTOR)
                .coerceIn(-MAX_LATITUDE, MAX_LATITUDE),
            longitude = RouteGeometry.normalizedLongitude(area.center.longitude + span.longitudeDelta / HALF_FACTOR)
        )
        return RouteGeometry.localOffset(area.center, target)
    }

    private fun reachOf(area: CommunitySearchArea): Pair<Double, Double> {
        val radius = area.radiusMeters
        val corner = cornerOf(area) ?: return radius to radius
        return min(abs(corner.first), radius) to min(abs(corner.second), radius)
    }

    private fun cellOf(
        candidate: CommonsPhotoCandidate,
        area: CommunitySearchArea,
        side: Int,
        reach: Pair<Double, Double>
    ): GridCell {
        val offset = offsetOf(candidate, area)
        fun index(meters: Double, half: Double): Int {
            val width = HALF_FACTOR * max(half, 1.0) / side.toDouble()
            return min(max(floor((meters + half) / width).toInt(), 0), side - 1)
        }
        return GridCell(
            column = index(offset.east, reach.first),
            row = index(offset.north, reach.second)
        )
    }

    private fun nearerMiddleComparator(area: CommunitySearchArea): Comparator<CommonsPhotoCandidate> =
        Comparator { lhs, rhs ->
            val left = offsetOf(lhs, area).distance
            val right = offsetOf(rhs, area).distance
            val cmp = left.compareTo(right)
            if (cmp != 0) cmp else lhs.pageId.compareTo(rhs.pageId)
        }

    private fun nearerCellCenterComparator(
        cell: GridCell,
        area: CommunitySearchArea,
        side: Int,
        reach: Pair<Double, Double>
    ): Comparator<CommonsPhotoCandidate> {
        val widthEast = HALF_FACTOR * max(reach.first, 1.0) / side.toDouble()
        val widthNorth = HALF_FACTOR * max(reach.second, 1.0) / side.toDouble()
        val midEast = -reach.first + (cell.column + CELL_CENTER_OFFSET) * widthEast
        val midNorth = -reach.second + (cell.row + CELL_CENTER_OFFSET) * widthNorth
        return Comparator { lhs, rhs ->
            val leftOffset = offsetOf(lhs, area)
            val rightOffset = offsetOf(rhs, area)
            val leftDist = hypot(leftOffset.east - midEast, leftOffset.north - midNorth)
            val rightDist = hypot(rightOffset.east - midEast, rightOffset.north - midNorth)
            val cmp = leftDist.compareTo(rightDist)
            if (cmp != 0) cmp else lhs.pageId.compareTo(rhs.pageId)
        }
    }
}
