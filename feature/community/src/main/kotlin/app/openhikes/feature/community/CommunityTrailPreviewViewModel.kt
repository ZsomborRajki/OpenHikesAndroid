package app.openhikes.feature.community

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.data.CommunityBlockListRepository
import app.openhikes.core.data.CommunityStagingManager
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.map.MapCameraCommand
import app.openhikes.core.map.MapClaim
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.MapPhotoPinItem
import app.openhikes.core.map.MapRouteHighlight
import app.openhikes.core.map.MapTrailPhotosOverlay
import app.openhikes.core.map.RouteHighlightState
import app.openhikes.core.map.TrailPhotosClaim
import app.openhikes.core.map.TrailPhotosMapInteractionHandler
import app.openhikes.core.map.TrailPhotosOverlayState
import app.openhikes.core.model.CommonsPhotoSource
import app.openhikes.core.model.CommonsRouteProgress
import app.openhikes.core.model.CommonsTrailPhoto
import app.openhikes.core.model.CommunityCloudConfig
import app.openhikes.core.model.CommunityIdentity
import app.openhikes.core.model.CommunityListing
import app.openhikes.core.model.CommunityReport
import app.openhikes.core.model.ContributedPhotosAnswer
import app.openhikes.core.model.CuratedTrailSource
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.HikeRouteStatistics
import app.openhikes.core.model.HikeTrailAnalysis
import app.openhikes.core.model.PhotoMapPin
import app.openhikes.core.model.PublishedHikeAnswer
import app.openhikes.core.model.PublishedHikeSource
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteElevationSource
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.RouteTint
import app.openhikes.core.model.TrailDifficultyBreakdown
import app.openhikes.core.model.TrailGraphProvider
import app.openhikes.core.model.TrailSurfaceBreakdown
import app.openhikes.core.model.UserSettings
import app.openhikes.core.model.samplesOf
import app.openhikes.core.ui.navigation.CommunityTrailPreviewRoute
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Loading lifecycle of a community trail preview. [GONE] is a published hike taken down,
 * unpublished or deleted since the list was fetched: there is nothing left to open or retry.
 */
enum class CommunityPreviewPhase {
    LOADING,
    LOADED,
    FAILED,
    GONE
}

/**
 * Immutable UI state rendered by [CommunityTrailPreviewScreen].
 */
data class CommunityTrailPreviewUiState(
    val listingId: String,
    val phase: CommunityPreviewPhase = CommunityPreviewPhase.LOADING,
    val listing: CommunityListing? = null,
    val route: List<RouteCoordinate> = emptyList(),
    val profile: RouteProfile? = null,
    val statistics: HikeRouteStatistics? = null,
    val hasFilledElevation: Boolean = false,
    val surfaceBreakdown: TrailSurfaceBreakdown? = null,
    val difficultyBreakdown: TrailDifficultyBreakdown? = null,
    val photos: List<CommonsTrailPhoto> = emptyList(),
    val photoPlaceholderCount: Int = 0,
    val isSearchingPhotos: Boolean = false,
    val existingHikeId: HikeId? = null,
    val isImporting: Boolean = false,
    val importError: Boolean = false,
    val missingPhotoCount: Int = 0,
    val isRetryingPhotos: Boolean = false,
    val distanceUnit: DistanceUnit = DistanceUnit.METRIC,
    val pendingOpenHikeId: HikeId? = null,
    val pendingOpenPhotoId: String? = null,
    val isClosing: Boolean = false
) {
    val isSaved: Boolean
        get() = existingHikeId != null

    /** Whether the screen offers Report and Block: only for a hike another hiker published. */
    val canReportAndBlock: Boolean
        get() = listing?.isPublished == true && phase != CommunityPreviewPhase.GONE

    val hasElevationChart: Boolean
        get() = profile != null && profile.samples.size > 1
}

private data class PreviewLoadedContent(
    val phase: CommunityPreviewPhase = CommunityPreviewPhase.LOADING,
    val listing: CommunityListing? = null,
    val route: List<RouteCoordinate> = emptyList(),
    val profile: RouteProfile? = null,
    val statistics: HikeRouteStatistics? = null,
    val hasFilledElevation: Boolean = false,
    val surfaceBreakdown: TrailSurfaceBreakdown? = null,
    val difficultyBreakdown: TrailDifficultyBreakdown? = null
)

/**
 * The preview's photos in three parts, shown in this order as on iOS: a published hike's own,
 * then those other hikers added to the trail, then Wikimedia Commons' (curated routes only).
 */
private data class PreviewPhotosState(
    val own: List<CommonsTrailPhoto> = emptyList(),
    val contributed: List<CommonsTrailPhoto> = emptyList(),
    val commons: List<CommonsTrailPhoto> = emptyList(),
    val placeholderCount: Int = 0,
    val isSearching: Boolean = false
) {
    val photos: List<CommonsTrailPhoto>
        get() = own + contributed + commons
}

private data class PreviewImportState(
    val isImporting: Boolean = false,
    val importError: Boolean = false,
    val isRetryingPhotos: Boolean = false,
    val pendingOpenHikeId: HikeId? = null,
    val pendingOpenPhotoId: String? = null,
    val isClosing: Boolean = false
)

/**
 * The saved copy of this listing in My Hikes, if any, and how many Commons photos it is still owed.
 * The count is read from the library rather than remembered here, so it survives leaving the preview.
 */
private data class SavedHikeStatus(val hikeId: HikeId? = null, val missingPhotoCount: Int = 0)

/**
 * Scoped ViewModel for [CommunityTrailPreviewRoute] coordinating trail loading, live map framing,
 * Copernicus DEM elevation fill, on-device surface/difficulty analysis, photo discovery & map pins,
 * chart scrubbing, and saving into My Hikes.
 *
 * A curated route loads from OpenStreetMap and looks for Wikimedia Commons photos along it. A hike
 * another hiker published opens from the public database instead ([PublishedHikeSource]), with
 * its own heights and photos and never a request to Commons or the elevation service about it, and
 * carries Report and Block. Either kind then asks once for the photos other hikers added to it.
 */
@Suppress("LongParameterList", "TooManyFunctions")
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel(assistedFactory = CommunityTrailPreviewViewModel.Factory::class)
class CommunityTrailPreviewViewModel @AssistedInject constructor(
    @Assisted val listingId: String,
    @ApplicationContext private val context: Context,
    private val sessionStore: CommunitySessionStore,
    private val curatedTrailSource: CuratedTrailSource,
    private val publishedHikeSource: PublishedHikeSource,
    private val blockList: CommunityBlockListRepository,
    private val cloudConfig: CommunityCloudConfig,
    private val commonsPhotoSource: CommonsPhotoSource,
    private val stagingManager: CommunityStagingManager,
    private val hikeRepository: HikeRepository,
    userSettingsRepository: UserSettingsRepository,
    private val routeElevationSource: RouteElevationSource,
    private val trailGraphProvider: TrailGraphProvider,
    private val mapClaimCoordinator: MapClaimCoordinator,
    private val routeHighlightState: RouteHighlightState,
    private val trailPhotosOverlayState: TrailPhotosOverlayState,
    @ApplicationScope private val applicationScope: CoroutineScope,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) : ViewModel() {
    @AssistedFactory
    interface Factory {
        fun create(listingId: String): CommunityTrailPreviewViewModel
    }

    private val routeKey = CommunityTrailPreviewRoute(listingId)
    private val highlightHikeId = HikeId(listingId)
    private val hasAutoFitted = AtomicBoolean(false)

    private val contentState = MutableStateFlow(PreviewLoadedContent())
    private val photosState = MutableStateFlow(PreviewPhotosState())
    private val importState = MutableStateFlow(PreviewImportState())
    private val scrubDistanceState = MutableStateFlow(0.0)

    private var loadJob: Job? = null
    private var elevationJob: Job? = null
    private var analysisJob: Job? = null
    private var commonsJob: Job? = null
    private var contributionsJob: Job? = null

    @Volatile
    private var visitStagingDir: File? = null

    @Volatile
    private var photoPathById: Map<String, String> = emptyMap()

    val scrubDistanceMeters: StateFlow<Double> = scrubDistanceState.asStateFlow()

    private val savedHikeFlow = hikeRepository.hikes
        .map { hikes -> hikes.firstOrNull { it.importedFromListingId == listingId }?.id }
        .distinctUntilChanged()
        .flatMapLatest { hikeId ->
            if (hikeId == null) {
                flowOf(SavedHikeStatus())
            } else {
                hikeRepository.observeMissingCommunityPhotoCount(hikeId).map { count -> SavedHikeStatus(hikeId, count) }
            }
        }
        .distinctUntilChanged()

    private val distanceUnitFlow = userSettingsRepository.userSettings
        .catch { error -> if (error is IOException) emit(UserSettings()) else throw error }
        .map { it.distanceUnit }
        .distinctUntilChanged()

    val uiState: StateFlow<CommunityTrailPreviewUiState> = combine(
        contentState,
        photosState,
        importState,
        savedHikeFlow,
        distanceUnitFlow
    ) { content, photos, importStatus, savedHike, distanceUnit ->
        CommunityTrailPreviewUiState(
            listingId = listingId,
            phase = content.phase,
            listing = content.listing,
            route = content.route,
            profile = content.profile,
            statistics = content.statistics,
            hasFilledElevation = content.hasFilledElevation,
            surfaceBreakdown = content.surfaceBreakdown,
            difficultyBreakdown = content.difficultyBreakdown,
            photos = photos.photos,
            photoPlaceholderCount = photos.placeholderCount,
            isSearchingPhotos = photos.isSearching,
            existingHikeId = savedHike.hikeId,
            isImporting = importStatus.isImporting,
            importError = importStatus.importError,
            // A save owes every photo until each lands, so the count only means "missing" once it ends.
            missingPhotoCount = if (importStatus.isImporting) 0 else savedHike.missingPhotoCount,
            isRetryingPhotos = importStatus.isRetryingPhotos,
            distanceUnit = distanceUnit,
            pendingOpenHikeId = importStatus.pendingOpenHikeId,
            pendingOpenPhotoId = importStatus.pendingOpenPhotoId,
            isClosing = importStatus.isClosing
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = CommunityTrailPreviewUiState(
            listingId = listingId,
            listing = sessionStore.listingById(listingId)
        )
    )

    private val photosInteractionHandler = object : TrailPhotosMapInteractionHandler {
        override fun onTapPhotoPin(pinId: String) {
            trailPhotosOverlayState.selectPhoto(routeKey, pinId)
        }

        override fun onTapPhotoCallout(photoId: String) {
            trailPhotosOverlayState.selectPhoto(routeKey, null)
            importState.update { it.copy(pendingOpenPhotoId = photoId) }
        }

        override fun onDismissPhotoCallout() {
            trailPhotosOverlayState.selectPhoto(routeKey, null)
        }

        override suspend fun loadThumbnailBytes(photo: HikePhoto): ByteArray? = readThumbnailBytes(photo)
    }

    private suspend fun readThumbnailBytes(photo: HikePhoto): ByteArray? {
        val path = photoPathById[photo.id] ?: return null
        return withContext(ioDispatcher) {
            runCatching { File(path).takeIf(File::isFile)?.readBytes() }.getOrNull()
        }
    }

    init {
        mapClaimCoordinator.registerClaim(
            MapClaim(
                routeKey = routeKey,
                depth = INITIAL_CLAIM_DEPTH,
                selectedHikeId = null
            )
        )
        loadTrail()
        viewModelScope.launch {
            // Blocking someone, here or in the gallery, takes the photos they added off this trail.
            blockList.blockedHikers
                .map { hikers -> hikers.mapTo(HashSet()) { it.authorId } }
                .distinctUntilChanged()
                .collect { blocked ->
                    val before = photosState.value
                    val kept = before.contributed.filterNot { it.sharedBy?.authorId in blocked }
                    if (kept.size != before.contributed.size) {
                        photosState.update { it.copy(contributed = kept) }
                        publishPreviewPhotos(photosState.value.photos)
                    }
                }
        }
    }

    fun onRetry() {
        loadTrail()
    }

    fun onScrubDistance(meters: Double) {
        val profile = contentState.value.profile ?: return
        val clamped = meters.coerceIn(0.0, profile.totalDistanceMeters)
        scrubDistanceState.value = clamped
        val coordinate = profile.coordinateAt(clamped) ?: return
        val tintHex = contentState.value.listing?.tintHex ?: RouteTint.stableForKey(listingId)
        routeHighlightState.move(
            MapRouteHighlight(
                hikeId = highlightHikeId,
                coordinate = coordinate,
                tintHex = tintHex
            )
        )
    }

    fun onImport() {
        val existingId = uiState.value.existingHikeId
        val listing = contentState.value.listing
        when {
            existingId != null -> importState.update { it.copy(pendingOpenHikeId = existingId) }
            !importState.value.isImporting && listing != null -> launchTrailImport(listing)
        }
    }

    private fun launchTrailImport(listing: CommunityListing) {
        importState.update { it.copy(isImporting = true, importError = false) }
        viewModelScope.launch {
            commonsJob?.let { job -> if (job.isActive) runCatching { job.join() } }
            contributionsJob?.let { job -> if (job.isActive) runCatching { job.join() } }
            val latestContent = contentState.value
            val latestRoute = latestContent.route.ifEmpty { listing.route }
            // A shared photo that did not download has nothing to keep, and cannot be fetched again later.
            val latestPhotos = photosState.value.photos.filter { !it.isShared || it.localFilePath != null }
            val outcome = hikeRepository.importCommunityTrail(
                listing = latestContent.listing ?: listing,
                route = latestRoute,
                commonsPhotos = latestPhotos
            )
            outcome.fold(
                onSuccess = { imported ->
                    importState.update { current ->
                        current.copy(
                            isImporting = false,
                            importError = false,
                            pendingOpenHikeId = if (imported.hasPartialPhotoFailures) null else imported.hikeId
                        )
                    }
                },
                onFailure = { _ ->
                    importState.update { current -> current.copy(isImporting = false, importError = true) }
                }
            )
        }
    }

    fun onRetryFailedPhotos() {
        val saved = uiState.value
        val hikeId = saved.existingHikeId
        if (hikeId == null || saved.missingPhotoCount == 0 || importState.value.isRetryingPhotos) return
        launchRetryFailedPhotos(hikeId, photosState.value.photos)
    }

    /** Offers this visit's staged downloads; the library fetches any photo they do not cover. */
    private fun launchRetryFailedPhotos(hikeId: HikeId, stagedPhotos: List<CommonsTrailPhoto>) {
        importState.update { it.copy(isRetryingPhotos = true) }
        viewModelScope.launch {
            hikeRepository.retryCommunityPhotoImport(hikeId = hikeId, stagedPhotos = stagedPhotos)
            importState.update { current -> current.copy(isRetryingPhotos = false) }
        }
    }

    fun onConsumePendingOpenHike() {
        importState.update { it.copy(pendingOpenHikeId = null) }
    }

    fun onConsumePendingOpenPhoto() {
        importState.update { it.copy(pendingOpenPhotoId = null) }
    }

    /**
     * The report about this hike to mail, or `null` when there is nothing to report: a curated
     * route has no record a reviewer could remove, and a build with no report address lists no
     * published hikes to begin with.
     */
    fun report(): CommunityReport? {
        val listing = contentState.value.listing?.takeIf { it.isPublished }
        val address = cloudConfig.reportAddress?.takeIf { it.isNotBlank() }
        return if (listing != null && address != null) CommunityReport(recipient = address, listing = listing) else null
    }

    /**
     * Blocks the hiker who published this hike on this device: their hikes leave the list and the
     * map, and this preview closes, as on iOS. It is not a report and takes nothing down.
     */
    fun onBlockAuthor() {
        val publication = contentState.value.listing?.publication ?: return
        viewModelScope.launch {
            if (blockList.block(publication.authorId, publication.authorName)) {
                sessionStore.dropAuthor(publication.authorId)
                importState.update { it.copy(isClosing = true) }
            }
        }
    }

    fun onConsumeClosing() {
        importState.update { it.copy(isClosing = false) }
    }

    private fun loadTrail() {
        loadJob?.cancel()
        elevationJob?.cancel()
        analysisJob?.cancel()
        commonsJob?.cancel()
        contributionsJob?.cancel()
        contentState.update { it.copy(phase = CommunityPreviewPhase.LOADING) }
        loadJob = viewModelScope.launch {
            val cached = sessionStore.listingById(listingId)
            val resolved = if (cached?.isPublished == true) {
                loadPublished(cached) ?: return@launch
            } else {
                loadCurated(cached)
            }
            if (resolved == null || resolved.route.size < 2) {
                contentState.update { it.copy(phase = CommunityPreviewPhase.FAILED, listing = cached) }
                return@launch
            }
            val prepared = withContext(defaultDispatcher) {
                val distance = RouteGeometry.routeLengthMeters(resolved.route)
                    .takeIf { it > 0.0 } ?: resolved.distanceMeters
                val profile = RouteProfile.from(resolved.route)
                val stats = HikeRouteStatistics.from(distance, resolved.route)
                Triple(distance, profile, stats)
            }
            contentState.value = PreviewLoadedContent(
                phase = CommunityPreviewPhase.LOADED,
                listing = resolved.copy(distanceMeters = prepared.first),
                route = resolved.route,
                profile = prepared.second,
                statistics = prepared.third,
                hasFilledElevation = false
            )
            sessionStore.setPreviewActive(listingId, resolved.route)
            val bounds = prepared.second.boundingBox ?: resolved.bounds?.toGeoBoundingBox()
            if (bounds != null && hasAutoFitted.compareAndSet(false, true)) {
                mapClaimCoordinator.requestCameraCommand(
                    routeKey = routeKey,
                    command = MapCameraCommand.FitBounds(
                        id = mapClaimCoordinator.nextCommandId(),
                        bounds = bounds
                    )
                )
            }
            // Made once, here, before the jobs that share it start side by side.
            visitDirectory()
            startBreakdownAnalysis(resolved.route)
            if (resolved.isPublished) {
                publishPreviewPhotos(photosState.value.photos)
            } else {
                startElevationEnrichment(resolved)
                startCommonsPhotoDiscovery(resolved.route)
            }
            startContributedPhotos()
        }
    }

    private suspend fun loadCurated(cached: CommunityListing?): CommunityListing? =
        if (cached != null && cached.route.size >= 2) {
            cached
        } else {
            val relationId = cached?.relationId ?: CommunityIdentity.relationId(listingId)
            relationId?.let { id -> runCatching { curatedTrailSource.trail(id) }.getOrNull()?.toListing() }
                ?: cached?.takeIf { it.route.size >= 2 }
        }

    /**
     * Opens a published hike from the public database: its full route, notes and photos. Answers
     * `null` when the preview has already shown why it cannot (taken down, or unreachable).
     */
    private suspend fun loadPublished(listing: CommunityListing): CommunityListing? {
        val dir = visitDirectory()
        return when (val answer = publishedHikeSource.hike(listing, dir.absolutePath)) {
            is PublishedHikeAnswer.Loaded -> {
                photosState.value = PreviewPhotosState(own = answer.contents.photos)
                listing.copy(route = answer.contents.route, notes = answer.contents.notes)
            }
            PublishedHikeAnswer.Gone -> {
                contentState.update { it.copy(phase = CommunityPreviewPhase.GONE, listing = listing) }
                null
            }
            is PublishedHikeAnswer.Failed -> {
                contentState.update { it.copy(phase = CommunityPreviewPhase.FAILED, listing = listing) }
                null
            }
        }
    }

    /**
     * Asks once for the photos other hikers added to this trail, leaving out anyone blocked here.
     * A failure shows nothing more, as on iOS: the trail is whole without them.
     */
    private fun startContributedPhotos() {
        if (!publishedHikeSource.isConfigured) return
        contributionsJob = viewModelScope.launch {
            val dir = visitDirectory()
            val answer = publishedHikeSource.contributedPhotos(
                listingId,
                blockList.blockedAuthorIds(),
                dir.absolutePath
            )
            val contributed = (answer as? ContributedPhotosAnswer.Photos)?.photos.orEmpty()
            if (contributed.isNotEmpty()) {
                photosState.update { it.copy(contributed = contributed) }
                publishPreviewPhotos(photosState.value.photos)
            }
        }
    }

    private fun visitDirectory(): File =
        visitStagingDir ?: stagingManager.createVisitDirectory("preview").also { visitStagingDir = it }

    private fun startElevationEnrichment(listing: CommunityListing) {
        if (listing.hasMeasuredElevation || listing.route.any { it.elevationMeters != null }) return
        if (!routeElevationSource.isAvailable) return
        elevationJob = viewModelScope.launch {
            val enriched = withContext(defaultDispatcher) {
                val samples = routeElevationSource.samplesOf(listing.route) ?: return@withContext null
                val filledRoute = samples.interpolating(listing.route)
                val profile = RouteProfile.from(filledRoute)
                val distance = RouteGeometry.routeLengthMeters(filledRoute)
                    .takeIf { it > 0.0 } ?: listing.distanceMeters
                val stats = HikeRouteStatistics.from(distance, filledRoute)
                Triple(filledRoute, profile, stats)
            } ?: return@launch
            contentState.update { current ->
                current.copy(
                    route = enriched.first,
                    profile = enriched.second,
                    statistics = enriched.third,
                    hasFilledElevation = true
                )
            }
        }
    }

    private fun startBreakdownAnalysis(route: List<RouteCoordinate>) {
        if (!trailGraphProvider.isAvailable || route.size < 2) return
        analysisJob = viewModelScope.launch {
            val breakdowns = withContext(defaultDispatcher) {
                val ctx = currentCoroutineContext()
                HikeTrailAnalysis.breakdowns(
                    route = route,
                    provider = trailGraphProvider,
                    checkActive = { ctx.ensureActive() }
                )
            }
            if (!breakdowns.isEmpty) {
                contentState.update { current ->
                    current.copy(
                        surfaceBreakdown = breakdowns.surface?.takeUnless { it.isEmpty },
                        difficultyBreakdown = breakdowns.difficulty?.takeUnless { it.isEmpty }
                    )
                }
            }
        }
    }

    private fun startCommonsPhotoDiscovery(route: List<RouteCoordinate>) {
        photosState.update { it.copy(commons = emptyList(), placeholderCount = 0, isSearching = true) }
        commonsJob = viewModelScope.launch {
            val dir = visitDirectory()
            val landedById = LinkedHashMap<String, CommonsTrailPhoto>()
            val finalPhotos = runCatching {
                commonsPhotoSource.photosAlongRoute(route, dir.absolutePath) { progress ->
                    when (progress) {
                        is CommonsRouteProgress.Picked -> {
                            photosState.update { it.copy(placeholderCount = progress.count) }
                        }
                        is CommonsRouteProgress.Landed -> {
                            landedById[progress.photo.id] = progress.photo
                            val ordered = orderTrailPhotos(landedById.values)
                            photosState.update { it.copy(commons = ordered) }
                            publishPreviewPhotos(photosState.value.photos)
                        }
                    }
                }
            }.getOrDefault(emptyList())
            val orderedFinal = orderTrailPhotos(finalPhotos)
            photosState.update { it.copy(commons = orderedFinal, placeholderCount = 0, isSearching = false) }
            publishPreviewPhotos(photosState.value.photos)
        }
    }

    private fun publishPreviewPhotos(photos: List<CommonsTrailPhoto>) {
        sessionStore.setPreviewPhotos(listingId, photos)
        photoPathById = photos.mapNotNull { photo ->
            photo.localFilePath?.let { path -> photo.id to path }
        }.toMap()
        if (photos.isEmpty()) {
            trailPhotosOverlayState.clearClaim(routeKey)
            return
        }
        val tintHex = contentState.value.listing?.tintHex ?: RouteTint.stableForKey(listingId)
        val hikePhotos = photos.map { commons ->
            HikePhoto(
                id = commons.id,
                hikeId = highlightHikeId,
                capturedAtEpochMillis = commons.capturedAtEpochMillis,
                coordinate = commons.mapCoordinate,
                importedFromListingId = listingId,
                importedAuthorName = commons.credit.author,
                license = commons.toHikePhotoLicense()
            )
        }
        val pins = PhotoMapPin.pinsFor(hikePhotos).map { pin ->
            val spoken = commonsPinSpokenLabel(pin)
            MapPhotoPinItem(
                pin = pin,
                tintHex = tintHex,
                spokenLabel = spoken,
                subtitle = if (pin.count > 1) {
                    context.resources.getQuantityString(R.plurals.commons_photo_group_count, pin.count, pin.count)
                } else {
                    null
                },
                previewAccessibilityLabel = spoken
            )
        }
        val existingSelection = trailPhotosOverlayState.claimFor(routeKey)?.overlay?.selectedPinId
        val retainedSelection = existingSelection?.takeIf { id -> pins.any { it.id == id } }
        trailPhotosOverlayState.setClaim(
            TrailPhotosClaim(
                routeKey = routeKey,
                overlay = MapTrailPhotosOverlay(
                    pins = pins,
                    selectedPinId = retainedSelection
                ),
                handler = photosInteractionHandler
            )
        )
    }

    private fun commonsPinSpokenLabel(pin: PhotoMapPin): String {
        val author = pin.photo.importedAuthorName?.takeIf(String::isNotBlank)
        if (pin.photo.license == null && author != null) {
            return context.getString(R.string.community_photo_credit_shared, author)
        }
        val license = pin.photo.license?.name ?: context.getString(R.string.commons_photo_source_name)
        return if (author != null) {
            context.getString(R.string.commons_photo_pin_label_with_author, author, license)
        } else {
            context.getString(R.string.commons_photo_pin_label_plain, license)
        }
    }

    private fun orderTrailPhotos(photos: Collection<CommonsTrailPhoto>): List<CommonsTrailPhoto> = photos.sortedWith(
        compareBy<CommonsTrailPhoto> { it.distanceAlongRouteMeters ?: Double.MAX_VALUE }
            .thenBy { it.pageId }
    )

    override fun onCleared() {
        val runningCommons = commonsJob
        val runningLoad = loadJob
        val runningContributions = contributionsJob
        val dirToClean = visitStagingDir
        runningLoad?.cancel()
        elevationJob?.cancel()
        analysisJob?.cancel()
        runningCommons?.cancel()
        runningContributions?.cancel()
        routeHighlightState.clearIfHike(highlightHikeId)
        trailPhotosOverlayState.clearClaim(routeKey)
        mapClaimCoordinator.releaseClaim(routeKey)
        sessionStore.clearPreviewIfActive(listingId)
        if (dirToClean != null) {
            applicationScope.launch {
                runCatching { runningCommons?.join() }
                runCatching { runningLoad?.join() }
                runCatching { runningContributions?.join() }
                stagingManager.deleteDirectory(dirToClean)
            }
        }
    }

    companion object {
        private const val STOP_TIMEOUT_MILLIS = 5_000L
        private const val INITIAL_CLAIM_DEPTH = 2
    }
}
