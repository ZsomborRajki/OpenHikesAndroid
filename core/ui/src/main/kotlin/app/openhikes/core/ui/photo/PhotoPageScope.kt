package app.openhikes.core.ui.photo

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.offset
import androidx.compose.ui.unit.toSize

/**
 * One page of a [FullScreenPhotoViewer]. [ZoomablePhoto] draws its photo the way the page's
 * gestures and accessibility actions zoom it, and [photoPageActions] puts those actions on a page
 * that shows something else, such as a photo that is not on this device.
 */
@Stable
class PhotoPageScope internal constructor(
    internal val zoomState: PhotoZoomState,
    private val accessibilityActions: List<CustomAccessibilityAction>,
    private val barSpace: PhotoViewerBarSpace
) {
    /**
     * The page's accessibility actions (zoom, turning the page, showing or hiding the bars), for
     * the node TalkBack focuses on a page without a [ZoomablePhoto].
     */
    fun Modifier.photoPageActions(): Modifier = semantics { customActions = accessibilityActions }

    /**
     * Keeps what this modifies out from under the viewer's top bar and credit bar, as a page that
     * shows a notice with buttons in it needs: the photo itself runs behind them. The space is the
     * bars' as last measured, so the page does not jump as a tap clears them and brings them back.
     */
    fun Modifier.clearOfBars(): Modifier = layout { measurable, constraints ->
        val top = barSpace.top.coerceAtMost(constraints.maxHeight)
        val vertical = (top + barSpace.bottom).coerceAtMost(constraints.maxHeight)
        val placeable = measurable.measure(constraints.offset(vertical = -vertical))
        val height = (placeable.height + vertical).coerceIn(constraints.minHeight, constraints.maxHeight)
        layout(placeable.width, height) { placeable.place(0, top) }
    }
}

/** How tall the viewer's top bar and credit bar were when last shown, in pixels. */
@Stable
internal class PhotoViewerBarSpace {
    var top: Int by mutableIntStateOf(0)
    var bottom: Int by mutableIntStateOf(0)
}

/**
 * A notice in place of a photo, such as one saying the photo cannot be read, with its buttons:
 * centered on the page between the viewer's bars, and scrolling where large text makes it taller
 * than the room they leave.
 */
@Composable
fun PhotoPageScope.PhotoPageNotice(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    BoxWithConstraints(modifier = modifier.fillMaxSize().clearOfBars()) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .heightIn(min = maxHeight)
        ) {
            content()
        }
    }
}

/**
 * Draws [bitmap] fitted to the page, zoomed and panned as the page's pinches, drags, double taps
 * and accessibility actions ask. TalkBack reads [contentDescription] and offers the page's actions
 * on it.
 */
@Composable
fun PhotoPageScope.ZoomablePhoto(bitmap: ImageBitmap, contentDescription: String?, modifier: Modifier = Modifier) {
    val zoomState = zoomState
    var pageSize by remember { mutableStateOf(IntSize.Zero) }
    val photoSize = Size(bitmap.width.toFloat(), bitmap.height.toFloat())
    LaunchedEffect(zoomState, pageSize, photoSize) {
        if (pageSize != IntSize.Zero) zoomState.setLayout(pageSize.toSize(), photoSize)
    }
    DisposableEffect(zoomState) {
        onDispose { zoomState.clearLayout() }
    }
    Image(
        bitmap = bitmap,
        contentDescription = contentDescription,
        contentScale = ContentScale.Fit,
        modifier = modifier
            .fillMaxSize()
            .onSizeChanged { pageSize = it }
            .photoPageActions()
            .graphicsLayer {
                scaleX = zoomState.scale
                scaleY = zoomState.scale
                translationX = zoomState.offset.x
                translationY = zoomState.offset.y
            }
    )
}
