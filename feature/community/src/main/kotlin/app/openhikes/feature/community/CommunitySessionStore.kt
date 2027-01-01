package app.openhikes.feature.community

import android.content.Context
import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.data.CommunityStagingManager
import app.openhikes.core.data.StopPlaceSearchSource
import app.openhikes.core.map.CommunityMapInteractionHandler
import app.openhikes.core.map.CommunityMapNavigationEvent
import app.openhikes.core.map.CommunityOverlayState
import app.openhikes.core.map.MapCameraTracker
import app.openhikes.core.map.MapCommonsPhotoPinItem
import app.openhikes.core.map.MapCommunityOverlay
import app.openhikes.core.map.MapCommunityPinItem
import app.openhikes.core.map.MapCommunityRouteItem
import app.openhikes.core.map.MapCommunitySearchPillState
import app.openhikes.core.model.CommonsAreaPhotoGroup
import app.openhikes.core.model.CommonsAreaPhotos
import app.openhikes.core.model.CommonsPhotoSource
import app.openhikes.core.model.CommonsTrailPhoto
import app.openhikes.core.model.CommunityHandOrder
import app.openhikes.core.model.CommunityListing
import app.openhikes.core.model.CommunityMapRegion
import app.openhikes.core.model.CommunityQueryAction
import app.openhikes.core.model.CommunityQueryPolicy
import app.openhikes.core.model.CommunitySearchArea
import app.openhikes.core.model.CuratedTrailNotice
import app.openhikes.core.model.CuratedTrailOutage
import app.openhikes.core.model.CuratedTrailOutcome
import app.openhikes.core.model.CuratedTrailSource
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeLineSketch
import app.openhikes.core.model.HikeLineSketchCache
import app.openhikes.core.model.LibraryLineOutline
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.WeatherSubject
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Lifecycle phase of the Community browse area search.
 */
enum class CommunityBrowsePhase {
    IDLE,
    LOADING,
    REFRESHING,
    LOADED,
    FAILED
}

/**
 * Shared snapshot of the current *Community trails* session.
 */
data class CommunityBrowseSnapshot(
    val isBrowsing: Boolean = false,
    val phase: CommunityBrowsePhase = CommunityBrowsePhase.IDLE,
    val listings: List<CommunityListing> = emptyList(),
    val searchedArea: CommunitySearchArea? = null,
    val areaName: String? = null,
    val isZoomTooWide: Boolean = false,
    val notice: CuratedTrailNotice? = null,
    val failureOutage: CuratedTrailOutage? = null,
    val areaPhotos: List<CommonsTrailPhoto> = emptyList(),
    val areaPhotoGroups: List<CommonsAreaPhotoGroup> = emptyList()
)

/**
 * Process-scoped Community browse & preview session store.
 *
 * Bridges the *Community trails* list, preview screens, photo viewers, and live map overlays so
 * rotations, sheet/side-panel switches, and gallery pushes never lose loaded routes or photos.
 */
@Singleton
@Suppress("LongParameterList", "TooManyFunctions")
class CommunitySessionStore @Inject constructor(
    @ApplicationContext private val context: Context,
    private val curatedTrailSource: CuratedTrailSource,
    private val commonsPhotoSource: CommonsPhotoSource,
    private val stopPlaceSearchSource: StopPlaceSearchSource,
    private val stagingManager: CommunityStagingManager,
    private val mapCameraTracker: MapCameraTracker,
    private val communityOverlayState: CommunityOverlayState,
    @ApplicationScope private val applicationScope: CoroutineScope,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher
) {
    private val snapshotFlow = MutableStateFlow(CommunityBrowseSnapshot())
    private val previewPhotosByOwnerFlow = MutableStateFlow<Map<String, List<CommonsTrailPhoto>>>(emptyMap())
    private val overlayRefreshFlow = MutableStateFlow(0L)
    private val handOrderFlow = MutableStateFlow(CommunityHandOrder.None)
    private val isReorderingFlow = MutableStateFlow(false)
    private val searchGeneration = AtomicLong(0L)

    // Serializes each search generation check with the snapshot write it guards, so a superseded
    // search that passed its check can never land after a newer search or a stop.
    private val publicationLock = Any()

    @Volatile
    private var activePreview: CommunityListing? = null

    @Volatile
    private var importedHikesByListingId: Map<String, HikeId> = emptyMap()

    @Volatile
    private var areaStagingDir: File? = null

    /** The area the snapshot's photos are of. Written under [publicationLock], with the photos. */
    private var areaPhotosArea: CommunitySearchArea? = null

    @Volatile
    private var lastAttemptedArea: CommunitySearchArea? = null

    // These jobs are started and cancelled under publicationLock, because the opening search starts
    // off the main thread.
    private var openingSearchJob: Job? = null
    private var searchJob: Job? = null
    private var areaPhotosJob: Job? = null
    private var areaNameJob: Job? = null

    private val titleSearchController = CommunityTitleSearchController(
        curatedTrailSource = curatedTrailSource,
        areaProvider = mapCameraTracker::currentTitleSearchArea,
        scope = applicationScope
    )

    val snapshot: StateFlow<CommunityBrowseSnapshot> = snapshotFlow.asStateFlow()
    val matchingListings: StateFlow<List<CommunityListing>> = titleSearchController.matchingListings
    val previewPhotosByOwner: StateFlow<Map<String, List<CommonsTrailPhoto>>> = previewPhotosByOwnerFlow.asStateFlow()

    /**
     * Where the hiker has moved nearby rows by hand ([CommunityHandOrder]). Held here, beside the
     * results it orders, so it outlives the list leaving the screen for a preview, a rotation or a
     * resize; in memory only, so the next launch starts from the search's order again. It orders
     * the list alone: the map's routes and pins are drawn from [snapshot] as the search gave them.
     */
    val handOrder: StateFlow<CommunityHandOrder> = handOrderFlow.asStateFlow()

    /** Whether the nearby list shows its Move up and Move down controls. */
    val isReordering: StateFlow<Boolean> = isReorderingFlow.asStateFlow()

    private val rowLineSketches = HikeLineSketchCache.forRoutes<String>()

    /**
     * The line each listed trail's row leads with, keyed by listing id: the nearby listings' and
     * the title search's, fitted from the route each listing carries.
     *
     * Fitted here, where the listings are held, once per listing and off the main thread, never by
     * a row. A listing a new answer still holds keeps its line without being fitted again, and
     * results a newer search replaces stop being fitted between one line and the next. A listing
     * with no line (found by name only, or its route refused) has no entry, so its row keeps its
     * stand-in symbol.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    val rowLines: StateFlow<Map<String, HikeLineSketch>> = combine(
        // Compared by instance: a snapshot copied for its phase or photos keeps the same list.
        snapshotFlow.map { it.listings }.distinctUntilChanged { old, new -> old === new },
        titleSearchController.matchingListings
    ) { nearby, matches -> routesByListing(nearby + matches) }
        .mapLatest { routes ->
            val job = currentCoroutineContext().job
            rowLineSketches.sketches(routes) { job.ensureActive() }
        }
        .flowOn(defaultDispatcher)
        .stateIn(
            scope = applicationScope,
            started = SharingStarted.WhileSubscribed(ROW_LINES_STOP_TIMEOUT_MILLIS),
            initialValue = emptyMap()
        )

    private val mapInteractionHandler = object : CommunityMapInteractionHandler {
        override fun onTapCommunityPin(listingId: String) {
            openListingFromMap(listingId)
        }

        override fun onTapCommunityRoute(listingId: String) {
            openListingFromMap(listingId)
        }

        override fun onTapAreaPhotoPin(groupId: String) {
            val group = snapshotFlow.value.areaPhotoGroups.firstOrNull { it.id == groupId } ?: return
            if (group.count <= 1) {
                communityOverlayState.emitNavigation { token ->
                    CommunityMapNavigationEvent.OpenCommonsPhoto(token = token, photoId = group.cover.id)
                }
            } else {
                communityOverlayState.emitNavigation { token ->
                    CommunityMapNavigationEvent.OpenCommonsPhotoGroup(token = token, groupId = group.id)
                }
            }
        }

        override fun onTapSearchThisArea() {
            searchCurrentRegion()
        }

        override fun onDismissNotice() {
            dismissNotice()
        }
    }

    init {
        applicationScope.launch {
            mapCameraTracker.canSearchCommunityArea.collect {
                updateZoomEligibility()
            }
        }
        applicationScope.launch {
            overlayRefreshFlow.collectLatest { version ->
                if (version == 0L) return@collectLatest
                val current = snapshotFlow.value
                val preview = activePreview
                val importedIds = importedHikesByListingId
                if (!current.isBrowsing && preview == null) {
                    communityOverlayState.clear()
                } else {
                    val overlay = withContext(defaultDispatcher) {
                        buildOverlay(current, preview, importedIds)
                    }
                    if (snapshotFlow.value.isBrowsing || activePreview != null) {
                        communityOverlayState.setOverlay(overlay, mapInteractionHandler)
                    }
                }
            }
        }
    }

    fun updateImportedHikes(imported: Map<String, HikeId>) {
        if (importedHikesByListingId == imported) return
        importedHikesByListingId = imported
        if (snapshotFlow.value.isBrowsing) {
            publishOverlay()
        }
    }

    fun startBrowsing() = synchronized(publicationLock) {
        val region = mapCameraTracker.currentCommunityRegion()
        val current = snapshotFlow.value
        val tooWide = CommunityQueryPolicy.searchArea(region) == null
        snapshotFlow.update { it.copy(isBrowsing = true, isZoomTooWide = tooWide) }
        publishOverlay()
        // A search already under way (such as Trails nearby on a looked-up place) is what browsing
        // opens on; starting another for the camera would cancel it.
        val isSearching =
            current.phase == CommunityBrowsePhase.LOADING || current.phase == CommunityBrowsePhase.REFRESHING
        val action = if (isSearching) {
            CommunityQueryAction.Stay
        } else {
            CommunityQueryPolicy.onBrowseOpened(region, current.searchedArea)
        }
        when (action) {
            is CommunityQueryAction.Fetch -> fetchArea(action.area)
            CommunityQueryAction.ZoomIn -> {
                snapshotFlow.update { it.copy(isZoomTooWide = true) }
                publishOverlay()
                oweOpeningSearch()
            }
            CommunityQueryAction.Stay -> Unit
        }
    }

    /**
     * Opening the list asked for one search, which the map was zoomed out too far to run: runs it
     * once the map is narrow enough. Any search uses it up, however it ends, and closing the list
     * withdraws it, so a camera that moves on never starts another.
     *
     * The camera reports every frame of a pinch, and the first narrow enough one shows an area the
     * hiker is still zooming past, so the zoom has to rest first. The zoom alone: a map that follows
     * the hiker may never rest.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun oweOpeningSearch() {
        val owedSince = searchGeneration.get()
        openingSearchJob?.cancel()
        openingSearchJob = applicationScope.launch {
            val area = combine(
                mapCameraTracker.cameraState.map { it.zoom },
                mapCameraTracker.canSearchCommunityArea,
                ::Pair
            )
                .distinctUntilChanged()
                .mapLatest { (_, canSearch) ->
                    if (canSearch) {
                        delay(ZOOM_REST_MILLIS)
                        CommunityQueryPolicy.searchArea(mapCameraTracker.currentCommunityRegion())
                    } else {
                        null
                    }
                }
                .filterNotNull()
                .first()
            synchronized(publicationLock) {
                // A search or a stop since then has used it up or withdrawn it.
                if (searchGeneration.get() == owedSince) fetchArea(area)
            }
        }
    }

    /**
     * Puts the list away, and cancels a search whose trails have not been answered. Once they have,
     * the requests for the area's photos and name run on: the list opens again on the trails it
     * holds, so nothing would ask for either again.
     */
    fun stopBrowsing() {
        isReorderingFlow.value = false
        synchronized(publicationLock) {
            if (snapshotFlow.value.phase != CommunityBrowsePhase.LOADED) {
                searchGeneration.incrementAndGet()
                openingSearchJob?.cancel()
                searchJob?.cancel()
                areaPhotosJob?.cancel()
                areaNameJob?.cancel()
            }
            snapshotFlow.update { current ->
                current.copy(
                    isBrowsing = false,
                    phase = if (current.searchedArea != null) {
                        CommunityBrowsePhase.LOADED
                    } else {
                        CommunityBrowsePhase.IDLE
                    },
                    notice = current.notice?.takeIf { it is CuratedTrailNotice.Incomplete }
                        ?.let { CuratedTrailNotice.Incomplete(CuratedTrailOutage.UNAVAILABLE) }
                )
            }
        }
        communityOverlayState.clear()
    }

    fun updateZoomEligibility(region: CommunityMapRegion = mapCameraTracker.currentCommunityRegion()) =
        synchronized(publicationLock) { applyZoomEligibility(region) }

    private fun applyZoomEligibility(region: CommunityMapRegion) {
        val current = snapshotFlow.value
        if (!current.isBrowsing) return
        val tooWide = CommunityQueryPolicy.searchArea(region) == null
        // Until the opening search starts, "no hikes here" would be about an area nobody asked about.
        if (!tooWide && openingSearchJob?.isActive == true) return
        if (current.isZoomTooWide != tooWide) {
            snapshotFlow.update { it.copy(isZoomTooWide = tooWide) }
            publishOverlay()
        }
    }

    fun searchCurrentRegion() {
        val region = mapCameraTracker.currentCommunityRegion()
        when (val action = CommunityQueryPolicy.onSearchThisArea(region)) {
            is CommunityQueryAction.Fetch -> fetchArea(action.area)
            CommunityQueryAction.ZoomIn -> {
                snapshotFlow.update { it.copy(isZoomTooWide = true) }
                publishOverlay()
            }
            CommunityQueryAction.Stay -> Unit
        }
    }

    /**
     * Searches for trails around [center] at the map's current zoom, replacing whatever area was
     * searched before: what *Trails nearby* on a looked-up place asks for, even when community
     * trails were already listed somewhere else. Zoomed out too far for an area search, it falls
     * back to the 25–50 km circle a typed trail search uses.
     */
    fun searchAround(center: GeoCoordinate) {
        // Keep the viewport span, but its projected bounds would override the selected place.
        val region = mapCameraTracker.currentCommunityRegion().copy(center = center, bounds = null)
        fetchArea(CommunityQueryPolicy.searchArea(region) ?: CommunityQueryPolicy.titleSearchArea(region))
    }

    fun retrySearch() {
        val target = lastAttemptedArea ?: snapshotFlow.value.searchedArea
        if (target != null) {
            fetchArea(target)
        } else {
            searchCurrentRegion()
        }
    }

    fun enterReorderMode() {
        isReorderingFlow.value = true
    }

    fun exitReorderMode() {
        isReorderingFlow.value = false
    }

    /**
     * Moves [listingId] [offset] rows within the nearby list as it is shown now, against the
     * listings held at the tap, so a refresh that arrived first is what the move applies to.
     *
     * Applied at once on the caller's thread rather than launched: a nearby answer is a page of
     * rows, cheap to sort, and a launched move could land after the next tap's, so two quick moves
     * would come out in either order and the buttons would read an order a tap had already left.
     */
    fun moveListing(listingId: String, offset: Int) {
        handOrderFlow.update { order ->
            order.moving(order.arranged(snapshotFlow.value.listings), listingId, offset)
        }
    }

    fun dismissNotice() {
        snapshotFlow.update { it.copy(notice = null) }
        publishOverlay()
    }

    fun scheduleTitleSearch(query: String) {
        titleSearchController.schedule(query)
    }

    fun searchTitlesNow(query: String) {
        titleSearchController.searchNow(query)
    }

    fun clearTitleSearch() {
        titleSearchController.clear()
    }

    fun listingById(listingId: String): CommunityListing? =
        snapshotFlow.value.listings.firstOrNull { it.id == listingId }
            ?: titleSearchController.listingById(listingId)

    fun areaPhotoById(photoId: String): CommonsTrailPhoto? =
        snapshotFlow.value.areaPhotos.firstOrNull { it.id == photoId }

    fun areaPhotoGroupById(groupId: String): CommonsAreaPhotoGroup? =
        snapshotFlow.value.areaPhotoGroups.firstOrNull { it.id == groupId }

    fun photosForOwner(ownerKey: String): List<CommonsTrailPhoto> = if (ownerKey == AREA_OWNER_KEY) {
        snapshotFlow.value.areaPhotos
    } else {
        previewPhotosByOwnerFlow.value[ownerKey].orEmpty()
    }

    fun setPreviewActive(listing: CommunityListing) {
        activePreview = listing
        publishOverlay()
    }

    /**
     * Replaces a listed-only row in the current browse snapshot once opening or retrying its
     * preview obtains the actual route line, keeping the row's position in the list.
     */
    fun updateResolvedListing(listing: CommunityListing) {
        if (!listing.hasRoute) return
        var changed = false
        snapshotFlow.update { current ->
            val updated = current.listings.map { existing ->
                if (existing.id == listing.id && !existing.hasRoute) {
                    changed = true
                    listing
                } else {
                    existing
                }
            }
            if (changed) current.copy(listings = updated) else current
        }
        if (changed && snapshotFlow.value.isBrowsing) {
            publishOverlay()
        }
    }

    /**
     * Stops offering a listed-only row once its preview hears from Overpass that the relation has
     * no drawable line: its browse row, pin and name match go, while a row with a route stays.
     */
    fun dropListedOnlyListing(listingId: String) {
        var changed = false
        snapshotFlow.update { current ->
            val kept = current.listings.filterNot { it.id == listingId && !it.hasRoute }
            changed = kept.size != current.listings.size
            if (changed) current.copy(listings = kept) else current
        }
        titleSearchController.dropListedOnly(listingId)
        if (changed && snapshotFlow.value.isBrowsing) {
            publishOverlay()
        }
    }

    fun setPreviewPhotos(listingId: String, photos: List<CommonsTrailPhoto>) {
        previewPhotosByOwnerFlow.update { it + (listingId to photos) }
    }

    fun clearPreviewIfActive(listingId: String) {
        previewPhotosByOwnerFlow.update { it - listingId }
        if (activePreview?.id == listingId) {
            activePreview = null
            if (snapshotFlow.value.isBrowsing) {
                publishOverlay()
            } else {
                communityOverlayState.clear()
            }
        }
    }

    suspend fun ensureUsableAreaPhoto(photo: CommonsTrailPhoto): CommonsTrailPhoto? {
        val path = photo.localFilePath
        if (path != null && File(path).isFile) return photo
        val dir = areaStagingDir ?: stagingManager.createVisitDirectory("area").also { areaStagingDir = it }
        return commonsPhotoSource.downloadPhoto(photo, dir.absolutePath)
    }

    private fun openListingFromMap(listingId: String) {
        val savedHikeId = importedHikesByListingId[listingId]
        if (savedHikeId != null) {
            communityOverlayState.emitNavigation { token ->
                CommunityMapNavigationEvent.OpenSavedHike(token = token, hikeId = savedHikeId)
            }
        } else {
            communityOverlayState.emitNavigation { token ->
                CommunityMapNavigationEvent.OpenPreview(token = token, listingId = listingId)
            }
        }
    }

    private fun fetchArea(area: CommunitySearchArea) = synchronized(publicationLock) {
        val generation = searchGeneration.incrementAndGet()
        lastAttemptedArea = area
        openingSearchJob?.cancel()
        searchJob?.cancel()
        areaPhotosJob?.cancel()
        areaNameJob?.cancel()
        val hasExisting = snapshotFlow.value.listings.isNotEmpty()
        snapshotFlow.update {
            it.copy(
                phase = if (hasExisting) CommunityBrowsePhase.REFRESHING else CommunityBrowsePhase.LOADING,
                isZoomTooWide = false,
                notice = null,
                failureOutage = null
            )
        }
        publishOverlay()
        val limit = CommunityQueryPolicy.resultLimit(area)
        // This request owns its name until its rows are displayed. Both jobs use publicationLock.
        var pendingName: String? = null
        searchJob = applicationScope.launch {
            val outcome = curatedTrailSource.trails(area, limit)
            val applied = synchronized(publicationLock) {
                (searchGeneration.get() == generation).also { current ->
                    if (current) applyTrailOutcome(area, outcome, pendingName)
                }
            }
            if (applied && snapshotFlow.value.isBrowsing) {
                publishOverlay()
            }
        }
        areaNameJob = applicationScope.launch {
            val resolvedName = runCatching { stopPlaceSearchSource.reverseName(area.center) }
                .onFailure { error -> if (error is CancellationException) throw error }
                .getOrNull()
                ?.takeIf { it.isNotBlank() }
            synchronized(publicationLock) {
                if (searchGeneration.get() == generation) {
                    pendingName = resolvedName
                    snapshotFlow.update { current ->
                        if (current.phase == CommunityBrowsePhase.LOADED && current.searchedArea == area) {
                            current.copy(areaName = resolvedName)
                        } else {
                            current
                        }
                    }
                }
            }
        }
        fetchAreaCommonsPhotos(area, generation)
    }

    /**
     * Asks for [area]'s photos, and shows them once they would not stand beside another area's
     * trails: with trails already listed they wait for [area]'s own, and go if those fail.
     */
    private fun fetchAreaCommonsPhotos(area: CommunitySearchArea, generation: Long) {
        areaPhotosJob = applicationScope.launch {
            val nextDir = stagingManager.createVisitDirectory("area")
            var previousDir: File? = null
            var published = false
            try {
                val photos = runCatching {
                    commonsPhotoSource.photosInArea(area, nextDir.absolutePath)
                }.onFailure { error -> if (error is CancellationException) throw error }
                    .getOrDefault(emptyList())
                val sorted = photos.sortedWith(
                    compareByDescending<CommonsTrailPhoto> { it.capturedAtEpochMillis }.thenBy { it.pageId }
                )
                val groups = CommonsAreaPhotos.groupNearby(sorted)
                snapshotFlow.first { it.phase == CommunityBrowsePhase.FAILED || it.canShowPhotosOf(area) }
                synchronized(publicationLock) {
                    if (searchGeneration.get() == generation && snapshotFlow.value.canShowPhotosOf(area)) {
                        previousDir = areaStagingDir
                        areaStagingDir = nextDir
                        areaPhotosArea = area
                        snapshotFlow.update { it.copy(areaPhotos = sorted, areaPhotoGroups = groups) }
                        published = true
                    }
                }
                if (published && snapshotFlow.value.isBrowsing) publishOverlay()
            } finally {
                (if (published) previousDir else nextDir)?.let { stagingManager.deleteDirectory(it) }
            }
        }
    }

    private fun CommunityBrowseSnapshot.canShowPhotosOf(area: CommunitySearchArea): Boolean =
        searchedArea == null || searchedArea == area

    private fun applyTrailOutcome(area: CommunitySearchArea, outcome: CuratedTrailOutcome, name: String?) {
        when (outcome) {
            is CuratedTrailOutcome.Trails -> {
                val listings = outcome.trails.map { it.toListing() }
                val partialOutage = outcome.outage
                val notice = when {
                    !outcome.isComplete && partialOutage != null ->
                        CuratedTrailNotice.fromOutage(partialOutage, partial = true)
                    listings.isEmpty() -> CuratedTrailNotice.NoTrails
                    else -> null
                }
                // The last area's photos go with its trails. Their files stay until the new area's
                // photos replace them, because a viewer may still be open on one.
                val keepsPhotos = areaPhotosArea == area
                snapshotFlow.update { current ->
                    current.copy(
                        phase = CommunityBrowsePhase.LOADED,
                        listings = listings,
                        searchedArea = area,
                        areaName = name,
                        areaPhotos = if (keepsPhotos) current.areaPhotos else emptyList(),
                        areaPhotoGroups = if (keepsPhotos) current.areaPhotoGroups else emptyList(),
                        notice = notice,
                        failureOutage = null
                    )
                }
            }
            is CuratedTrailOutcome.Failed -> {
                val notice = CuratedTrailNotice.fromOutage(outcome.outage, partial = false)
                snapshotFlow.update { current ->
                    current.copy(
                        phase = CommunityBrowsePhase.FAILED,
                        notice = notice,
                        failureOutage = outcome.outage
                    )
                }
            }
        }
    }

    private fun publishOverlay() {
        overlayRefreshFlow.update { it + 1L }
    }

    private fun buildOverlay(
        current: CommunityBrowseSnapshot,
        preview: CommunityListing?,
        importedIds: Map<String, HikeId>
    ): MapCommunityOverlay {
        val routes = buildOverlayRoutes(current.listings, preview?.id, preview?.route.orEmpty())
        val pins = current.listings.mapNotNull { listing ->
            val coordinate = listing.pinCoordinate ?: return@mapNotNull null
            MapCommunityPinItem(
                listingId = listing.id,
                title = listing.title,
                coordinate = coordinate,
                tintHex = listing.tintHex,
                isImported = listing.id in importedIds,
                spokenLabel = listing.title
            )
        }
        val photoPins = buildOverlayAreaPhotoPins(current, preview?.id)
        val isSearching = current.phase == CommunityBrowsePhase.LOADING ||
            current.phase == CommunityBrowsePhase.REFRESHING
        val pill = if (current.isBrowsing) {
            MapCommunitySearchPillState(
                isVisible = true,
                isSearching = isSearching,
                isEnabled = !isSearching && !current.isZoomTooWide,
                notice = current.notice
            )
        } else {
            null
        }
        return MapCommunityOverlay(
            routes = routes,
            pins = pins,
            areaPhotoGroups = photoPins,
            searchPill = pill,
            previewWeather = preview?.route?.weatherPlace(preview.title)
        )
    }

    private fun buildOverlayRoutes(
        listings: List<CommunityListing>,
        activePreviewId: String?,
        previewRoute: List<RouteCoordinate>
    ): List<MapCommunityRouteItem> {
        val routes = ArrayList<MapCommunityRouteItem>(listings.size + 1)
        for (listing in listings) {
            val isPreviewed = listing.id == activePreviewId
            val coords = if (isPreviewed && previewRoute.size >= 2) {
                previewRoute.map { it.coordinate }
            } else {
                LibraryLineOutline.runs(listing.route).firstOrNull().orEmpty()
            }
            if (coords.size >= 2) {
                routes.add(
                    MapCommunityRouteItem(
                        listingId = listing.id,
                        coordinates = coords,
                        tintHex = listing.tintHex,
                        isPreviewed = isPreviewed
                    )
                )
            }
        }
        if (activePreviewId != null && previewRoute.size >= 2 && routes.none { it.listingId == activePreviewId }) {
            val previewListing = listings.firstOrNull { it.id == activePreviewId }
            routes.add(
                MapCommunityRouteItem(
                    listingId = activePreviewId,
                    coordinates = previewRoute.map { it.coordinate },
                    tintHex = previewListing?.tintHex
                        ?: app.openhikes.core.model.RouteTint.stableForKey(activePreviewId),
                    isPreviewed = true
                )
            )
        }
        return routes
    }

    private fun buildOverlayAreaPhotoPins(
        current: CommunityBrowseSnapshot,
        activePreviewId: String?
    ): List<MapCommonsPhotoPinItem> = if (activePreviewId != null) {
        emptyList()
    } else {
        current.areaPhotoGroups.map { group ->
            val spoken = if (group.count > 1) {
                context.resources.getQuantityString(R.plurals.commons_photo_group_count, group.count, group.count)
            } else {
                CommunityFormatters.formatCreditLine(context, group.cover.credit)
            }
            MapCommonsPhotoPinItem(
                groupId = group.id,
                coordinate = group.coordinate,
                coverFilePath = group.cover.localFilePath,
                count = group.count,
                spokenLabel = spoken
            )
        }
    }

    companion object {
        const val AREA_OWNER_KEY = "area"

        /** How long the zoom rests before the opening search runs. */
        internal const val ZOOM_REST_MILLIS = 500L
        private const val ROW_LINES_STOP_TIMEOUT_MILLIS = 5_000L

        /**
         * Each listing's route by id, in list order. A listing found both nearby and by name is
         * drawn from whichever copy carries a route.
         */
        internal fun routesByListing(listings: List<CommunityListing>): Map<String, List<RouteCoordinate>> {
            val routes = LinkedHashMap<String, List<RouteCoordinate>>(listings.size)
            for (listing in listings) {
                if (routes[listing.id].isNullOrEmpty()) routes[listing.id] = listing.route
            }
            return routes
        }
    }
}

/** The preview chip and the shell request the same midpoint, even without a trailhead pin. */
internal fun List<RouteCoordinate>.weatherPlace(title: String): WeatherSubject.Place? =
    getOrNull(size / 2)?.let { WeatherSubject.Place(it.coordinate, title) }
