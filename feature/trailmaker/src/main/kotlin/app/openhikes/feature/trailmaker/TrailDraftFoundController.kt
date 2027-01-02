package app.openhikes.feature.trailmaker

import app.openhikes.core.common.ControlSaveOutcome
import app.openhikes.core.common.ControlSaves
import app.openhikes.core.common.photos.PhotoCreditNotice
import app.openhikes.core.data.PlaceSymbolFilterSaves
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.map.MapCommonsPhotoPinItem
import app.openhikes.core.map.MapPlacePin
import app.openhikes.core.map.MapSearchAreaPillState
import app.openhikes.core.map.MapTrailPlacesOverlay
import app.openhikes.core.map.TrailPlacesClaim
import app.openhikes.core.map.TrailPlacesMapInteractionHandler
import app.openhikes.core.model.CommonsAreaPhotoGroup
import app.openhikes.core.model.CommonsTrailPhoto
import app.openhikes.core.model.CommunitySearchArea
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.TrailDraftEngine
import app.openhikes.core.model.TrailDraftSelection
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.model.TrailPointQuery
import app.openhikes.core.model.UserSettings
import app.openhikes.core.model.drawnAmong
import app.openhikes.core.model.placesShown
import app.openhikes.core.ui.navigation.TrailMakerRoute
import java.io.IOException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * The places and photos *Search This Area* finds for a drawing: the chips that choose their kinds, the
 * searches, and what the map and the sheet show of them. The places found are the [engine]'s, kept
 * with the drawing; the photos are only held here.
 *
 * The card of a place or a photo belongs to the screen's one selection, so a tap on either only
 * reports it, through [onOpened].
 */
@Suppress("LongParameterList", "TooManyFunctions")
internal class TrailDraftFoundController(
    private val scope: CoroutineScope,
    private val engine: TrailDraftEngine,
    private val sources: TrailMakerPlaceSources,
    private val userSettingsRepository: UserSettingsRepository,
    private val stopWords: TrailStopWords,
    defaultDispatcher: CoroutineDispatcher,
    private val canMutateDraft: () -> Boolean,
    private val ownsMap: () -> Boolean,
    private val onOpened: (TrailDraftSelection) -> Unit,
    private val onPlacesAdded: () -> Unit,
    private val onPhotosChanged: () -> Unit,
    private val onStateChanged: () -> Unit
) {
    /** The kinds of place the app-wide chips ask for; see [TrailMakerAction.TogglePlaceKind]. */
    var shownPlaceSymbols: Set<TrailPlaceSymbol> = TrailPointQuery.searchableSymbols.toSet()
        private set

    private var shownFilterOverrides: Map<TrailPlaceSymbol, Boolean> = emptyMap()
    private var failedFilterSymbols: Set<TrailPlaceSymbol> = emptySet()
    private var photoSaveFailed = false
    private val photoSaves = ControlSaves(scope, mapOf(Unit to ::writePhotosShown))
    private val filterSaves = PlaceSymbolFilterSaves(scope, userSettingsRepository)
    private var canSearchVisibleArea: Boolean = false
    private var publishedPlaces: PublishedPlaces? = null
    private var placeRowsCache: Pair<PlaceRowsKey, List<TrailFoundPlaceRow>>? = null

    /** Trail Maker's *Photos* chip, the app-wide choice; see [TrailMakerAction.SetPhotosShown]. */
    private var photosShown: Boolean = true

    /** The photos' pins as the map draws them: one for each spot. */
    var photoPins: List<MapCommonsPhotoPinItem> = emptyList()
        private set

    private var photoRowsCache: Pair<PhotoRowsKey, List<TrailFoundPhotoRow>>? = null

    private val placeFinder = TrailDraftPlaceFinder(
        scope = scope,
        sources = sources,
        defaultDispatcher = defaultDispatcher,
        routeProvider = { engine.routeCoordinates },
        foundProvider = { engine.places },
        onFound = ::onPlacesFound,
        onStateChanged = ::publishWithState
    )

    private val photoFinder = TrailDraftPhotoFinder(
        scope = scope,
        source = sources.commonsPhotoSource,
        staging = sources.photoStaging,
        onChanged = ::publishPhotos
    )

    private val foundAlongLine = TrailDraftFoundAlongLine(
        scope = scope,
        engine = engine,
        defaultDispatcher = defaultDispatcher,
        onLanded = onStateChanged
    )

    /**
     * Taps on the found places' pins. A long press on a pin opens the place too, rather than
     * dropping a pin under it: the pin takes the press before the map does.
     */
    private val placesInteractionHandler = object : TrailPlacesMapInteractionHandler {
        override fun onTapPlacePin(placeId: String) = openFoundPlace(placeId)

        override fun onTapCandidatePin(placeId: String) = openFoundPlace(placeId)
    }

    val placesOfShownKinds: List<TrailPoint>
        get() = engine.places.mapNotNull { it.drawnAmong(shownPlaceSymbols) }

    val shownPhotos: List<CommonsTrailPhoto>
        get() = if (photosShown) photoFinder.photos else emptyList()

    fun photo(photoId: String): CommonsTrailPhoto? = photoFinder.photo(photoId)

    fun spotOf(photoId: String): CommonsAreaPhotoGroup? = photoFinder.spotOf(photoId)

    /** Keeps the photos' files for [save], whatever happens to the drawing meanwhile. */
    fun keepFilesFor(save: Job) {
        photoFinder.keepFilesFor(save)
    }

    fun observeSaves() {
        scope.launch {
            combine(photoSaves.shownValues, photoSaves.failedControls) { _, failures -> failures.isNotEmpty() }
                .collect { failed ->
                    photoSaveFailed = failed
                    onStateChanged()
                }
        }
        scope.launch {
            combine(filterSaves.shownValues, filterSaves.failedSymbols) { shown, failed ->
                shown to failed
            }.collect { (shown, failed) ->
                shownFilterOverrides = shown
                failedFilterSymbols = failed
                onStateChanged()
            }
        }
    }

    fun observeSearchableArea() {
        scope.launch {
            // Coarse: emits only when the map crosses the ceiling a search may ask about.
            sources.cameraTracker.canSearchVisibleArea.collect { searchable ->
                canSearchVisibleArea = searchable
                publishWithState()
            }
        }
    }

    /** Takes over the stored choices, and answers whether the map has to be drawn again for them. */
    fun onSettings(settings: UserSettings): Boolean {
        val redrawsMap = shownPlaceSymbols != settings.shownSearchPlaceSymbols ||
            photosShown != settings.trailPhotosShown
        shownPlaceSymbols = settings.shownSearchPlaceSymbols
        filterSaves.onStored(settings.shownSearchPlaceSymbols)
        if (shownPlaceSymbols.isEmpty() && placeFinder.isSearching) placeFinder.cancel()
        if (photosShown && !settings.trailPhotosShown) hidePhotos()
        photosShown = settings.trailPhotosShown
        photoSaves.onStored(Unit, photosShown)
        photoSaves.dismissFailure(Unit, photosShown)
        return redrawsMap
    }

    /** Withdraws the searches still out and keeps what was found, for a save. */
    fun cancelSearches() {
        placeFinder.cancel()
        photoFinder.cancel()
    }

    /** Forgets the photos and the searches with the drawing they were for, whose places the [engine] clears. */
    fun reset() {
        placeFinder.cancel()
        photoFinder.clear()
        photoPins = emptyList()
        foundAlongLine.reset()
        publishedPlaces = null
    }

    fun leaveMap() {
        sources.overlayState.clearClaim(TrailMakerRoute)
    }

    private suspend fun writePhotosShown(shown: Boolean): ControlSaveOutcome = try {
        userSettingsRepository.setTrailPhotosShown(shown)
        ControlSaveOutcome.SAVED
    } catch (_: IOException) {
        ControlSaveOutcome.FAILED
    }

    fun onAction(action: TrailMakerAction.Places) {
        when (action) {
            is TrailMakerAction.TogglePlaceKind -> filterSaves.toggle(action.symbol, action.visible)
            TrailMakerAction.RetryPlaceKindSaves -> {
                filterSaves.retryFailed()
                photoSaves.retryFailed()
            }
            TrailMakerAction.DismissPlaceKindSaveError -> {
                filterSaves.dismissFailures()
                photoSaves.dismissFailures()
            }
            is TrailMakerAction.OpenFoundPlace -> openFoundPlace(action.placeId)
            is TrailMakerAction.SetPhotosShown -> photoSaves.save(Unit, action.shown)
            is TrailMakerAction.OpenFoundPhoto -> openFoundPhoto(action.photoId)
        }
    }

    /**
     * The *Photos* chip turned off: the photos found leave the map and their files are deleted, as
     * on iOS, and a photo's card closes. Turned on again, the pill brings them back.
     */
    private fun hidePhotos() {
        photoFinder.clear()
        publishPhotos()
    }

    private fun publishPhotos() {
        photoPins = photoFinder.spots.map { spot ->
            val cover = spot.cover
            MapCommonsPhotoPinItem(
                groupId = spot.id,
                coordinate = spot.coordinate,
                coverFilePath = cover.localFilePath,
                count = spot.count,
                spokenLabel = if (spot.count > 1) {
                    stopWords.photoCount(spot.count)
                } else {
                    PhotoCreditNotice.of(cover.credit, stopWords.photoCredit)?.line ?: stopWords.photoCount(1)
                }
            )
        }
        onPhotosChanged()
        publishWithState()
    }

    private fun openFoundPhoto(photoId: String) {
        if (canMutateDraft() && photoFinder.photo(photoId) != null) {
            onOpened(TrailDraftSelection.Photo(photoId))
        }
    }

    /** Opens the cover of a spot's pin. */
    fun openSpot(groupId: String) {
        photoFinder.spot(groupId)?.let { openFoundPhoto(it.cover.id) }
    }

    /**
     * *Search This Area*: asks only when the hiker taps, about the map as it is at the tap, for the
     * kinds of place switched on and, with the *Photos* chip on, for Commons photos. Refused while
     * either search from the last tap is still out.
     */
    private fun searchVisibleArea() {
        if (!canMutateDraft() || placeFinder.isSearching || photoFinder.isSearching) return
        val area = sources.cameraTracker.currentSearchableArea() ?: return
        if (shownPlaceSymbols.isEmpty()) {
            placeFinder.forgetNotice()
        } else {
            placeFinder.searchVisibleArea(
                symbols = shownPlaceSymbols,
                area = area
            )
        }
        if (photosShown) {
            photoFinder.search(CommunitySearchArea(center = area.center, radiusMeters = area.radiusMeters))
        }
        publishWithState()
    }

    /**
     * What a search found joins the drawing, each place once, and is written with it so the pins
     * come back after the app is closed in the background.
     */
    private fun onPlacesFound(found: List<TrailPoint>) {
        if (!canMutateDraft()) return
        if (engine.addPlaces(found).isNotEmpty()) onPlacesAdded()
    }

    private fun openFoundPlace(placeId: String) {
        if (canMutateDraft() && engine.foundPlace(placeId) != null) {
            onOpened(TrailDraftSelection.Place(placeId))
        }
    }

    private fun publishWithState() {
        publish()
        onStateChanged()
    }

    /**
     * The found places' pins and *Search This Area* on the map, under Trail Maker's route key so
     * they leave the map with the maker and give way to a screen pushed over it. Not on a pin drag's
     * every move: the pins only change when the stops, the places or the chips do. The rows in the
     * sheet are measured again here too, for the same reason; see [TrailDraftFoundAlongLine].
     */
    fun publish() {
        foundAlongLine.refresh(shownPlaceSymbols, photoFinder.photos)
        val pins = engine.placesShown(shownPlaceSymbols).map { place ->
            MapPlacePin(
                id = place.id,
                coordinate = place.coordinate,
                symbol = place.symbolKind,
                name = place.name,
                isCandidate = true
            )
        }
        val isSearching = placeFinder.isSearching || photoFinder.isSearching
        val pill = PublishedPill(
            isVisible = (placeFinder.isAvailable && shownPlaceSymbols.isNotEmpty()) ||
                (photoFinder.isAvailable && photosShown),
            isSearching = isSearching,
            isEnabled = canSearchVisibleArea && !isSearching && canMutateDraft()
        )
        val next = PublishedPlaces(pins, pill)
        if (next == publishedPlaces) return
        publishedPlaces = next
        if (!ownsMap()) return
        sources.overlayState.setClaim(
            TrailPlacesClaim(
                routeKey = TrailMakerRoute,
                overlay = MapTrailPlacesOverlay(candidates = pins),
                handler = placesInteractionHandler,
                searchAreaPill = MapSearchAreaPillState(
                    isVisible = pill.isVisible,
                    isSearching = pill.isSearching,
                    isEnabled = pill.isEnabled,
                    onSearchArea = ::searchVisibleArea
                )
            )
        )
    }

    fun uiState(): TrailMakerPlacesState {
        val key = PlaceRowsKey(foundAlongLine.places, shownPlaceSymbols, engine.coordinates)
        val rows = placeRowsCache?.takeIf { it.first == key }?.second
            ?: foundPlaceRows(engine, shownPlaceSymbols, key.found).also { placeRowsCache = key to it }
        val photoKey = PhotoRowsKey(photoFinder.spots, foundAlongLine.photos)
        val photoRows = photoRowsCache?.takeIf { it.first == photoKey }?.second
            ?: foundPhotoRows(photoKey.spots, photoKey.passed).also { photoRowsCache = photoKey to it }
        return TrailMakerPlacesState(
            isAvailable = placeFinder.isAvailable || photoFinder.isAvailable,
            shownSymbols = filterSaves.resolveShownSymbols(shownPlaceSymbols, shownFilterOverrides),
            failedSymbols = failedFilterSymbols,
            isSearching = placeFinder.isSearching || photoFinder.isSearching,
            canSearchArea = canSearchVisibleArea,
            notice = TrailPlaceSearchNotices.combined(
                places = placeFinder.notice,
                photos = photoFinder.answer.takeIf { photosShown },
                placesAsked = placeFinder.isAvailable && shownPlaceSymbols.isNotEmpty()
            ),
            rows = rows,
            photosAvailable = photoFinder.isAvailable,
            photosShown = photoSaves.shownValue(Unit, photosShown),
            photoSaveFailed = photoSaveFailed,
            photoRows = photoRows
        )
    }

    private data class PublishedPill(val isVisible: Boolean, val isSearching: Boolean, val isEnabled: Boolean)

    private data class PublishedPlaces(val pins: List<MapPlacePin>, val pill: PublishedPill)

    private data class PhotoRowsKey(val spots: List<CommonsAreaPhotoGroup>, val passed: Map<String, Boolean>)

    private data class PlaceRowsKey(
        val found: FoundPlacesAlongLine,
        val shown: Set<TrailPlaceSymbol>,
        val stops: List<GeoCoordinate>
    )
}
