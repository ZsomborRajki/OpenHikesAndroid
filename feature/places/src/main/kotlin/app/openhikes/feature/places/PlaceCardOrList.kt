package app.openhikes.feature.places

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.ui.navigation.RouteBackHandler

@Composable
internal fun PlaceCardEffects(
    cards: PlaceSearchCards,
    coordinate: GeoCoordinate?,
    pendingShare: PendingPlaceShare?,
    onAddOwnPlace: (GeoCoordinate) -> Unit,
    openShareSheet: (Context, PendingPlaceShare) -> Boolean
) {
    val context = LocalContext.current
    LaunchedEffect(cards, coordinate) {
        if (coordinate != null) cards.consumeLongPressCoordinate()?.let(onAddOwnPlace)
    }
    LaunchedEffect(cards, pendingShare) {
        if (pendingShare != null) cards.openPendingShare { openShareSheet(context, it) }
    }
}

@Suppress("LongParameterList")
@Composable
internal fun PlaceCardOrList(
    selected: SelectedAroundCard?,
    distanceUnit: DistanceUnit,
    itemOf: (String) -> Int?,
    onAddPlace: (String) -> Unit,
    onShareCard: (String) -> Unit,
    onCloseCard: () -> Unit,
    onOpenUrl: (String) -> Unit,
    loadPhotoThumbnailBytes: suspend (HikePhoto) -> ByteArray?,
    onTakeCardPhoto: () -> Unit,
    onAddCardPhotos: () -> Unit,
    onOpenPhoto: (String) -> Unit,
    list: @Composable (PlaceListReturn) -> Unit
) {
    val listReturn = rememberPlaceListReturn()
    if (selected != null) {
        // While another screen fades in over this one, Back is for that screen already.
        RouteBackHandler(onBack = onCloseCard)
        PlaceAroundCardOverlay(
            row = selected.row,
            isOnHike = selected.isOnHike,
            distanceUnit = distanceUnit,
            wikidataPlace = selected.wikidataPlace,
            onAdd = { onAddPlace(selected.row.id) },
            onShare = onShareCard,
            onClose = onCloseCard,
            onOpenUrl = onOpenUrl,
            photos = selected.photos,
            loadPhotoThumbnailBytes = loadPhotoThumbnailBytes,
            onTakePhoto = onTakeCardPhoto,
            onAddPhotos = onAddCardPhotos,
            onOpenPhoto = onOpenPhoto
        )
    } else {
        ReturningPlaceList(listReturn, itemOf = itemOf) {
            list(listReturn)
        }
    }
}
