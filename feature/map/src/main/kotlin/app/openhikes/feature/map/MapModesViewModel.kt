package app.openhikes.feature.map

import androidx.compose.ui.graphics.ImageBitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.data.FirstRunTipsRepository
import app.openhikes.core.data.OfflineCountryRepository
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.map.MapBasemapCoordinator
import app.openhikes.core.map.MapStylePreviewProvider
import app.openhikes.core.model.FirstRunTip
import app.openhikes.core.model.MapAttribution
import app.openhikes.core.model.MapBasemapDecision
import app.openhikes.core.model.MapProviderKeys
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Coordinates Map Modes style selection, Hiking Routes toggle, installed Offline Maps summary,
 * attribution credits, and asynchronous raster tile preview loading.
 */
@HiltViewModel
class MapModesViewModel @Inject constructor(
    private val userSettingsRepository: UserSettingsRepository,
    offlineCountryRepository: OfflineCountryRepository,
    private val firstRunTipsRepository: FirstRunTipsRepository,
    private val mapProviderKeys: MapProviderKeys,
    private val previewProvider: MapStylePreviewProvider,
    basemapCoordinator: MapBasemapCoordinator,
    @DefaultDispatcher defaultDispatcher: CoroutineDispatcher
) : ViewModel() {
    /**
     * Fixed Alpine sample block (Königssee valley) used for automatic style card previews so
     * opening Map Modes never discloses the hiker's device location to unselected third-party tile
     * hosts and always reuses the persistent HTTP tile cache.
     */
    val previewFrame: TilePreviewFrame = TilePreviewFrame.around(
        coordinate = TilePreviewFrame.FALLBACK_COORDINATE
    )

    private val saveErrorState = MutableStateFlow(false)
    private val previewsState = MutableStateFlow<Map<String, ImageBitmap>>(emptyMap())

    val previews: StateFlow<Map<String, ImageBitmap>> = previewsState.asStateFlow()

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
            keys = mapProviderKeys,
            saveError = saveError,
            showOfflineMapsTip = tipsState.isDue(FirstRunTip.OFFLINE_MAPS),
            basemap = basemap
        )
    }
        .flowOn(defaultDispatcher)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            initialValue = buildMapModesUiState(
                settings = UserSettings(),
                offlineState = offlineCountryRepository.state.value,
                keys = mapProviderKeys,
                saveError = false,
                showOfflineMapsTip = firstRunTipsRepository.state.value.isDue(FirstRunTip.OFFLINE_MAPS)
            )
        )

    init {
        loadStylePreviews()
    }

    fun onSelectStyle(styleId: String) {
        val candidate = MapStyleCatalog.all.firstOrNull { it.id == styleId && it.isUsable(mapProviderKeys) }
            ?: return
        viewModelScope.launch {
            try {
                userSettingsRepository.setMapStyleId(candidate.id)
                saveErrorState.value = false
            } catch (_: IOException) {
                saveErrorState.value = true
            }
        }
    }

    fun onSetShowsHikingRoutes(enabled: Boolean) {
        viewModelScope.launch {
            try {
                userSettingsRepository.setShowsHikingRoutes(enabled)
                saveErrorState.value = false
            } catch (_: IOException) {
                saveErrorState.value = true
            }
        }
    }

    fun onDismissSaveError() {
        saveErrorState.value = false
    }

    fun onOfflineMapsOpened() {
        firstRunTipsRepository.markUsed(FirstRunTip.OFFLINE_MAPS)
    }

    fun onDismissOfflineMapsTip() {
        firstRunTipsRepository.dismiss(FirstRunTip.OFFLINE_MAPS)
    }

    private fun loadStylePreviews() {
        for (style in MapStyleCatalog.all) {
            if (TilePreviewSource.from(style, mapProviderKeys) !is TilePreviewSource.RasterTiles) continue
            viewModelScope.launch {
                val bitmap = previewProvider.loadPreview(style, previewFrame) ?: return@launch
                previewsState.update { current -> current + (style.id to bitmap) }
            }
        }
    }

    private companion object {
        const val STOP_TIMEOUT_MILLIS = 5_000L
    }
}

private fun buildMapModesUiState(
    settings: UserSettings,
    offlineState: OfflineCountriesState,
    keys: MapProviderKeys,
    saveError: Boolean,
    showOfflineMapsTip: Boolean,
    basemap: MapBasemapDecision? = null
): MapModesUiState {
    val selectedStyle = MapStyleCatalog.renderable(settings.mapStyleId, keys)
    val standsIn = basemap?.takeIf { it.chosenStyleId == selectedStyle.id }?.showsDownloadedMapInstead == true
    val usableStyles = MapStyleCatalog.usableStyles(keys)
    val locale = Locale.getDefault()
    val installedNames = offlineState.installed.values
        .map { record -> record.country.localizedName(locale) }
        .sortedWith(String.CASE_INSENSITIVE_ORDER)
    return MapModesUiState(
        styles = defaultStyleCards(selectedStyle = selectedStyle, keys = keys),
        selectedStyle = selectedStyle,
        showsHikingRoutes = settings.showsHikingRoutes,
        installedCountryNames = installedNames,
        installedByteCount = offlineState.installedByteCount,
        hasMissingApiKeyStyles = keys.hasMissingKeys(),
        attribution = MapAttribution.forMapModes(
            selected = selectedStyle,
            showsHikingRoutes = settings.showsHikingRoutes,
            picturedStyles = usableStyles
        ),
        saveError = saveError,
        showOfflineMapsTip = showOfflineMapsTip,
        showsDownloadedMapInstead = standsIn
    )
}
