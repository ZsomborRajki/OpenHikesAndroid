package app.openhikes.core.model

/**
 * What a hike another hiker published carries beyond what every listing has: who published it,
 * the record behind it, and when it was walked and published.
 *
 * [authorId] is the account that sent the hike, which a reviewer copies onto the listing when
 * publishing it. It is what blocking keys on, never [authorName], which is whatever the hiker
 * typed and may be empty.
 */
data class CommunityPublication(
    val submissionId: String,
    val authorId: String,
    val authorName: String,
    val hikeDateEpochMillis: Long? = null,
    val photoCount: Int = 0,
    val publishedAtEpochMillis: Long? = null
)

/**
 * Who shared a photo that came from another hiker rather than from Wikimedia Commons: the author
 * of a published hike, or of a set of photos a reviewer added to a trail ([contributionId]).
 *
 * [hasLocation] is false for a photo whose pin did not come with it. Such a photo still opens in
 * the viewer, and is never put on the map at a spot it was not taken at.
 */
data class SharedPhotoAuthor(
    val authorId: String,
    val name: String,
    val listingId: String,
    val contributionId: String? = null,
    val hasLocation: Boolean = true
)

/**
 * Why the public database of published hikes gave no answer: no connection or Data Saver
 * ([OFFLINE]), asked to wait ([THROTTLED]), the app's read-only token refused, or an answer
 * asking for a sign-in this app never starts ([REFUSED]), or anything else ([UNAVAILABLE]).
 */
enum class PublishedHikeOutage {
    OFFLINE,
    THROTTLED,
    REFUSED,
    UNAVAILABLE
}

/** What the public database said about the published hikes near a place. */
sealed interface PublishedListingsAnswer {
    /** The hikes, nearest first; none is an answer too. */
    data class Listings(val listings: List<CommunityListing>) : PublishedListingsAnswer

    data class Failed(val outage: PublishedHikeOutage) : PublishedListingsAnswer
}

/** What opening a published hike came to. */
sealed interface PublishedHikeAnswer {
    data class Loaded(val contents: PublishedHikeContents) : PublishedHikeAnswer

    /**
     * Taken down, unpublished or deleted since the list was fetched, or its route is not one the
     * app can draw: in every case there is nothing to open, and the list is out of date.
     */
    data object Gone : PublishedHikeAnswer

    data class Failed(val outage: PublishedHikeOutage) : PublishedHikeAnswer
}

/**
 * A published hike as it opens: its full route, the notes its author wrote, and its photos in
 * the order they were published. A photo that did not download has no local file.
 */
data class PublishedHikeContents(
    val route: List<RouteCoordinate>,
    val notes: String? = null,
    val photos: List<CommonsTrailPhoto> = emptyList()
)

/** What the public database said about the photos other hikers added to a trail. */
sealed interface ContributedPhotosAnswer {
    data class Photos(val photos: List<CommonsTrailPhoto>) : ContributedPhotosAnswer

    data class Failed(val outage: PublishedHikeOutage) : ContributedPhotosAnswer
}

/**
 * A hiker whose published hikes and photos this device no longer shows. Kept on this device only,
 * keyed on [authorId]; [name] is what they called themselves when they were blocked, kept so the
 * block can be found and undone.
 */
data class BlockedHiker(val authorId: String, val name: String, val blockedAtEpochMillis: Long)

/**
 * How many pages of published records one question may cost, and what is kept of them.
 *
 * Every page is asked for with the full limit. A page's records by a blocked hiker are dropped
 * before they count, so blocking someone costs a hiker none of their page, and when no one is
 * blocked one request is all a page costs. Another page is asked for only while the server has
 * more, the page is not full yet, and fewer than [MAXIMUM_REQUESTS] have been made.
 */
class CommunityPageBudget<Row>(
    private val limit: Int,
    private val excludedAuthorIds: Set<String>,
    private val authorId: (Row) -> String?
) {
    private val kept = ArrayList<Row>()

    var requestsMade: Int = 0
        private set

    /** Takes one page in; answers whether to ask for the next. */
    fun accept(page: List<Row>, hasMore: Boolean): Boolean {
        requestsMade += 1
        if (excludedAuthorIds.isEmpty()) {
            kept += page
        } else {
            page.filterTo(kept) { row -> authorId(row)?.let { it !in excludedAuthorIds } ?: true }
        }
        return hasMore && kept.size < limit && requestsMade < MAXIMUM_REQUESTS
    }

    val results: List<Row>
        get() = if (kept.size <= limit) kept.toList() else kept.subList(0, limit).toList()

    companion object {
        const val MAXIMUM_REQUESTS = 4
    }
}

/**
 * How the two halves of the community list become one page, as the iOS app merges them.
 *
 * The page's limit is spent on published hikes first, and only the room they leave is filled from
 * the curated trails, so a hike somebody published never loses its place to a waymarked route.
 * One half failing is not the page failing: whatever arrived is listed, and the curated half's
 * outage is noted beside it. Only when nothing arrived from either is the page a failure, and then
 * the published half's failure is the one reported. The rows are then ordered nearest first to the
 * searched center across both halves, so the list reads as one answer.
 */
object CommunityNearbyMerge {
    fun merged(
        published: PublishedListingsAnswer,
        curated: CuratedTrailOutcome,
        limit: Int,
        center: GeoCoordinate
    ): CommunityNearbyAnswer {
        val publishedRows = (published as? PublishedListingsAnswer.Listings)?.listings.orEmpty().take(limit)
        val room = (limit - publishedRows.size).coerceAtLeast(0)
        val curatedRows = (curated as? CuratedTrailOutcome.Trails)?.trails.orEmpty().take(room).map { it.toListing() }
        val rows = publishedRows + curatedRows
        if (rows.isEmpty()) return emptyAnswer(published, curated)
        val notice = if (room > 0 && curated is CuratedTrailOutcome.Trails) {
            curatedNotice(curated)
        } else if (room > 0 && curated is CuratedTrailOutcome.Failed) {
            CuratedTrailNotice.fromOutage(curated.outage, partial = false)
        } else {
            null
        }
        return CommunityNearbyAnswer(listings = nearestFirst(rows, center), notice = notice)
    }

    /** [rows] by distance from [center] to each one's start; rows at the same distance keep their order. */
    fun nearestFirst(rows: List<CommunityListing>, center: GeoCoordinate): List<CommunityListing> =
        rows.sortedBy { RouteGeometry.distanceMeters(center, it.trailhead) }

    private fun emptyAnswer(published: PublishedListingsAnswer, curated: CuratedTrailOutcome): CommunityNearbyAnswer =
        when {
            published is PublishedListingsAnswer.Failed -> {
                val outage = when (published.outage) {
                    PublishedHikeOutage.OFFLINE -> CuratedTrailOutage.OFFLINE
                    PublishedHikeOutage.THROTTLED,
                    PublishedHikeOutage.REFUSED,
                    PublishedHikeOutage.UNAVAILABLE -> CuratedTrailOutage.UNAVAILABLE
                }
                CommunityNearbyAnswer(
                    listings = emptyList(),
                    notice = CuratedTrailNotice.fromOutage(outage, partial = false),
                    failureOutage = outage
                )
            }
            curated is CuratedTrailOutcome.Failed -> CommunityNearbyAnswer(
                listings = emptyList(),
                notice = CuratedTrailNotice.fromOutage(curated.outage, partial = false),
                failureOutage = curated.outage
            )
            curated is CuratedTrailOutcome.Trails && !curated.isComplete && curated.outage != null ->
                CommunityNearbyAnswer(
                    listings = emptyList(),
                    notice = CuratedTrailNotice.fromOutage(curated.outage, partial = true)
                )
            else -> CommunityNearbyAnswer(listings = emptyList(), notice = CuratedTrailNotice.NoTrails)
        }

    private fun curatedNotice(curated: CuratedTrailOutcome.Trails): CuratedTrailNotice? {
        val outage = curated.outage
        return when {
            !curated.isComplete && outage != null -> CuratedTrailNotice.fromOutage(outage, partial = true)
            else -> null
        }
    }
}
