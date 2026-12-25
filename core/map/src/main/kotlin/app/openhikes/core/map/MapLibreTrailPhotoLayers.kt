package app.openhikes.core.map

import android.graphics.BitmapFactory
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.plus
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.core.ui.theme.parseHexColorOrDefault
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import org.maplibre.compose.overlay.MapOverlayScope
import org.maplibre.spatialk.geojson.Position

private val PhotoPinTouchTargetSize = 48.dp
private val PhotoPinVisualDiameter = 32.dp
private val PhotoPinIconSize = 18.dp
private val PhotoPinBorderWidth = 2.dp
private val PhotoPinShadowElevation = 4.dp
private val PhotoCalloutWidth = 180.dp
private val PhotoCalloutHeight = 135.dp
private val PhotoCalloutCornerRadius = 10.dp
private val PhotoCalloutCardPadding = 6.dp
private val PhotoCalloutVerticalOffset = (-24).dp
private val PhotoCalloutPlaceholderIconSize = 28.dp
private val PhotoCalloutCardElevation = 6.dp

@Composable
internal fun MapOverlayScope.TrailPhotosInteractiveOverlay(
    tapOrder: MapTapOrder,
    trailPhotosOverlayState: StateFlow<MapTrailPhotosOverlay?>,
    interactionHandlerProvider: () -> TrailPhotosMapInteractionHandler?,
    viewportPadding: PaddingValues,
    cameraFocusPadding: PaddingValues,
    sheetTopProvider: () -> Float
) {
    val overlay by trailPhotosOverlayState.collectAsStateWithLifecycle()
    val current = overlay?.takeIf { it.hasVisibleContent } ?: return
    val currentHandlerProvider by rememberUpdatedState(interactionHandlerProvider)
    val targets = remember { MapMarkerTargets() }
    val usablePadding = remember(viewportPadding, cameraFocusPadding) { viewportPadding + cameraFocusPadding }
    TrackSheetTop(targets = targets, sheetTopProvider = sheetTopProvider)

    TrailPhotoPins(
        overlay = current,
        targets = targets,
        usablePadding = usablePadding,
        onTapPin = { pinId ->
            tapOrder.onMarkerTapped()
            currentHandlerProvider()?.onTapPhotoPin(pinId)
        },
        placement = { coordinate ->
            Modifier.placedAt(
                position = Position(longitude = coordinate.longitude, latitude = coordinate.latitude),
                alignment = Alignment.Center
            )
        }
    )

    current.selectedPin?.let { selected ->
        MapPhotoPinCallout(
            item = selected,
            targets = targets,
            stackIndex = current.pins.size,
            usablePadding = usablePadding,
            handlerProvider = { currentHandlerProvider() },
            onOpenPhoto = {
                tapOrder.onMarkerTapped()
                currentHandlerProvider()?.onTapPhotoCallout(selected.pin.photo.id)
            }
        )
    }
}

/**
 * The pins of [overlay], each where [placement] puts its coordinate. A pin is known by its spot, so
 * photos landing before it on the trail or beside it there leave a screen reader's focus on it.
 */
@Composable
internal fun TrailPhotoPins(
    overlay: MapTrailPhotosOverlay,
    targets: MapMarkerTargets,
    usablePadding: PaddingValues,
    onTapPin: (pinId: String) -> Unit,
    placement: (GeoCoordinate) -> Modifier
) {
    overlay.pins.forEachIndexed { index, item ->
        key(item.coordinate) {
            PhotoPinTarget(
                item = item,
                isSelected = item.id == overlay.selectedPinId,
                targets = targets,
                stackIndex = index,
                usablePadding = usablePadding,
                onClick = { onTapPin(item.id) },
                modifier = placement(item.coordinate)
            )
        }
    }
}

@Composable
internal fun PhotoPinTarget(
    item: MapPhotoPinItem,
    isSelected: Boolean,
    targets: MapMarkerTargets,
    stackIndex: Int,
    usablePadding: PaddingValues,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val pinColor = parseHexColorOrDefault(item.tintHex, MaterialTheme.colorScheme.primary)
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(PhotoPinTouchTargetSize)
            .testTag(OpenHikesTestTags.PHOTO_PIN)
            .accessibleMapMarker(
                targets = targets,
                stackIndex = stackIndex,
                usablePadding = usablePadding,
                label = item.spokenLabel
            )
            .clickable(
                role = Role.Button,
                onClickLabel = if (isSelected) stringResource(R.string.trail_photo_pin_close_action) else null,
                onClick = onClick
            )
            .semantics { selected = isSelected }
    ) {
        Surface(
            color = pinColor,
            contentColor = Color.White,
            shape = CircleShape,
            border = BorderStroke(PhotoPinBorderWidth, Color.White),
            shadowElevation = PhotoPinShadowElevation,
            modifier = Modifier.size(PhotoPinVisualDiameter)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    painter = painterResource(OpenHikesIcons.PhotoCamera),
                    contentDescription = null,
                    modifier = Modifier.size(PhotoPinIconSize)
                )
            }
        }
    }
}

@Composable
private fun MapOverlayScope.MapPhotoPinCallout(
    item: MapPhotoPinItem,
    targets: MapMarkerTargets,
    stackIndex: Int,
    usablePadding: PaddingValues,
    handlerProvider: () -> TrailPhotosMapInteractionHandler?,
    onOpenPhoto: () -> Unit
) {
    val thumbnail = rememberDecodedCalloutThumbnail(item = item, handlerProvider = handlerProvider)
    Surface(
        shape = RoundedCornerShape(PhotoCalloutCornerRadius + PhotoCalloutCardPadding),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shadowElevation = PhotoCalloutCardElevation,
        modifier = Modifier
            .placedAt(
                position = Position(
                    longitude = item.coordinate.longitude,
                    latitude = item.coordinate.latitude
                ),
                alignment = Alignment.BottomCenter
            )
            .offset(y = PhotoCalloutVerticalOffset)
            .testTag(OpenHikesTestTags.PHOTO_PIN_PREVIEW)
            .accessibleMapMarker(
                targets = targets,
                stackIndex = stackIndex,
                usablePadding = usablePadding,
                label = item.previewAccessibilityLabel
            )
            .clickable(role = Role.Button, onClick = onOpenPhoto)
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.padding(PhotoCalloutCardPadding)
        ) {
            CalloutThumbnailBox(
                thumbnail = thumbnail,
                isPlaceOnly = item.pin.photo.recordsPlaceOnly
            )
            item.subtitle?.takeIf { it.isNotBlank() }?.let { subtitle ->
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 4.dp)
                )
            }
        }
    }
}

/**
 * The picture of the photo [item] leads with, or `null` until it is read. Never the photo before
 * it: the callout stays open when an earlier photo joins its pin, and a tap opens the photo that
 * leads it now.
 */
@Suppress("InjectDispatcher")
@Composable
internal fun rememberDecodedCalloutThumbnail(
    item: MapPhotoPinItem,
    handlerProvider: () -> TrailPhotosMapInteractionHandler?
): ImageBitmap? = key(item.pin.photo.id) {
    val state by produceState<ImageBitmap?>(initialValue = null) {
        val bytes = handlerProvider()?.loadThumbnailBytes(item.pin.photo)
        value = if (bytes != null) {
            withContext(Dispatchers.Default) {
                runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }.getOrNull()
            }
        } else {
            null
        }
    }
    state
}

@Composable
private fun CalloutThumbnailBox(thumbnail: ImageBitmap?, isPlaceOnly: Boolean) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(width = PhotoCalloutWidth, height = PhotoCalloutHeight)
            .clip(RoundedCornerShape(PhotoCalloutCornerRadius))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
    ) {
        if (thumbnail != null) {
            Image(
                bitmap = thumbnail,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.matchParentSize()
            )
        } else {
            val placeholderIcon = if (isPlaceOnly) OpenHikesIcons.Place else OpenHikesIcons.Photo
            Icon(
                painter = painterResource(placeholderIcon),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(PhotoCalloutPlaceholderIconSize)
            )
        }
    }
}
