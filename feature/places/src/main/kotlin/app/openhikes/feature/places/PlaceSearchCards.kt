package app.openhikes.feature.places

import androidx.lifecycle.SavedStateHandle
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.WikidataPlaceLookup
import app.openhikes.core.map.PhotoCaptureController
import app.openhikes.core.map.PhotoCaptureSubject
import app.openhikes.core.map.TrailPlacesMapInteractionHandler
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.TrailPlaceRow
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.model.WikidataPlace
import app.openhikes.core.ui.haptics.InteractionHaptic
import app.openhikes.core.ui.haptics.InteractionHaptics
import app.openhikes.core.ui.navigation.HikeScopedRoute
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal data class PlaceCardState(
    val selectedId: String?,
    val wikidata: WikidataPlace?,
    val showSaveRefusal: Boolean,
    val share: PlaceShareState
)

/** One per search route. Keep only the selected ID across restoration and resolve it against live rows. */
@Suppress("LongParameterList", "TooManyFunctions")
internal class PlaceSearchCards(
    private val scope: CoroutineScope,
    savedState: SavedStateHandle,
    private val hikeRepository: HikeRepository,
    wikidataPlaceLookup: WikidataPlaceLookup,
    private val photoCaptureController: PhotoCaptureController,
    private val routeKey: HikeScopedRoute,
    private val depth: Int,
    private val held: () -> List<TrailPoint>,
    private val found: () -> List<TrailPlaceRow>,
    private val shownSymbols: () -> Set<TrailPlaceSymbol>
) : TrailPlacesMapInteractionHandler {
    private val selectedId = savedState.getMutableStateFlow<String?>("selectedPlaceId", null)
    private val lookup = SelectedPlaceWikidataLookup(scope, wikidataPlaceLookup)
    private val saveRefused = MutableStateFlow(false)
    private val share = MutableStateFlow(PlaceShareState())
    private val longPress = MutableStateFlow<GeoCoordinate?>(null)
    private val feedback = InteractionHaptics()
    val haptics = feedback.changes
    val pendingLongPressCoordinate = longPress.asStateFlow()
    val state = combine(selectedId, lookup.place, saveRefused, share, ::PlaceCardState)

    fun resolve(
        state: PlaceCardState,
        heldRows: List<TrailPlaceRow>,
        foundRows: List<TrailPlaceRow>,
        photos: List<HikePhoto>,
        shownSymbols: Set<TrailPlaceSymbol>
    ): SelectedAroundCard? {
        // A combined snapshot can still describe a card that just closed or another selection.
        if (state.selectedId != selectedId.value) return null
        val card = SelectedAroundCard.of(state.selectedId, heldRows, foundRows, state.wikidata, photos)
        // Restoring an ID, refreshing a result and adding it to the hike can each change
        // the displayed item without a tap. Only the current search may start a lookup.
        if (foundRows === found()) lookup.select(card?.row?.place?.osm?.wikidata)
        return if (card == null || card.isOnHike) card else card.copy(row = card.row.asShown(shownSymbols))
    }

    /** As the list and the map draw it, or as it was found once every kind it is has been switched off. */
    private fun TrailPlaceRow.asShown(symbols: Set<TrailPlaceSymbol>) = drawnAmong(symbols) ?: this

    override fun onTapPlacePin(placeId: String) = select(placeId, fromPin = true)
    override fun onTapCandidatePin(placeId: String) = select(placeId, fromPin = true)
    override fun onLongPressMap(coordinate: GeoCoordinate) {
        longPress.value = coordinate
        feedback.signal(InteractionHaptic.PIN_DROPPED)
    }

    fun consumeLongPressCoordinate(): GeoCoordinate? = longPress.getAndUpdate { null }

    private fun candidate(placeId: String) = found().firstOrNull { it.id == placeId }?.asShown(shownSymbols())?.place

    fun select(placeId: String, fromPin: Boolean = false) {
        val changed = selectedId.value != placeId
        selectedId.value = placeId
        val place = held().firstOrNull { it.id == placeId } ?: candidate(placeId)
        lookup.select(place?.osm?.wikidata)
        if (fromPin && changed && place != null) feedback.signal(InteractionHaptic.TARGET_HIT)
    }

    fun close() {
        selectedId.value = null
        lookup.clear()
    }

    fun clearLookup() = lookup.clear()

    fun add(placeId: String) {
        val place = candidate(placeId) ?: return
        scope.launch {
            val result = hikeRepository.addPlace(routeKey.hikeId, place)
            if (result.isFailure) {
                saveRefused.value = true
            } else if (result.getOrNull() == true) {
                feedback.signal(InteractionHaptic.TARGET_HIT)
            }
        }
    }

    fun dismissSaveRefusal() {
        saveRefused.value = false
    }

    // A launcher can return after another place opens. Capture the displayed row, including its
    // held ID when the original search result has since been added to the hike.
    private fun SelectedAroundCard.subject(): PhotoCaptureSubject {
        val place = row.place
        return PhotoCaptureSubject(routeKey, depth, routeKey.hikeId, place.id) { place.coordinate }
    }

    fun takePhoto(card: SelectedAroundCard?) {
        if (card != null) photoCaptureController.requestCamera(card.subject())
    }

    fun addPhotos(card: SelectedAroundCard?) {
        if (card != null) photoCaptureController.requestLibrary(card.subject())
    }

    suspend fun loadPhotoThumbnailBytes(photo: HikePhoto): ByteArray? = hikeRepository.readPhotoThumbnailBytes(photo)

    fun requestShare(card: SelectedAroundCard?, title: String) {
        val place = card?.row?.place ?: return
        share.update { current ->
            if (current.pending != null) {
                current
            } else {
                PlaceShareState(
                    pending = PendingPlaceShare(title = title, coordinate = place.coordinate, osmUrl = place.osm?.url)
                )
            }
        }
    }

    /** Claim before launching. A recreated route may still see a stale pending share in UI state. */
    fun openPendingShare(open: (PendingPlaceShare) -> Boolean) {
        val pending = share.getAndUpdate { it.copy(pending = null) }.pending ?: return
        if (!open(pending)) share.update { it.copy(hasFailed = true) }
    }

    fun dismissShareFailure() {
        share.update { it.copy(hasFailed = false) }
    }
}
