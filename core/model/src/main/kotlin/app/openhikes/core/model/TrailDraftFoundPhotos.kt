package app.openhikes.core.model

/**
 * The Wikimedia Commons photos *Search This Area* found near a Trail Maker drawing, with the
 * *Photos* chip on: which are worth showing, which are new, how many are kept, which stand at one
 * spot, and which the line passes and a save copies into the hike.
 *
 * A planning tool is better for pictures: whether the lake is worth the detour is a question a
 * photo answers and a pin does not. Each photo is a place a stop can go, at the spot the camera
 * stood. They are held beside the drawing rather than in it, as on iOS: nothing about them is
 * written with the stored draft, so a process that is killed comes back without them and the pill
 * brings them back, rather than asking Commons again by itself.
 */
object TrailDraftFoundPhotos {
    /**
     * How many photos the maker keeps across searches, newest search first: about three searches'
     * worth ([CommonsAreaPhotos.PHOTO_LIMIT] each). Each pin decodes a small thumbnail, so the map
     * stays light however long a hiker keeps searching.
     */
    const val MAXIMUM_HELD = 48

    /** The middle of the Gulf of Guinea: where a camera with no position writes one. */
    private val NULL_ISLAND = GeoCoordinate(latitude = 0.0, longitude = 0.0)

    /**
     * Whether [photo] can be shown and credited: its file is on this device, it stands somewhere
     * real, and Commons gave the license and the file page every reuse must name. An author is not
     * needed: a credit with no author says so by leaving it out ([CommonsPhotoCredit]).
     */
    fun isUsable(photo: CommonsTrailPhoto): Boolean = !photo.localFilePath.isNullOrBlank() &&
        photo.coordinate != NULL_ISLAND &&
        photo.credit.license.name.isNotBlank() &&
        photo.credit.license.sourceUrl.isNotBlank()

    /**
     * The usable photos in [found] that [held] does not have yet, each once (by Commons page), in
     * the order Commons gave them.
     */
    fun unknown(held: List<CommonsTrailPhoto>, found: List<CommonsTrailPhoto>): List<CommonsTrailPhoto> {
        val pages = held.mapTo(HashSet()) { it.pageId }
        return found.filter { photo -> isUsable(photo) && pages.add(photo.pageId) }
    }

    /**
     * [held] with [added] after it, at most [limit]: the oldest go first, so the area the hiker just
     * searched always shows.
     */
    fun kept(
        held: List<CommonsTrailPhoto>,
        added: List<CommonsTrailPhoto>,
        limit: Int = MAXIMUM_HELD
    ): List<CommonsTrailPhoto> = (held + added).takeLast(limit)

    /**
     * One pin per spot: photos taken within [CommonsAreaPhotos.CLUSTER_DISTANCE_METERS] of each
     * other share a pin with a count, whose card pages through them, rather than stacking pins no
     * finger can tell apart.
     */
    fun spots(photos: List<CommonsTrailPhoto>): List<CommonsAreaPhotoGroup> = CommonsAreaPhotos.groupNearby(photos)

    /**
     * The photos [route] passes, as a save keeps them: within [CommonsTrailPhotos.CORRIDOR_METERS]
     * of the line, each pinned onto it and carrying its distance along it, in walking order. The
     * rule a curated trail's photos follow, so a photo saved from either reads the same on the
     * hike; the summit across the valley is not a picture of this walk. [checkActive] can end the
     * work between two photos; see [CommonsTrailPhotos.placed].
     */
    fun onTheLine(
        photos: List<CommonsTrailPhoto>,
        route: List<RouteCoordinate>,
        checkActive: () -> Unit = {}
    ): List<CommonsTrailPhoto> {
        if (route.size < 2 || photos.isEmpty()) return emptyList()
        val byPage = photos.associateBy { it.pageId }
        val candidates = photos.map { CommonsPhotoCandidate(pageId = it.pageId, coordinate = it.coordinate) }
        return CommonsTrailPhotos.placed(candidates, RouteProfile.from(route), checkActive)
            .sortedWith(compareBy<CommonsTrailPhotos.Placed> { it.distanceAlongRouteMeters }.thenBy { it.pageId })
            .mapNotNull { placed ->
                byPage[placed.pageId]?.copy(
                    coordinate = placed.coordinate,
                    distanceAlongRouteMeters = placed.distanceAlongRouteMeters
                )
            }
    }
}
