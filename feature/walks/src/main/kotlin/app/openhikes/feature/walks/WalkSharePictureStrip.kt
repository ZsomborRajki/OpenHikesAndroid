package app.openhikes.feature.walks

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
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
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.core.ui.theme.parseHexColorOrDefault
import app.openhikes.core.ui.theme.toOpaque
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val TileSide = 56.dp
private val TileCornerRadius = 10.dp
private val StripPadding = 12.dp
private val TileSpacing = 8.dp
private val ChosenRingWidth = 2.5.dp
private const val PLAIN_TILE_OPACITY = 0.16f
private const val LOADING_VEIL_OPACITY = 0.45f

/** The strip's thickness: a tile and the room round it. */
internal val WalkSharePictureStripThickness = TileSide + StripPadding * 2

/** What the strip shows of the card's state, so that arranging the boxes leaves it alone. */
@Immutable
internal data class WalkSharePictureStripState(
    val offeredPhotos: List<HikePhoto>,
    val pictureSource: WalkSharePictureSource?,
    val loadingSource: WalkSharePictureSource?,
    val tintHex: String,
    val isRouteReady: Boolean
) {
    companion object {
        fun of(uiState: WalkShareUiState) = WalkSharePictureStripState(
            offeredPhotos = uiState.offeredPhotos,
            pictureSource = uiState.pictureSource,
            loadingSource = uiState.loadingSource,
            tintHex = uiState.tintHex,
            isRouteReady = uiState.isRouteReady
        )
    }
}

/**
 * The pictures a share card can be drawn on, in a strip beside the card: the trail's map, the
 * hike's own photographs (the walk's first), and the photo library.
 *
 * Beside the card rather than on a screen before it, because a picture can only be judged with the
 * card on it: a second thought is one tap here, and the card keeps the picture it has until the new
 * one lands. Along the bottom of a tall window, and down the side of a wide one ([isUpright]), where
 * a strip along the bottom would leave the card a sliver.
 */
@Composable
internal fun WalkSharePictureStrip(
    state: WalkSharePictureStripState,
    isUpright: Boolean,
    loadThumbnailBytes: suspend (HikePhoto) -> ByteArray?,
    onAction: (WalkShareAction) -> Unit,
    onPickFromLibrary: () -> Unit,
    modifier: Modifier = Modifier
) {
    val tiles: LazyListScope.() -> Unit = {
        item(key = "map") {
            WalkShareStripTile(
                source = WalkSharePictureSource.Map,
                state = state,
                label = stringResource(R.string.walk_share_map),
                onClick = { onAction(WalkShareAction.ShowMap) },
                modifier = Modifier.testTag(OpenHikesTestTags.WALK_SHARE_MAP)
            ) {
                val tint = parseHexColorOrDefault(state.tintHex, Color.White).toOpaque()
                WalkSharePlainLayer(tint = tint)
                TileIcon(OpenHikesIcons.Map)
            }
        }
        itemsIndexed(items = state.offeredPhotos, key = { _, photo -> photo.id }) { index, photo ->
            WalkShareStripTile(
                source = WalkSharePictureSource.Photo(photo.id),
                state = state,
                label = stringResource(R.string.walk_share_photo_tile_description, index + 1),
                onClick = { onAction(WalkShareAction.SelectHikePhoto(photo)) },
                modifier = Modifier.testTag(OpenHikesTestTags.walkSharePhoto(index))
            ) {
                PhotoThumbnail(photo = photo, loadThumbnailBytes = loadThumbnailBytes)
            }
        }
        item(key = "library") {
            WalkShareStripTile(
                source = WalkSharePictureSource.Library,
                state = state,
                label = stringResource(R.string.walk_share_choose_from_library),
                onClick = onPickFromLibrary,
                modifier = Modifier.testTag(OpenHikesTestTags.WALK_SHARE_LIBRARY)
            ) {
                Box(modifier = Modifier.fillMaxSize().background(Color.White.copy(alpha = PLAIN_TILE_OPACITY)))
                TileIcon(OpenHikesIcons.PhotoLibrary)
            }
        }
    }
    val stripModifier = modifier.testTag(OpenHikesTestTags.WALK_SHARE_PICTURES)
    if (isUpright) {
        LazyColumn(
            contentPadding = PaddingValues(StripPadding),
            verticalArrangement = Arrangement.spacedBy(TileSpacing),
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = stripModifier.width(WalkSharePictureStripThickness),
            content = tiles
        )
    } else {
        LazyRow(
            contentPadding = PaddingValues(StripPadding),
            horizontalArrangement = Arrangement.spacedBy(TileSpacing),
            verticalAlignment = Alignment.CenterVertically,
            modifier = stripModifier.height(WalkSharePictureStripThickness),
            content = tiles
        )
    }
}

/** One picture in the strip: ringed while the card is on it, and turning while it is on its way. */
@Composable
private fun WalkShareStripTile(
    source: WalkSharePictureSource,
    state: WalkSharePictureStripState,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    val isChosen = state.pictureSource == source
    val isLoading = state.loadingSource == source
    val shape = RoundedCornerShape(TileCornerRadius)
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(TileSide)
            .clip(shape)
            .border(width = ChosenRingWidth, color = if (isChosen) Color.White else Color.Transparent, shape = shape)
            .clickable(enabled = state.isRouteReady, role = Role.Button, onClick = onClick)
            .semantics {
                contentDescription = label
                role = Role.Button
                selected = isChosen
            }
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.fillMaxSize().clearAndSetSemantics {}
        ) {
            content()
            if (isLoading) {
                Box(modifier = Modifier.fillMaxSize().background(Color.Black.copy(alpha = LOADING_VEIL_OPACITY)))
                CircularProgressIndicator(color = Color.White, strokeWidth = 2.dp, modifier = Modifier.size(20.dp))
            }
        }
    }
}

@Composable
private fun TileIcon(icon: Int) {
    Icon(painter = painterResource(icon), contentDescription = null, tint = Color.White)
}

@Suppress("InjectDispatcher")
@Composable
private fun PhotoThumbnail(photo: HikePhoto, loadThumbnailBytes: suspend (HikePhoto) -> ByteArray?) {
    val bitmap by produceState<ImageBitmap?>(initialValue = null, key1 = photo.id) {
        val bytes = loadThumbnailBytes(photo)
        value = if (bytes != null) {
            withContext(Dispatchers.Default) {
                runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }.getOrNull()
            }
        } else {
            null
        }
    }
    val image = bitmap
    if (image != null) {
        Image(
            bitmap = image,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize()
        )
    } else {
        Box(modifier = Modifier.fillMaxSize().background(Color.White.copy(alpha = PLAIN_TILE_OPACITY)))
        TileIcon(OpenHikesIcons.Photo)
    }
}
