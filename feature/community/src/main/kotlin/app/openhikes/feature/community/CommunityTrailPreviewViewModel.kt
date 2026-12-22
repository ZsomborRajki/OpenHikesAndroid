package app.openhikes.feature.community

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.data.CommunityStagingManager
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.map.MapCameraCommand
import app.openhikes.core.map.MapClaim
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.MapFocusToken
import app.openhikes.core.map.MapPhotoPinItem
import app.openhikes.core.map.MapRouteHighlight
import app.openhikes.core.map.RouteHighlightState
import app.openhikes.core.map.TrailPhotosMapInteractionHandler
import app.openhikes.core.map.TrailPhotosOverlayState
import app.openhikes.core.model.CommonsPhotoSource
import app.openhikes.core.model.CommonsRouteProgress
import app.openhikes.core.model.CommonsTrailPhoto
import app.openhikes.core.model.CommunityIdentity
import app.openhikes.core.model.CommunityImportOutcome
import app.openhikes.core.model.CommunityListing
import app.openhikes.core.model.CuratedTrailLookup
import app.openhikes.core.model.CuratedTrailOutage
import app.openhikes.core.model.CuratedTrailSource
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.HikeRouteStatistics
import app.openhikes.core.model.HikeTrailAnalysis
import app.openhikes.core.model.PhotoMapPin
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
import kotlinx.coroutines.CancellationException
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
 * Loading lifecycle of a curated community trail preview.
 */
enum class CommunityPreviewPhase {
    LOADING,
    LOADED,
    FAILED
}

/**
 * Immutable UI state rendered by [CommunityTrailPreviewScreen].
 */
data class CommunityTrailPreviewUiState(
    val listingId: String,
    val phase: CommunityPreviewPhase = CommunityPreviewPhase.LOADING,
    val failureOutage: CuratedTrailOutage? = null,
    val listing: CommunityListing? = null,
    val route: List<RouteCoordinate> = emptyList(),
    val profile: RouteProfile? = null,
    val statistics: HikeRouteStatistics? = null,
    val hasFilledElevation: Boolean = false,
    val surfaceBreakdown: TrailSurfaceBreakdown? = null,
    val difficultyBreakdown: TrailDifficultyBreakdown? = null,
    val photos: List<CommonsTrailPhoto> = emptyList(),
    /** The photos being downloaded and landed, in walking order; empty once the search is over. */
    val pickedPhotoIds: List<String> = emptyList(),
    val isSearchingPhotos: Boolean = false,
    val existingHikeId: HikeId? = null,
    val isImporting: Boolean = false,
    val importError: Boolean = false,
    val missingPhotoCount: Int = 0,
    val isRetryingPhotos: Boolean = false,
    val distanceUnit: DistanceUnit = DistanceUnit.METRIC,
    val pendingOpenHikeId: HikeId? = null,
    val pendingOpenPhotoId: String? = null
) {
    val isSaved: Boolean
        get() = existingHikeId != null

    val hasElevationChart: Boolean
        get() = profile != null && profile.samples.size > 1
}

private data class PreviewLoadedContent(
    val phase: CommunityPreviewPhase = CommunityPreviewPhase.LOADING,
    val failureOutage: CuratedTrailOutage? = null,
    val listing: CommunityListing? = null,
    val route: List<RouteCoordinate> = emptyList(),
    val profile: RouteProfile? = null,
    val statistics: HikeRouteStatistics? = null,
    val hasFilledElevation: Boolean = false,
    val surfaceBreakdown: TrailSurfaceBreakdown? = null,
    val difficultyBreakdown: TrailDifficultyBreakdown? = null
)

private data class PreviewPhotosState(
    val photos: List<CommonsTrailPhoto> = emptyList(),
    val pickedPhotos: List<CommonsTrailPhoto> = emptyList(),
    val isSearching: Boolean = false
) {
    /**
     * What a save takes: the photos that arrived and, when leaving the preview cut the search
     * short, those still on their way, which the saved hike is then owed and offers to fetch.
     */
    val photosToSave: List<CommonsTrailPhoto>
        get() = (photos + pickedPhotos).distinctBy(CommonsTrailPhoto::id)
}

private data class PreviewImportState(
    val importError: Boolean = false,
    val isRetryingPhotos: Boolean = false,
    val pendingOpenHike: SavedHikeToOpen? = null,
    val pendingOpenPhotoId: String? = null
)

/**
 * A saved hike about to open. [focus] is when the hiker asked for the save that has just ended, so
 * the hike opens only if they chose nothing else since; `null` for a hike they asked to open.
 */
private data class SavedHikeToOpen(val hikeId: HikeId, val focus: MapFocusToken? = null)

/**
 * The saved copy of this listing in My Hikes, if any, and how many Commons photos it is still owed.
 * The count is read from the library rather than remembered here, so it survives leaving the preview.
 */
private data class SavedHikeStatus(val hikeId: HikeId? = null, val missingPhotoCount: Int = 0)

/**
 * Scoped ViewModel for [CommunityTrailPreviewRoute] coordinating curated trail loading, live map
 * framing, Copernicus DEM elevation fill, on-device surface/difficulty analysis, Wikimedia Commons
 * photo discovery & map pins, chart scrubbing, and saving into My Hikes, which [CommunityTrailSaver]
 * finishes if the hiker leaves meanwhile.
 */
@Suppress("LongParameterList", "TooManyFunctions")
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel(assistedFactory = CommunityTrailPreviewViewModel.Factory::class)
class CommunityTrailPreviewViewModel @AssistedInject constructor(
    @Assisted val listingId: String,
    @ApplicationContext private val context: Context,
    private val sessionStore: CommunitySessionStore,
    private val curatedTrailSource: CuratedTrailSource,
    private val commonsPhotoSource: CommonsPhotoSource,
    private val stagingManager: CommunityStagingManager,
    private val hikeRepository: HikeRepository,
    userSettingsRepository: UserSettingsRepository,
    private val routeElevationSource: RouteElevationSource,
    private val trailGraphProvider: TrailGraphProvider,
    private val mapClaimCoordinator: MapClaimCoordinator,
    private val routeHighlightState: RouteHighlightState,
    private val trailPhotosOverlayState: TrailPhotosOverlayState,
    private val trailSaver: CommunityTrailSaver,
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
    private var askedSave: CommunityTrailSave? = null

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
        combine(importState, trailSaver.isSaving(listingId), ::Pair),
        savedHikeFlow,
        distanceUnitFlow
    ) { content, photos, (importStatus, isSaving), savedHike, distanceUnit ->
        CommunityTrailPreviewUiState(
            listingId = listingId,
            phase = content.phase,
            failureOutage = content.failureOutage,
            listing = content.listing,
            route = content.route,
            profile = content.profile,
            statistics = content.statistics,
            hasFilledElevation = content.hasFilledElevation,
            surfaceBreakdown = content.surfaceBreakdown,
            difficultyBreakdown = content.difficultyBreakdown,
            photos = photos.photos,
            pickedPhotoIds = photos.pickedPhotos.map(CommonsTrailPhoto::id),
            isSearchingPhotos = photos.isSearching,
            existingHikeId = savedHike.hikeId,
            isImporting = isSaving,
            importError = importStatus.importError,
            // A save owes every photo until each lands, so the count only means "missing" once it ends.
            missingPhotoCount = if (isSaving) 0 else savedHike.missingPhotoCount,
            isRetryingPhotos = importStatus.isRetryingPhotos,
            distanceUnit = distanceUnit,
            pendingOpenHikeId = importStatus.pendingOpenHike?.hikeId,
            pendingOpenPhotoId = importStatus.pendingOpenPhotoId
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
        val content = contentState.value
        val listing = content.listing
        val route = content.route.ifEmpty { listing?.route.orEmpty() }
        when {
            existingId != null -> importState.update { it.copy(pendingOpenHike = SavedHikeToOpen(existingId)) }
            content.phase == CommunityPreviewPhase.LOADED && listing != null && route.size >= 2 -> saveTrail(listing)
        }
    }

    private fun saveTrail(listing: CommunityListing) {
        val save = trailSaver.save(listingId, listing.title, photoSearch = commonsJob) {
            val content = contentState.value
            CommunityTrailToSave(
                listing = content.listing ?: listing,
                route = content.route.ifEmpty { listing.route },
                photos = photosState.value.photosToSave
            )
        } ?: return
        askedSave = save
        importState.update { it.copy(importError = false) }
        viewModelScope.launch { save.take()?.let { result -> onSaveEnded(save, result) } }
    }

    private fun onSaveEnded(save: CommunityTrailSave, result: Result<CommunityImportOutcome>) {
        val isStillHere = trailSaver.holds(save.focus)
        if (!isStillHere) trailSaver.sayElsewhere(save, result)
        // A hike short of some photos stays on the preview, which offers them again.
        val hikeToOpen = result.getOrNull()?.takeIf { isStillHere && !it.hasPartialPhotoFailures }
        importState.update { current ->
            current.copy(
                importError = result.isFailure,
                pendingOpenHike = hikeToOpen?.let { SavedHikeToOpen(it.hikeId, save.focus) }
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

    /**
     * The saved hike is about to open: answers whether it still may take the map. If the hiker
     * chose something else since they asked for the save, it is said in a notice instead.
     */
    fun onOpeningSavedHike(): Boolean {
        val pending = importState.value.pendingOpenHike ?: return false
        importState.update { it.copy(pendingOpenHike = null) }
        val focus = pending.focus
        val mayOpen = focus == null || trailSaver.holds(focus)
        if (focus != null && !mayOpen) trailSaver.land(pending.hikeId, focus)
        return mayOpen
    }

    fun onConsumePendingOpenPhoto() {
        importState.update { it.copy(pendingOpenPhotoId = null) }
    }

    private fun loadTrail() {
        loadJob?.cancel()
        elevationJob?.cancel()
        analysisJob?.cancel()
        stopCommonsPhotoDiscovery()
        if (photosState.value.photos.isNotEmpty()) publishPreviewPhotos(emptyList())
        photosState.value = PreviewPhotosState()
        val initialListing = sessionStore.listingById(listingId)
        contentState.update {
            it.copy(
                phase = CommunityPreviewPhase.LOADING,
                failureOutage = null,
                listing = it.listing ?: initialListing
            )
        }
        loadJob = viewModelScope.launch {
            val cached = sessionStore.listingById(listingId)
            val (resolved, failureOutage, isConfirmedAbsent) = resolveListingForPreview(cached)
            currentCoroutineContext().ensureActive()
            if (resolved == null || resolved.route.size < 2) {
                if (isConfirmedAbsent) sessionStore.dropListedOnlyListing(listingId)
                contentState.update {
                    it.copy(phase = CommunityPreviewPhase.FAILED, failureOutage = failureOutage, listing = cached)
                }
                return@launch
            }
            val prepared = withContext(defaultDispatcher) {
                val distance = RouteGeometry.routeLengthMeters(resolved.route)
                    .takeIf { it > 0.0 } ?: resolved.distanceMeters
                val profile = RouteProfile.from(resolved.route)
                val stats = HikeRouteStatistics.from(distance, resolved.route)
                Triple(distance, profile, stats)
            }
            val loadedListing = resolved.copy(distanceMeters = prepared.first)
            contentState.value = PreviewLoadedContent(
                phase = CommunityPreviewPhase.LOADED,
                listing = loadedListing,
                route = resolved.route,
                profile = prepared.second,
                statistics = prepared.third,
                hasFilledElevation = false
            )
            sessionStore.updateResolvedListing(loadedListing)
            sessionStore.setPreviewActive(listingId, resolved.route)
            val bounds = prepared.second.boundingBox ?: resolved.bounds?.toGeoBoundingBox()
            if (bounds != null && hasAutoFitted.compareAndSet(false, true)) {
                mapClaimCoordinator.requestOpeningCameraCommand(
                    routeKey = routeKey,
                    command = MapCameraCommand.FitBounds(
                        id = mapClaimCoordinator.nextCommandId(),
                        bounds = bounds
                    )
                )
            }
            startElevationEnrichment(resolved)
            startBreakdownAnalysis(resolved.route)
            startCommonsPhotoDiscovery(resolved.route)
        }
    }

    private suspend fun resolveListingForPreview(cached: CommunityListing?): PreviewResolution {
        if (cached != null && cached.route.size >= 2) return PreviewResolution(cached, null, false)
        val relationId = cached?.relationId ?: CommunityIdentity.relationId(listingId)
        val lookup = relationId?.let { id ->
            runCatching { curatedTrailSource.trail(id) }
                .onFailure { error -> if (error is CancellationException) throw error }
                .getOrElse { CuratedTrailLookup.Failed(CuratedTrailOutage.UNAVAILABLE) }
        }
        val listing = lookup?.trailOrNull?.toListing()
        return PreviewResolution(
            listing = listing,
            failureOutage = (lookup as? CuratedTrailLookup.Failed)?.outage,
            // Only an answer from Overpass confirming no drawable line drops the listed-only row;
            // a refusal or interruption keeps it offered for a later retry.
            isConfirmedAbsent = lookup == CuratedTrailLookup.NotFound ||
                (lookup is CuratedTrailLookup.Found && (listing?.route?.size ?: 0) < 2)
        )
    }

    private data class PreviewResolution(
        val listing: CommunityListing?,
        val failureOutage: CuratedTrailOutage?,
        val isConfirmedAbsent: Boolean
    )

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
        photosState.value = PreviewPhotosState(isSearching = true)
        val dir = stagingManager.newVisitDirectoryPath("preview")
        visitStagingDir = dir
        commonsJob = viewModelScope.launch {
            val landedById = LinkedHashMap<String, CommonsTrailPhoto>()
            val finalPhotos = runCatching {
                commonsPhotoSource.photosAlongRoute(route, dir.absolutePath) { progress ->
                    ensureActive()
                    when (progress) {
                        is CommonsRouteProgress.Picked -> {
                            photosState.update { it.copy(pickedPhotos = progress.photos) }
                        }
                        is CommonsRouteProgress.Landed -> {
                            landedById[progress.photo.id] = progress.photo
                            val ordered = orderTrailPhotos(landedById.values)
                            photosState.update { it.copy(photos = ordered) }
                            publishPreviewPhotos(ordered)
                        }
                    }
                }
            }.getOrElse { error ->
                if (error is CancellationException) throw error
                photosState.value.photos
            }
            ensureActive()
            val orderedFinal = orderTrailPhotos(finalPhotos)
            val alreadyPublished = photosState.value.photos == orderedFinal
            photosState.value = PreviewPhotosState(
                photos = orderedFinal,
                isSearching = false
            )
            if (!alreadyPublished) publishPreviewPhotos(orderedFinal)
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
                coordinate = commons.coordinate,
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
        trailPhotosOverlayState.setPins(routeKey, pins, photosInteractionHandler)
    }

    private fun commonsPinSpokenLabel(pin: PhotoMapPin): String {
        val author = pin.photo.importedAuthorName?.takeIf(String::isNotBlank)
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

    private fun stopCommonsPhotoDiscovery() {
        val runningCommons = commonsJob
        val dirToClean = visitStagingDir
        val save = askedSave
        commonsJob = null
        visitStagingDir = null
        runningCommons?.cancel()
        if (dirToClean != null) {
            applicationScope.launch {
                runningCommons?.join()
                // A save copies its photos out of this directory after the preview has closed.
                save?.join()
                stagingManager.deleteDirectory(dirToClean)
            }
        }
    }

    override fun onCleared() {
        loadJob?.cancel()
        elevationJob?.cancel()
        analysisJob?.cancel()
        askedSave?.let(trailSaver::leave)
        stopCommonsPhotoDiscovery()
        routeHighlightState.clearIfHike(highlightHikeId)
        trailPhotosOverlayState.clearClaim(routeKey)
        mapClaimCoordinator.releaseClaim(routeKey)
        sessionStore.clearPreviewIfActive(listingId)
    }

    companion object {
        private const val STOP_TIMEOUT_MILLIS = 5_000L
        private const val INITIAL_CLAIM_DEPTH = 2
    }
}
