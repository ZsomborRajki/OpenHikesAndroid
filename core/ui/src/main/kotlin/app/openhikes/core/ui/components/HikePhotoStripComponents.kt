package app.openhikes.core.ui.components

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.PhotoMapPin
import app.openhikes.core.ui.format.ClockFormat
import app.openhikes.core.ui.format.PhotoPinWords
import app.openhikes.core.ui.format.rememberFormatterWords
import app.openhikes.core.ui.testing.OpenHikesTestTags
import java.time.ZoneId
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

val HikePhotoTileSize: Dp = 76.dp
val HikePhotoTileSpacing: Dp = 8.dp
val HikePhotoTileCornerRadius: Dp = 12.dp
private val HikePhotoPlaceholderIconSize: Dp = 24.dp

/**
 * Shared formatting helpers for photo timestamps, pin accessibility labels, and strip tiles.
 */
object PhotoPresentationFormatter {
    fun formatTimestamp(
        epochMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
        is24Hour: Boolean? = null
    ): String = ClockFormat.formatDateTime(epochMillis, locale = locale, zoneId = zoneId, is24Hour = is24Hour)

    fun formatTimeOfDay(
        epochMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
        is24Hour: Boolean? = null
    ): String = ClockFormat.formatTimeOfDay(epochMillis, locale = locale, zoneId = zoneId, is24Hour = is24Hour)

    fun pinSpokenLabel(
        pin: PhotoMapPin,
        words: PhotoPinWords,
        zoneId: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
        is24Hour: Boolean? = words.is24HourClock()
    ): String {
        val timestamp = formatTimestamp(pin.photo.capturedAtEpochMillis, zoneId, locale, is24Hour)
        return if (pin.count > 1) words.photosTakenHere(pin.count, timestamp) else words.photoTaken(timestamp)
    }

    fun pinSubtitle(pin: PhotoMapPin, words: PhotoPinWords): String? =
        if (pin.count > 1) words.firstOfPhotosTakenHere(pin.count) else null

    fun pinPreviewLabel(
        pin: PhotoMapPin,
        words: PhotoPinWords,
        zoneId: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
        is24Hour: Boolean? = words.is24HourClock()
    ): String {
        val timestamp = formatTimestamp(pin.photo.capturedAtEpochMillis, zoneId, locale, is24Hour)
        val base = if (pin.count > 1) {
            words.openFirstOfPhotosTaken(pin.count, timestamp)
        } else {
            words.openPhotoTaken(timestamp)
        }
        return if (pin.photo.recordsPlaceOnly) words.placeOnly(base) else base
    }

    fun stripTileDescription(indexZeroBased: Int, totalCount: Int, photo: HikePhoto, words: PhotoPinWords): String {
        val base = words.stripTile(number = indexZeroBased + 1, total = totalCount, isPinned = photo.isAnchored)
        return if (photo.recordsPlaceOnly) words.placeOnly(base) else base
    }
}

/**
 * Horizontal lazy thumbnail strip (`76 dp × 76 dp`, `12 dp` radius) shared by Hike Detail and
 * Place Detail screens.
 */
@Composable
fun HikePhotoStrip(
    photos: List<HikePhoto>,
    loadThumbnailBytes: suspend (HikePhoto) -> ByteArray?,
    onPhotoClick: (HikePhoto) -> Unit,
    modifier: Modifier = Modifier,
    stripTestTag: String = OpenHikesTestTags.HIKE_PHOTO_STRIP,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    assistiveServiceOn: Boolean = rememberAssistiveServiceOn()
) {
    val words = rememberFormatterWords()
    val photoIds = remember(photos) { photos.map { it.id } }
    LazyRow(
        state = rememberPhotoStripState(photoIds, assistiveServiceOn),
        horizontalArrangement = Arrangement.spacedBy(HikePhotoTileSpacing),
        contentPadding = contentPadding,
        modifier = modifier.testTag(stripTestTag)
    ) {
        itemsIndexed(items = photos, key = { _, photo -> photo.id }) { index, photo ->
            HikePhotoThumbnailTile(
                photo = photo,
                loadThumbnailBytes = loadThumbnailBytes,
                description = PhotoPresentationFormatter.stripTileDescription(index, photos.size, photo, words),
                onClick = { onPhotoClick(photo) }
            )
        }
    }
}

/**
 * The picture [loadBytes] answers with, decoded off the main thread, or null until it is there and
 * when there is none that Android can read. A new [key] reads again and shows the picture before it
 * meanwhile; a caller that must never do that wraps this in `key(...)`.
 *
 * Decodes at the stored size and the way up it was stored, so it is only for pictures written small
 * and upright, as the library's thumbnails are. `PhotoBitmapDecoder` is for every other one.
 */
@Suppress("InjectDispatcher")
@Composable
fun rememberStoredPicture(key: Any?, loadBytes: suspend () -> ByteArray?): ImageBitmap? {
    val picture by produceState<ImageBitmap?>(initialValue = null, key1 = key) {
        value = loadBytes()?.let { bytes ->
            withContext(Dispatchers.Default) {
                runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }.getOrNull()
            }
        }
    }
    return picture
}

@Composable
fun HikePhotoThumbnailTile(
    photo: HikePhoto,
    loadThumbnailBytes: suspend (HikePhoto) -> ByteArray?,
    description: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tileSize: Dp = HikePhotoTileSize
) {
    val focusReturn = rememberFocusReturn()
    val decoded = rememberStoredPicture(key = photo.id) { loadThumbnailBytes(photo) }

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(tileSize)
            .clip(RoundedCornerShape(HikePhotoTileCornerRadius))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .then(focusReturn.modifier)
            .clickable(role = Role.Button) {
                focusReturn.opening()
                onClick()
            }
            .semantics {
                contentDescription = description
                role = Role.Button
            }
            .testTag(OpenHikesTestTags.hikePhotoTile(photo.id))
    ) {
        if (decoded != null) {
            Image(
                bitmap = decoded,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            val iconRes = if (photo.recordsPlaceOnly) OpenHikesIcons.Place else OpenHikesIcons.Photo
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(HikePhotoPlaceholderIconSize)
            )
        }
    }
}
