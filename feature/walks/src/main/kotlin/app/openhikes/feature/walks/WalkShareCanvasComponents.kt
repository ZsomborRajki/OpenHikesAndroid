package app.openhikes.feature.walks

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.graphics.withScale
import app.openhikes.core.model.WalkShareFormat
import app.openhikes.core.model.WalkShareLayout
import app.openhikes.core.model.WalkShareMapPoster
import app.openhikes.core.model.WalkSharePhotoFrame
import app.openhikes.core.model.WalkSharePoint
import app.openhikes.core.model.WalkShareRect
import app.openhikes.core.model.WalkShareScrim
import app.openhikes.core.model.WalkShareSize
import app.openhikes.core.model.drawnCenter
import kotlin.math.roundToInt

private const val HALF_FACTOR = 2.0

/**
 * Background photograph framed inside [canvasSize] (in dp) by the clamped [frame]. A pan only
 * changes where it is placed, while a zoom can also change the measured size.
 */
@Composable
internal fun WalkSharePhotoLayer(
    photo: ImageBitmap,
    photoSize: WalkShareSize,
    frame: State<WalkSharePhotoFrame>,
    canvasSize: WalkShareSize,
    modifier: Modifier = Modifier
) {
    val drawnSize = remember(frame, photoSize, canvasSize) {
        derivedStateOf(structuralEqualityPolicy()) { frame.value.drawnSize(image = photoSize, canvas = canvasSize) }
    }
    Box(
        modifier = modifier
            .fillMaxSize()
            .clipToBounds()
    ) {
        Image(
            bitmap = photo,
            contentDescription = null,
            contentScale = ContentScale.FillBounds,
            modifier = Modifier
                .wrapContentSize(align = AbsoluteAlignment.TopLeft, unbounded = true)
                .sizeInLayout { drawnSize.value }
                .absoluteOffset {
                    val offset = frame.value.offset
                    val drawn = drawnSize.value
                    val leftDp = (canvasSize.width - drawn.width) / HALF_FACTOR + offset.dx * canvasSize.width
                    val topDp = (canvasSize.height - drawn.height) / HALF_FACTOR + offset.dy * canvasSize.height
                    IntOffset(x = leftDp.dp.toPx().roundToInt(), y = topDp.dp.toPx().roundToInt())
                }
        )
    }
}

/** `Modifier.size` for a [size] in dp that a gesture changes: read in layout, so it recomposes nothing. */
private fun Modifier.sizeInLayout(size: () -> WalkShareSize): Modifier = layout { measurable, _ ->
    val now = size()
    val width = now.width.dp.roundToPx().coerceAtLeast(0)
    val height = now.height.dp.roundToPx().coerceAtLeast(0)
    val placeable = measurable.measure(Constraints.fixed(width, height))
    layout(width, height) { placeable.place(0, 0) }
}

/**
 * One box on the editor's card, drawn by the same [WalkShareBoxDrawing] as the picture that is
 * sent, on a canvas scaled from the reference card to this one: [unitDp] dp a reference unit.
 *
 * @param drawing the box as it is at this moment, read only when laying out and drawing.
 * @param backingOpacity how dark the box's card backing is at this moment, read only when drawing.
 */
@Composable
internal fun WalkShareBoxCanvas(
    drawing: () -> WalkShareBoxDrawing,
    unitDp: Float,
    backingOpacity: () -> Float,
    modifier: Modifier = Modifier
) {
    Spacer(
        modifier = modifier
            .sizeInLayout { drawing().size.let { WalkShareSize(it.width * unitDp, it.height * unitDp) } }
            .drawBehind {
                val scale = unitDp * density
                drawIntoCanvas { canvas ->
                    canvas.nativeCanvas.withScale(scale, scale) { drawing().draw(this, backingOpacity()) }
                }
            }
    )
}

/**
 * Single-pass unconstrained layout measuring a share box at its natural size and clamping its
 * center inside [canvasSize]'s margins and above the wordmark band on the very first pass.
 */
@Composable
internal fun WalkShareClampedBoxLayout(
    centerFraction: WalkSharePoint,
    canvasSize: WalkShareSize,
    onMeasuredBoxSize: (WalkShareSize) -> Unit,
    content: @Composable () -> Unit
) {
    Layout(
        content = content,
        modifier = Modifier.fillMaxSize()
    ) { measurables, constraints ->
        val placeable = measurables.first().measure(Constraints())
        val sizePx = IntSize(placeable.width, placeable.height)
        val measuredDp = sizePx.toWalkShareSize(density)
        onMeasuredBoxSize(measuredDp)
        val clamped = WalkShareLayout.drawnCenter(centerFraction, measuredDp, canvasSize)
        val origin = roundedBoxOrigin(clamped, sizePx, density)
        layout(constraints.maxWidth, constraints.maxHeight) {
            placeable.place(origin.x, origin.y)
        }
    }
}

private fun IntSize.toWalkShareSize(density: Float): WalkShareSize = WalkShareSize(
    width = (width / density).toDouble(),
    height = (height / density).toDouble()
)

private fun roundedBoxOrigin(center: WalkSharePoint, boxSizePx: IntSize, density: Float): IntOffset = IntOffset(
    x = (center.x * density - boxSizePx.width / HALF_FACTOR).roundToInt(),
    y = (center.y * density - boxSizePx.height / HALF_FACTOR).roundToInt()
)

/** Uses the committed box's fitted dimensions and its rounded layout position. */
@Composable
internal fun rememberWalkSharePlacement(
    centerFraction: WalkSharePoint,
    drawing: WalkShareBoxDrawing,
    canvas: WalkShareSize
): String {
    val resources = LocalResources.current
    val configuration = LocalConfiguration.current
    val localDensity = LocalDensity.current
    return remember(centerFraction, drawing, canvas, resources, configuration, localDensity) {
        val unitDp = WalkShareLayout.unit(canvas).toFloat()
        val sizePx = with(localDensity) {
            IntSize((drawing.size.width * unitDp).dp.roundToPx(), (drawing.size.height * unitDp).dp.roundToPx())
        }
        val density = localDensity.density
        val clamped = WalkShareLayout.drawnCenter(centerFraction, sizePx.toWalkShareSize(density), canvas)
        val origin = roundedBoxOrigin(clamped, sizePx, density)
        val renderedCenter = WalkSharePoint(
            x = origin.x + sizePx.width / HALF_FACTOR,
            y = origin.y + sizePx.height / HALF_FACTOR
        )
        val renderedCanvas = with(localDensity) {
            WalkShareSize(canvas.width.dp.roundToPx().toDouble(), canvas.height.dp.roundToPx().toDouble())
        }
        WalkShareFormatting.spokenPlacement(renderedCenter, drawing.metric.toDouble(), renderedCanvas, resources)
    }
}

/**
 * The darkening under bare figures, laid from where [statsFrame] says the figures are drawn on a
 * card of [canvasSize] dp — see [WalkShareScrim]. Read only in the draw phase, so a drag that moves
 * the figures redraws this layer and recomposes nothing.
 */
@Composable
internal fun WalkShareScrimLayer(
    statsFrame: () -> WalkShareRect?,
    canvasSize: WalkShareSize,
    modifier: Modifier = Modifier
) {
    Spacer(
        modifier = modifier
            .fillMaxSize()
            .clearAndSetSemantics {}
            .drawBehind {
                val frame = statsFrame() ?: return@drawBehind
                val scrim = WalkShareScrim.under(frame, canvasSize)
                val stops = scrim.stops()
                if (stops.size < 2) return@drawBehind
                val top = scrim.band.minY.dp.toPx()
                val bottom = scrim.band.maxY.dp.toPx()
                val brush = Brush.verticalGradient(
                    colorStops = stops.map { it.location.toFloat() to Color.Black.copy(alpha = it.alpha.toFloat()) }
                        .toTypedArray(),
                    startY = top,
                    endY = bottom
                )
                drawRect(brush = brush, topLeft = Offset(0f, top), size = Size(size.width, bottom - top))
            }
    )
}

/**
 * What a card with no picture yet is drawn on: the hike's own color, darkening downwards, so the
 * white figures can be read on any tint.
 */
@Composable
internal fun WalkSharePlainLayer(tint: Color, modifier: Modifier = Modifier) {
    val brush = remember(tint) {
        Brush.verticalGradient(
            colors = listOf(
                Color(WalkShareMapPosterRenderer.shaded(tint.toArgb(), WalkShareMapPoster.TOP_SHADE.toFloat())),
                Color(WalkShareMapPosterRenderer.shaded(tint.toArgb(), WalkShareMapPoster.BOTTOM_SHADE.toFloat()))
            )
        )
    }
    Spacer(modifier = modifier.fillMaxSize().background(brush).clearAndSetSemantics {})
}

/**
 * The fixed signature along the card's bottom edge, the app's icon and its name, drawn by the same
 * [WalkShareWordmarkPainter] as the picture that is sent.
 */
@Composable
internal fun WalkShareWordmark(format: WalkShareFormat, unitDp: Float, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val icon = remember(context) { WalkShareAppMark.create(context) }
    val name = stringResource(R.string.walk_share_wordmark)
    Spacer(
        modifier = modifier
            .fillMaxSize()
            .clearAndSetSemantics {}
            .drawBehind {
                val scale = unitDp * density
                drawIntoCanvas { canvas ->
                    canvas.nativeCanvas.withScale(scale, scale) {
                        WalkShareWordmarkPainter.draw(
                            canvas = this,
                            icon = icon,
                            name = name,
                            card = WalkShareCardGeometry.referenceCanvas(format),
                            pixelScale = scale
                        )
                    }
                }
            }
    )
}

/**
 * A real map's credit across the top of the card, drawn by the same [WalkShareMapCreditPainter] as
 * the picture that is sent, and read out by TalkBack.
 */
@Composable
internal fun WalkShareMapCreditLayer(
    credit: String,
    format: WalkShareFormat,
    unitDp: Float,
    modifier: Modifier = Modifier
) {
    Spacer(
        modifier = modifier
            .fillMaxSize()
            .clearAndSetSemantics { contentDescription = credit }
            .drawBehind {
                val scale = unitDp * density
                drawIntoCanvas { canvas ->
                    canvas.nativeCanvas.withScale(scale, scale) {
                        WalkShareMapCreditPainter.draw(
                            canvas = this,
                            credit = credit,
                            card = WalkShareCardGeometry.referenceCanvas(format)
                        )
                    }
                }
            }
    )
}
