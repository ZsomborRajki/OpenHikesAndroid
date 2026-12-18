package app.openhikes.feature.map

import androidx.compose.ui.graphics.ImageBitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.data.FirstRunTipsRepository
import app.openhikes.core.data.OfflineCountryRepository
import app.openhikes.core.data.ProEntitlementRepository
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.map.MapBasemapCoordinator
import app.openhikes.core.map.MapStylePreviewProvider
import app.openhikes.core.model.FirstRunTip
import app.openhikes.core.model.MapAttribution
import app.openhikes.core.model.MapBasemapDecision
import app.openhikes.core.model.MapProviderKeys
import app.openhikes.core.model.MapStyle
import app.openhikes.core.model.MapStyleCatalog
import app.openhikes.core.model.MapStyleTapAction
import app.openhikes.core.model.OfflineCountriesState
import app.openhikes.core.model.ProEntitlement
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Coordinates Map Modes style selection, Hiking Routes toggle, installed Offline Maps summary,
 * attribution credits, and asynchronous raster tile preview loading.
 *
 * OpenHikes Pro styles are selectable only for a subscriber: for anyone Google Play has said "no"
 * to, their cards are locked and open the paywall, and while Play has not answered they wait. A
 * locked style's preview is not loaded either, since a commercial provider bills every tile.
 */
@HiltViewModel
class MapModesViewModel @Inject constructor(
    private val userSettingsRepository: UserSettingsRepository,
    offlineCountryRepository: OfflineCountryRepository,
    private val firstRunTipsRepository: FirstRunTipsRepository,
    private val mapProviderKeys: MapProviderKeys,
    private val previewProvider: MapStylePreviewProvider,
    basemapCoordinator: MapBasemapCoordinator,
    private val proEntitlementRepository: ProEntitlementRepository,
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
        combine(
            userSettingsRepository.userSettings.catch { exception ->
                if (exception is IOException) emit(UserSettings()) else throw exception
            },
            proEntitlementRepository.entitlement
        ) { settings, entitlement -> settings to entitlement },
        offlineCountryRepository.state,
        saveErrorState,
        firstRunTipsRepository.state,
        basemapCoordinator.decision
    ) { (settings, entitlement), offlineState, saveError, tipsState, basemap ->
        buildMapModesUiState(
            settings = settings,
            offlineState = offlineState,
            keys = mapProviderKeys,
            entitlement = entitlement,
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
                entitlement = ProEntitlement.UNKNOWN,
                saveError = false,
                showOfflineMapsTip = firstRunTipsRepository.state.value.isDue(FirstRunTip.OFFLINE_MAPS)
            )
        )

    init {
        loadStylePreviews()
    }

    /** Chooses [styleId], if it is drawable in this build and not a Pro style Pro has not unlocked. */
    fun onSelectStyle(styleId: String) {
        val entitlement = proEntitlementRepository.status.value.entitlement
        val candidate = MapStyleCatalog.all.firstOrNull {
            it.id == styleId && it.isUsable(mapProviderKeys) && entitlement.tapAction(it) == MapStyleTapAction.SELECT
        } ?: return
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
        val rasterStyles = MapStyleCatalog.all.filter {
            TilePreviewSource.from(it, mapProviderKeys) is TilePreviewSource.RasterTiles
        }
        rasterStyles.filterNot { it.requiresPro }.forEach(::loadStylePreview)
        val proStyles = rasterStyles.filter { it.requiresPro }
        if (proStyles.isEmpty()) return
        viewModelScope.launch {
            // A Pro provider bills every tile, so its preview loads only for a subscriber.
            proEntitlementRepository.entitlement.first { it == ProEntitlement.ENTITLED }
            proStyles.forEach(::loadStylePreview)
        }
    }

    private fun loadStylePreview(style: MapStyle) {
        viewModelScope.launch {
            val bitmap = previewProvider.loadPreview(style, previewFrame) ?: return@launch
            previewsState.update { current -> current + (style.id to bitmap) }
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
    entitlement: ProEntitlement,
    saveError: Boolean,
    showOfflineMapsTip: Boolean,
    basemap: MapBasemapDecision? = null
): MapModesUiState {
    val drawnStyle = MapStyleCatalog.renderable(settings.mapStyleId, keys, entitlement)
    // A Pro style chosen while Pro was held stays the hiker's choice when it lapses: its card stays
    // selected, locked, and says the free map is drawn instead. A style this build has no key for
    // is not theirs to buy back, so the map drawn is the one selected, as before.
    val lockedChoice = MapStyleCatalog.style(settings.mapStyleId).takeIf { chosen ->
        chosen.id != drawnStyle.id && chosen.requiresPro && chosen.isUsable(keys) && !entitlement.allows(chosen)
    }
    val selectedStyle = lockedChoice ?: drawnStyle
    val standsIn = basemap?.takeIf { it.chosenStyleId == drawnStyle.id }?.showsDownloadedMapInstead == true
    val usableStyles = MapStyleCatalog.usableStyles(keys)
    val locale = Locale.getDefault()
    val installedNames = offlineState.installed.values
        .map { record -> record.country.localizedName(locale) }
        .sortedWith(String.CASE_INSENSITIVE_ORDER)
    val styles = defaultStyleCards(selectedStyle = selectedStyle, keys = keys, entitlement = entitlement)
    return MapModesUiState(
        styles = styles,
        selectedStyle = selectedStyle,
        showsHikingRoutes = settings.showsHikingRoutes,
        installedCountryNames = installedNames,
        installedByteCount = offlineState.installedByteCount,
        hasMissingApiKeyStyles = keys.hasMissingKeys(),
        hasLockedStyles = styles.any { it.tapAction == MapStyleTapAction.UNLOCK },
        lockedChoice = lockedChoice,
        attribution = MapAttribution.forMapModes(
            selected = drawnStyle,
            showsHikingRoutes = settings.showsHikingRoutes,
            picturedStyles = usableStyles
        ),
        saveError = saveError,
        showOfflineMapsTip = showOfflineMapsTip,
        showsDownloadedMapInstead = standsIn
    )
}
