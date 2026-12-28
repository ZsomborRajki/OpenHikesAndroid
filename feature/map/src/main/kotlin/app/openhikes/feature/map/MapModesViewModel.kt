package app.openhikes.feature.map

import androidx.compose.ui.graphics.ImageBitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.data.FirstRunTipsRepository
import app.openhikes.core.data.OfflineCountryRepository
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.location.LocationFeed
import app.openhikes.core.map.MapBasemapCoordinator
import app.openhikes.core.map.MapStylePreviewProvider
import app.openhikes.core.model.FirstRunTip
import app.openhikes.core.model.MapAttribution
import app.openhikes.core.model.MapBasemapDecision
import app.openhikes.core.model.MapStyle
import app.openhikes.core.model.MapStyleCatalog
import app.openhikes.core.model.OfflineCountriesState
import app.openhikes.core.model.TilePreviewFrame
import app.openhikes.core.model.TilePreviewSource
import app.openhikes.core.model.UserSettings
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.IOException
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Coordinates Map Modes style selection, Hiking Routes toggle, installed Offline Maps summary,
 * attribution credits, and the maps drawn on the style cards.
 */
@HiltViewModel
class MapModesViewModel @Inject constructor(
    private val userSettingsRepository: UserSettingsRepository,
    offlineCountryRepository: OfflineCountryRepository,
    private val firstRunTipsRepository: FirstRunTipsRepository,
    private val previewProvider: MapStylePreviewProvider,
    private val locationFeed: LocationFeed,
    basemapCoordinator: MapBasemapCoordinator,
    @DefaultDispatcher defaultDispatcher: CoroutineDispatcher
) : ViewModel() {
    private val saveErrorState = MutableStateFlow(SaveErrorState())
    private val previewsState = MutableStateFlow<Map<String, ImageBitmap>>(emptyMap())
    private var previewFrame: TilePreviewFrame? = null

    /**
     * The maps drawn on the style cards, by style ID. They are drawn only while something shows them,
     * so nothing is asked for around the hiker once the app has left the screen, and a card that
     * could not be drawn is tried again on return.
     */
    val previews: StateFlow<Map<String, ImageBitmap>> = previewsState.asStateFlow()

    init {
        viewModelScope.launch {
            previewsState.subscriptionCount
                .map { it > 0 }
                .distinctUntilChanged()
                .collectLatest { visible ->
                    if (visible && hasPreviewViewers()) loadStylePreviews()
                }
        }
    }

    // A queued lookup or card can resume before collectLatest processes the last viewer leaving.
    private fun hasPreviewViewers(): Boolean = previewsState.subscriptionCount.value > 0

    val uiState: StateFlow<MapModesUiState> = combine(
        userSettingsRepository.userSettings.catch { exception ->
            if (exception is IOException) emit(UserSettings()) else throw exception
        },
        offlineCountryRepository.state,
        saveErrorState,
        firstRunTipsRepository.state,
        basemapCoordinator.decision
    ) { settings, offlineState, saveError, tipsState, basemap ->
        buildMapModesUiState(
            settings = settings,
            offlineState = offlineState,
            saveError = saveError,
            showOfflineMapsTip = tipsState.isDue(FirstRunTip.OFFLINE_MAPS),
            basemap = basemap
        )
    }
        .flowOn(defaultDispatcher)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            initialValue = MapModesUiState(isLoaded = false)
        )

    fun onSelectStyle(styleId: String) {
        val candidate = MapStyleCatalog.all.firstOrNull { it.id == styleId } ?: return
        viewModelScope.launch {
            try {
                userSettingsRepository.setMapStyleId(candidate.id)
                clearSaveError()
            } catch (_: IOException) {
                showSaveError()
            }
        }
    }

    fun onSetShowsHikingRoutes(enabled: Boolean) {
        viewModelScope.launch {
            try {
                userSettingsRepository.setShowsHikingRoutes(enabled)
                clearSaveError()
            } catch (_: IOException) {
                showSaveError()
            }
        }
    }

    fun onDismissSaveError() {
        clearSaveError()
    }

    private fun showSaveError() {
        saveErrorState.update { SaveErrorState(isShown = true, failureCount = it.failureCount + 1) }
    }

    private fun clearSaveError() {
        saveErrorState.update { it.copy(isShown = false) }
    }

    fun onOfflineMapsOpened() {
        firstRunTipsRepository.markUsed(FirstRunTip.OFFLINE_MAPS)
    }

    fun onDismissOfflineMapsTip() {
        firstRunTipsRepository.dismiss(FirstRunTip.OFFLINE_MAPS)
    }

    /**
     * Draws every card from its own map around the hiker, as on iOS. The position is read once and
     * not followed: a card is a sample of a map, and its ground changes only at a tile's edge. Where
     * the hiker is now is asked for first; if that takes too long, the last place known will do.
     *
     * Map Modes never asks for location. While the app may not read it, or knows no position, the
     * vector maps keep their swatches and the raster maps show the fixed valley of
     * [TilePreviewFrame.FALLBACK_COORDINATE].
     */
    private suspend fun loadStylePreviews() = coroutineScope {
        val fresh = withTimeoutOrNull(FRESH_POSITION_LIMIT_MILLIS) { locationFeed.requestFreshCoordinate() }
        if (!hasPreviewViewers()) return@coroutineScope
        val hiker = fresh ?: locationFeed.lastKnownCoordinate()
        val frame = TilePreviewFrame.around(hiker)
        val styles = MapStyleCatalog.all.filter { style ->
            hiker != null || TilePreviewSource.from(style) is TilePreviewSource.RasterTiles
        }
        // Even in the fallback valley, losing location makes the vector cards ineligible.
        val styleIds = styles.map { it.id }
        previewsState.update { pictures ->
            if (previewFrame == frame) pictures.filterKeys(styleIds::contains) else emptyMap()
        }
        previewFrame = frame
        styles.forEach { style -> launch { loadStylePreview(style, frame) } }
    }

    private suspend fun loadStylePreview(style: MapStyle, frame: TilePreviewFrame) {
        if (!hasPreviewViewers()) return
        val bitmap = previewProvider.loadPreview(style, frame) ?: return
        previewsState.update { pictures -> pictures + (style.id to bitmap) }
    }

    private companion object {
        const val STOP_TIMEOUT_MILLIS = 5_000L

        /** How long the cards wait for a new position before they are drawn around the last one known. */
        const val FRESH_POSITION_LIMIT_MILLIS = 5_000L
    }
}

private data class SaveErrorState(val isShown: Boolean = false, val failureCount: Int = 0)

private fun buildMapModesUiState(
    settings: UserSettings,
    offlineState: OfflineCountriesState,
    saveError: SaveErrorState,
    showOfflineMapsTip: Boolean,
    basemap: MapBasemapDecision
): MapModesUiState {
    val selectedStyle = MapStyleCatalog.style(settings.mapStyleId)
    val standsIn = basemap.chosenStyleId == selectedStyle.id && basemap.showsDownloadedMapInstead
    val locale = Locale.getDefault()
    val installedNames = offlineState.installed.values
        .map { record -> record.country.localizedName(locale) }
        .sortedWith(String.CASE_INSENSITIVE_ORDER)
    return MapModesUiState(
        styles = defaultStyleCards(selectedStyle = selectedStyle),
        selectedStyle = selectedStyle,
        showsHikingRoutes = settings.showsHikingRoutes,
        installedCountryNames = installedNames,
        installedByteCount = offlineState.installedByteCount,
        attribution = MapAttribution.forMapModes(
            selected = selectedStyle,
            showsHikingRoutes = settings.showsHikingRoutes
        ),
        saveError = saveError.isShown,
        saveFailureCount = saveError.failureCount,
        showOfflineMapsTip = showOfflineMapsTip,
        showsDownloadedMapInstead = standsIn
    )
}
