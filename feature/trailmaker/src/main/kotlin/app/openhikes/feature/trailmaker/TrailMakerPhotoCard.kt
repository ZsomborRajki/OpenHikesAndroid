package app.openhikes.feature.trailmaker

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.openhikes.core.common.photos.PhotoCreditNotice
import app.openhikes.core.data.PhotoBitmapDecoder
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.ui.format.HikeMetricsFormatter
import app.openhikes.core.ui.testing.TrailPhotoTestTags
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val PhotoCornerRadius = 16.dp
private val PhotoTouchTarget = 48.dp
private val CreditPadding = 8.dp
private val CreditCornerRadius = 12.dp
private val PhotoRowThumbnailSize = 44.dp
private val PhotoRowSpacing = 12.dp
private const val PHOTO_ASPECT_RATIO = 4f / 3f
private const val CREDIT_MAX_LINES = 2
private const val SUBTITLE_SEPARATOR = " · "

/** A Commons photo's card heading, *Photo*, as the Community photo screen titles one. */
@Composable
internal fun trailPhotoTitle(): String = stringResource(R.string.trail_photo_title)

/** *Taken <date> · Wikimedia Commons*, or the source alone for a photo Commons gives no date. */
@Composable
internal fun trailPhotoSubtitle(capturedAtEpochMillis: Long): String = if (capturedAtEpochMillis > 0L) {
    stringResource(R.string.trail_photo_taken_on, HikeMetricsFormatter.formatDate(capturedAtEpochMillis))
} else {
    stringResource(R.string.trail_photo_source)
}

/**
 * The picture at the head of a photo's card, with its credit drawn on it, readable wherever the
 * picture is, and opening the photo's Commons page; and, for a spot with several photos, buttons
 * paging through them. The picture is decoded only while the card is open, at the card's width.
 */
@Composable
internal fun TrailPhotoCardImage(photo: TrailPlaceCardPhoto, onOpenPhoto: (String) -> Unit) {
    val resources = LocalResources.current
    val notice = remember(photo.credit, resources) {
        PhotoCreditNotice.of(photo.credit, ResourcePhotoCreditWording(resources))
    }
    val pictureDescription = listOfNotNull(trailPhotoTitle(), notice?.line).joinToString(SUBTITLE_SEPARATOR)
    Column(verticalArrangement = Arrangement.spacedBy(CreditPadding)) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(PHOTO_ASPECT_RATIO)
                .clip(RoundedCornerShape(PhotoCornerRadius))
        ) {
            val maxEdgePx = with(LocalDensity.current) { maxWidth.roundToPx() }
            TrailPhotoPicture(
                bitmap = rememberDecodedPhoto(photo.filePath, maxEdgePx),
                description = pictureDescription,
                modifier = Modifier.testTag(TrailPhotoTestTags.TRAIL_PLACE_PHOTO)
            )
            notice?.line?.let { line ->
                TrailPhotoCreditPill(
                    line = line,
                    sourceUrl = notice.sourceUrl,
                    modifier = Modifier.align(Alignment.BottomStart)
                )
            }
        }
        if (photo.count > 1) {
            TrailPhotoPager(photo = photo, onOpenPhoto = onOpenPhoto)
        }
    }
}

/** The picture, filling its frame, or the photo symbol while it decodes or if its file is gone. */
@Composable
private fun TrailPhotoPicture(bitmap: ImageBitmap?, description: String?, modifier: Modifier = Modifier) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHighest, modifier = Modifier.fillMaxSize()) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = description,
                contentScale = ContentScale.Crop,
                modifier = modifier.fillMaxSize()
            )
        } else {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                Icon(
                    painter = painterResource(OpenHikesIcons.Photo),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/**
 * Who took the photo and under which license, on the picture so it is read wherever the picture
 * is; a tap opens the photo's page on Wikimedia Commons.
 */
@Composable
private fun TrailPhotoCreditPill(line: String, sourceUrl: String?, modifier: Modifier = Modifier) {
    val uriHandler = LocalUriHandler.current
    val viewOnCommons = stringResource(R.string.trail_photo_view_on_commons)
    Surface(
        shape = RoundedCornerShape(CreditCornerRadius),
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = CREDIT_SCRIM_ALPHA),
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = modifier
            .padding(CreditPadding)
            .defaultMinSize(minHeight = PhotoTouchTarget)
            .then(
                if (sourceUrl != null) {
                    Modifier.clickable(role = Role.Button, onClickLabel = viewOnCommons) {
                        uriHandler.openUri(sourceUrl)
                    }
                } else {
                    Modifier
                }
            )
            .testTag(TrailPhotoTestTags.TRAIL_PLACE_PHOTO_CREDIT)
    ) {
        Box(contentAlignment = Alignment.CenterStart, modifier = Modifier.padding(CreditPadding)) {
            Text(
                text = line,
                style = MaterialTheme.typography.labelMedium,
                maxLines = CREDIT_MAX_LINES,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/** *Photo 2 of 3* between buttons to the photos taken before and after it at the same spot. */
@Composable
private fun TrailPhotoPager(photo: TrailPlaceCardPhoto, onOpenPhoto: (String) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        FilledTonalIconButton(
            onClick = { photo.previousPhotoId?.let(onOpenPhoto) },
            enabled = photo.previousPhotoId != null,
            modifier = Modifier
                .size(PhotoTouchTarget)
                .testTag(TrailPhotoTestTags.TRAIL_PLACE_PHOTO_PREVIOUS)
        ) {
            Icon(
                painter = painterResource(OpenHikesIcons.ChevronLeft),
                contentDescription = stringResource(R.string.trail_photo_previous)
            )
        }
        Text(
            text = stringResource(R.string.trail_photo_position, photo.position, photo.count),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = CreditPadding),
            textAlign = TextAlign.Center
        )
        FilledTonalIconButton(
            onClick = { photo.nextPhotoId?.let(onOpenPhoto) },
            enabled = photo.nextPhotoId != null,
            modifier = Modifier
                .size(PhotoTouchTarget)
                .testTag(TrailPhotoTestTags.TRAIL_PLACE_PHOTO_NEXT)
        ) {
            Icon(
                painter = painterResource(OpenHikesIcons.ChevronRight),
                contentDescription = stringResource(R.string.trail_photo_next)
            )
        }
    }
}

/**
 * One spot *Search This Area* found photos at, as a row in the maker's sheet: its picture, *Photo*
 * or how many were taken there, and *On Trail* when the line passes it, so Save keeps it.
 */
@Composable
internal fun FoundPhotoRow(row: TrailFoundPhotoRow, enabled: Boolean, onOpen: () -> Unit) {
    val title = if (row.count > 1) {
        pluralStringResource(R.plurals.trail_photo_count, row.count, row.count)
    } else {
        trailPhotoTitle()
    }
    val subtitle = listOfNotNull(
        trailPhotoSubtitle(row.capturedAtEpochMillis),
        if (row.isOnTheLine) stringResource(R.string.trail_places_on_trail) else null
    ).joinToString(SUBTITLE_SEPARATOR)
    val thumbnailPx = with(LocalDensity.current) { PhotoRowThumbnailSize.roundToPx() }
    val thumbnail = rememberDecodedPhoto(row.coverFilePath, thumbnailPx)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(PhotoRowSpacing),
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = PhotoTouchTarget)
            .clickable(enabled = enabled, role = Role.Button, onClick = onOpen)
            .semantics(mergeDescendants = true) { contentDescription = "$title, $subtitle" }
            .testTag(TrailPhotoTestTags.trailMakerFoundPhoto(row.groupId))
    ) {
        Surface(
            shape = RoundedCornerShape(CreditCornerRadius),
            color = MaterialTheme.colorScheme.surfaceContainerHighest,
            modifier = Modifier.size(PhotoRowThumbnailSize)
        ) {
            if (thumbnail != null) {
                Image(
                    bitmap = thumbnail,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        painter = painterResource(OpenHikesIcons.Photo),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

private const val CREDIT_SCRIM_ALPHA = 0.9f

/**
 * A staged Commons picture decoded off the main thread at [maxEdgePx], only while it is shown: a
 * card or row leaving the screen cancels its decode.
 */
@Suppress("InjectDispatcher")
@Composable
private fun rememberDecodedPhoto(path: String?, maxEdgePx: Int): ImageBitmap? {
    val state by produceState<ImageBitmap?>(initialValue = null, key1 = path, key2 = maxEdgePx) {
        value = if (path.isNullOrBlank() || maxEdgePx <= 0) {
            null
        } else {
            withContext(Dispatchers.IO) {
                val bytes = runCatching { File(path).takeIf(File::isFile)?.readBytes() }.getOrNull()
                bytes?.let { PhotoBitmapDecoder.decodeUprightBitmap(it, maxEdgePx)?.asImageBitmap() }
            }
        }
    }
    return state
}
