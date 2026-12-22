package app.openhikes.feature.map

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openhikes.core.model.FirstRunTip
import app.openhikes.core.ui.components.FirstRunTipCard
import app.openhikes.core.ui.format.mapStyleDisplayName
import app.openhikes.core.ui.testing.OpenHikesTestTags

private val SectionSpacing = 14.dp
private val TopListPadding = 4.dp
private val BottomListPadding = 16.dp
private val OfflineTipHorizontalPadding = 16.dp
private val OfflineTipSpacing = 8.dp

/**
 * Stateful Navigation 3 route composable for Map Modes. Shows nothing until the stored choice is
 * read, which takes a moment on every opening: shown before, it would tell a hiker who chose
 * another map that the one the app starts with is selected, and open its row there.
 */
@Composable
fun MapModesRoute(
    onClose: () -> Unit,
    onOpenOfflineMaps: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: MapModesViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val previews by viewModel.previews.collectAsStateWithLifecycle()
    val uriHandler = LocalUriHandler.current

    if (!uiState.isLoaded) {
        // Takes the room the screen will, so the sheet around it keeps its size when it comes.
        Box(modifier = modifier.fillMaxSize())
        return
    }
    MapModesScreen(
        uiState = uiState,
        previews = previews,
        onClose = onClose,
        onSelectStyle = viewModel::onSelectStyle,
        onSetShowsHikingRoutes = viewModel::onSetShowsHikingRoutes,
        onOpenOfflineMaps = {
            viewModel.onOfflineMapsOpened()
            onOpenOfflineMaps()
        },
        onOpenUrl = { url -> runCatching { uriHandler.openUri(url) } },
        onDismissSaveError = viewModel::onDismissSaveError,
        onDismissOfflineMapsTip = viewModel::onDismissOfflineMapsTip,
        modifier = modifier
    )
}

/**
 * Stateless Material 3 Expressive Map Modes screen used across runtime, previews, and tests.
 */
@Composable
fun MapModesScreen(
    uiState: MapModesUiState,
    onClose: () -> Unit,
    onSelectStyle: (String) -> Unit,
    onSetShowsHikingRoutes: (Boolean) -> Unit,
    onOpenOfflineMaps: () -> Unit,
    onOpenUrl: (String) -> Unit,
    modifier: Modifier = Modifier,
    previews: Map<String, ImageBitmap> = emptyMap(),
    onDismissSaveError: () -> Unit = {},
    onDismissOfflineMapsTip: () -> Unit = {}
) {
    Column(modifier = modifier.fillMaxSize()) {
        MapModesTopBar(onClose = onClose)
        // Above the list rather than in it, so the error is seen and read out however far it is scrolled.
        if (uiState.saveError) {
            MapModesSaveErrorBanner(
                failureCount = uiState.saveFailureCount,
                onDismiss = onDismissSaveError,
                modifier = Modifier.padding(vertical = TopListPadding)
            )
        }
        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .testTag(OpenHikesTestTags.MAP_MODES_SCREEN),
            contentPadding = PaddingValues(top = TopListPadding, bottom = BottomListPadding),
            verticalArrangement = Arrangement.spacedBy(SectionSpacing)
        ) {
            item(key = "map-styles") {
                MapStylePickerSection(
                    styles = uiState.styles,
                    selectedStyleId = uiState.selectedStyle.id,
                    selectedIndex = uiState.selectedStyleIndex,
                    previews = previews,
                    onSelectStyle = onSelectStyle
                )
            }
            if (uiState.showsDownloadedMapInstead) {
                item(key = "downloaded-map-instead") {
                    MapModesDownloadedMapNote(styleName = mapStyleDisplayName(uiState.selectedStyle.id))
                }
            }
            item(key = "hiking-routes") {
                HikingRoutesSection(
                    showsHikingRoutes = uiState.showsHikingRoutes,
                    onSetShowsHikingRoutes = onSetShowsHikingRoutes
                )
            }
            item(key = "offline-maps") {
                OfflineMapsItem(uiState, onOpenOfflineMaps, onDismissOfflineMapsTip)
            }
            item(key = "footer") {
                MapModesFooter(
                    attribution = uiState.attribution,
                    onOpenUrl = onOpenUrl
                )
            }
        }
    }
}

@Composable
private fun OfflineMapsItem(uiState: MapModesUiState, onOpenOfflineMaps: () -> Unit, onDismissTip: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(OfflineTipSpacing)) {
        if (uiState.showOfflineMapsTip) {
            FirstRunTipCard(
                tip = FirstRunTip.OFFLINE_MAPS,
                onDismiss = onDismissTip,
                modifier = Modifier.padding(horizontal = OfflineTipHorizontalPadding)
            )
        }
        MapModesOfflineMapsRow(
            installedCountryNames = uiState.installedCountryNames,
            installedByteCount = uiState.installedByteCount,
            onOpenOfflineMaps = onOpenOfflineMaps
        )
    }
}
