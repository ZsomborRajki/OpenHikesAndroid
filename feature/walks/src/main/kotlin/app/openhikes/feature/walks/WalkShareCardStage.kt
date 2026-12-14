package app.openhikes.feature.walks

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import app.openhikes.core.model.WalkShareBoxStyle
import app.openhikes.core.model.WalkShareLayout
import app.openhikes.core.model.WalkSharePoint
import app.openhikes.core.model.WalkShareRect
import app.openhikes.core.model.WalkShareSize
import app.openhikes.core.model.WalkShareWidget
import app.openhikes.core.model.controlsCenter
import app.openhikes.core.ui.theme.parseHexColorOrDefault
import app.openhikes.core.ui.theme.toOpaque
import java.time.ZoneId
import kotlin.math.roundToInt

/** The black kept round the card, so its edge is seen as an edge. */
private val CardInset = 12.dp

/** Editor only: the picture that is sent has square corners. */
private val CardCornerRadius = 10.dp
private const val HALF = 2.0

/**
 * The room the card stands in: the card centered on black, as large as its shape allows, with the
 * selected box's options beside that box.
 *
 * The card is inset rather than the whole screen, so nothing the editor draws is on the picture:
 * what the hiker sees inside the card's edge is exactly what is sent, only with more pixels.
 */
@Composable
internal fun WalkShareCardStage(
    uiState: WalkShareUiState,
    zoneId: ZoneId,
    onAction: (WalkShareAction) -> Unit,
    modifier: Modifier = Modifier
) {
    val frames = remember { WalkShareBoxFrames() }
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val stage = WalkShareSize(width = maxWidth.value.toDouble(), height = maxHeight.value.toDouble())
        val room = WalkShareSize(
            width = (stage.width - CardInset.value * HALF).coerceAtLeast(0.0),
            height = (stage.height - CardInset.value * HALF).coerceAtLeast(0.0)
        )
        val card = uiState.layout.format.cardSize(room)
        LaunchedEffect(card) {
            if (card.width > 0.0 && card.height > 0.0) onAction(WalkShareAction.SetCanvasSize(card))
        }
        // A tap beside the card puts a box's options away, as one on the picture does.
        Spacer(
            modifier = Modifier
                .fillMaxSize()
                .clearAndSetSemantics {}
                .pointerInput(Unit) { detectTapGestures { onAction(WalkShareAction.SelectWidget(null)) } }
        )
        if (card.width > 0.0) {
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(width = card.width.dp, height = card.height.dp)
                    .clip(RoundedCornerShape(CardCornerRadius))
            ) {
                WalkShareCardCanvas(uiState, card, frames, zoneId, onAction)
            }
        }
        val origin = WalkSharePoint(x = (stage.width - card.width) / HALF, y = (stage.height - card.height) / HALF)
        WalkShareControlsPlacement(uiState, frames, card, origin, stage, onAction)
    }
}

/** The card itself: the picture, the scrim under bare figures, the boxes, and the wordmark. */
@Composable
private fun WalkShareCardCanvas(
    uiState: WalkShareUiState,
    card: WalkShareSize,
    frames: WalkShareBoxFrames,
    zoneId: ZoneId,
    onAction: (WalkShareAction) -> Unit
) {
    val trailTint = parseHexColorOrDefault(uiState.tintHex, Color(DEFAULT_TINT_ARGB)).toOpaque()
    val picture = uiState.picture
    if (picture != null) {
        WalkShareEditablePhoto(
            photo = picture,
            photoSize = uiState.pictureSize,
            photoFrame = uiState.photoFrame,
            canvasSize = card,
            canFrame = uiState.canFramePicture,
            onAction = onAction
        )
    } else {
        WalkSharePlainLayer(tint = trailTint)
    }
    if (uiState.layout.statsStyle == WalkShareBoxStyle.BARE) {
        WalkShareScrimLayer(statsFrame = { frames.liveFrame(WalkShareWidget.STATS) }, canvasSize = card)
    }
    val figures = uiState.figures
    if (figures != null) {
        for (widget in listOf(WalkShareWidget.ROUTE, WalkShareWidget.STATS)) {
            if (!uiState.isShown(widget)) continue
            WalkShareEditableBox(
                widget = widget,
                figures = figures,
                shape = uiState.shape,
                trailTint = trailTint,
                layout = uiState.layout,
                distanceUnit = uiState.distanceUnit,
                isSelected = uiState.selectedWidget == widget,
                canvasSize = card,
                frames = frames,
                zoneId = zoneId,
                onAction = onAction
            )
        }
    }
    Box(modifier = Modifier.fillMaxSize()) {
        WalkShareWordmark(
            unitDp = WalkShareLayout.unit(card).toFloat(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .offset(y = -(card.height * WalkShareLayout.WORDMARK_BAND / HALF).dp)
        )
        if (picture == null || !uiState.isRouteReady) {
            CircularProgressIndicator(color = Color.White, modifier = Modifier.align(Alignment.Center))
        }
    }
}

/**
 * The selected box's options, stood beside it — see [WalkShareLayout.Companion.controlsCenter]. Put
 * away while the box is being moved, since they would be left where it was.
 */
@Composable
private fun WalkShareControlsPlacement(
    uiState: WalkShareUiState,
    frames: WalkShareBoxFrames,
    card: WalkShareSize,
    cardOrigin: WalkSharePoint,
    stage: WalkShareSize,
    onAction: (WalkShareAction) -> Unit
) {
    val selected = uiState.selectedWidget?.takeIf { uiState.isShown(it) && uiState.figures != null }
    AnimatedVisibility(
        visible = selected != null && frames.arranging == null,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = Modifier.fillMaxSize()
    ) {
        val widget = selected ?: return@AnimatedVisibility
        Layout(
            content = { WalkShareBoxControls(widget = widget, layout = uiState.layout, onAction = onAction) },
            modifier = Modifier.fillMaxSize()
        ) { measurables, constraints ->
            val bar = measurables.first().measure(Constraints(maxWidth = constraints.maxWidth))
            val barSize = WalkShareSize(
                width = (bar.width / density).toDouble(),
                height = (bar.height / density).toDouble()
            )
            val frame = frames.drawnFrame(widget, uiState.layout, card)
                ?.let { WalkShareRect(it.x + cardOrigin.x, it.y + cardOrigin.y, it.width, it.height) }
                ?: WalkShareRect(cardOrigin.x, cardOrigin.y, card.width, card.height)
            val center = WalkShareLayout.controlsCenter(frame, barSize, stage)
            layout(constraints.maxWidth, constraints.maxHeight) {
                bar.place(
                    x = ((center.x - barSize.width / HALF) * density).roundToInt(),
                    y = ((center.y - barSize.height / HALF) * density).roundToInt()
                )
            }
        }
    }
}

private const val DEFAULT_TINT_ARGB = 0xFF2E7D32.toInt()
