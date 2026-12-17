package app.openhikes.core.ui.components

import androidx.annotation.DrawableRes
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeLineSketch
import app.openhikes.core.ui.testing.OpenHikesTestTags
import kotlin.math.min

private val TileSize = 40.dp
private val TileCornerRadius = 10.dp
private val TileInset = 7.dp
private val TileLineWidth = 2.dp
private val TileStartDotSize = 4.5.dp
private val TileIconSize = 20.dp
private val TileContentColor = Color.White

/**
 * The most a tile may reflect for white to stand on it at 3:1, the contrast WCAG asks of a
 * graphical object: `(1 + 0.05) / 3 - 0.05`.
 */
private const val TILE_MAX_LUMINANCE = 0.3f
private const val TILE_DARKENING_STEPS = 16

/**
 * Looks up each row's fitted line ([HikeLineSketch]) by whatever names the row: a saved hike by
 * [HikeId], a community listing by its listing id.
 *
 * Handed down the list unread and read only by each row's leading tile, so a line landing
 * recomposes that tile alone and never the list or the rows that hold it.
 */
@Stable
fun interface HikeLineLookup<in K> {
    fun lineOf(key: K): HikeLineSketch?

    companion object {
        /** No row has a line yet: every tile shows its stand-in icon. */
        val None: HikeLineLookup<Any?> = HikeLineLookup { null }
    }
}

/**
 * A [HikeLineLookup] over [lines] that reads the state only when a row's tile asks, so the caller
 * that collects the lines never recomposes when one lands.
 */
@Composable
fun <K> rememberHikeLineLookup(lines: State<Map<K, HikeLineSketch>>): HikeLineLookup<K> =
    remember(lines) { HikeLineLookup { key -> lines.value[key] } }

/**
 * What a community listing's row leads with, in Community browse and in search: the trail's own
 * line on a tile of the listing's tint, the hue its route is drawn in on the map.
 *
 * The leaf that reads this listing's line, so that nothing above it does: a line landing
 * recomposes this tile alone. A listing with no line coming (found by name only, or its route
 * refused) keeps the route symbol.
 */
@Composable
fun CommunityRowMark(listingId: String, tint: Color, lines: HikeLineLookup<String>, modifier: Modifier = Modifier) {
    val sketch by remember(listingId, lines) { derivedStateOf { lines.lineOf(listingId) } }
    HikeLineTile(
        sketch = sketch,
        tint = tint,
        standInIcon = OpenHikesIcons.Route,
        modifier = modifier,
        lineTestTag = OpenHikesTestTags.communityRowLine(listingId)
    )
}

/**
 * What a hike's row leads with: the hike's own line, in white on a rounded tile of the hike's
 * route color, with a dot where the walk began. A route color too light for white to stand on is
 * darkened for the tile ([underWhiteLine]), keeping its hue.
 *
 * Until the line has been read (and for a recording, which has no line until it stops) the tile
 * carries [standInIcon] instead, and the line fades in over it. The tile is decoration: the row's
 * title and subtitle say what it shows, so it adds nothing to the row's merged semantics.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun HikeLineTile(
    sketch: HikeLineSketch?,
    tint: Color,
    @DrawableRes standInIcon: Int,
    modifier: Modifier = Modifier,
    lineTestTag: String? = null
) {
    val tileColor = remember(tint) { tint.underWhiteLine() }
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(TileSize)
            .clip(RoundedCornerShape(TileCornerRadius))
            .background(tileColor)
    ) {
        Crossfade(
            targetState = sketch,
            animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
            label = "hikeLineTile"
        ) { shown ->
            if (shown != null) {
                HikeLineDrawing(
                    sketch = shown,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(TileInset)
                        .then(if (lineTestTag != null) Modifier.testTag(lineTestTag) else Modifier)
                )
            } else {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                    Icon(
                        painter = painterResource(standInIcon),
                        contentDescription = null,
                        tint = TileContentColor,
                        modifier = Modifier.size(TileIconSize)
                    )
                }
            }
        }
    }
}

/**
 * This color, opaque, as a tile the white line can be seen on: unchanged when white already stands
 * on it at 3:1, otherwise darkened (each channel scaled down alike, so the hue stays) just enough.
 *
 * A community listing's tint is any hue at the brightness the map draws routes in, and a yellow or
 * a light green there leaves a white line at half that contrast. Every color of the palette a
 * saved hike is drawn in passes as it is.
 */
internal fun Color.underWhiteLine(): Color {
    val opaque = convert(ColorSpaces.Srgb).copy(alpha = 1f)
    if (opaque.luminance() <= TILE_MAX_LUMINANCE) return opaque
    var dark = 0f
    var light = 1f
    repeat(TILE_DARKENING_STEPS) {
        val middle = (dark + light) / 2f
        if (opaque.scaled(middle).luminance() <= TILE_MAX_LUMINANCE) dark = middle else light = middle
    }
    return opaque.scaled(dark)
}

private fun Color.scaled(factor: Float): Color = Color(red * factor, green * factor, blue * factor)

/**
 * Lays [sketch]'s unit square into the largest square that fits, centered, and strokes each run as
 * its own polyline so no pause is ever drawn. The path is built once per size and sketch, never
 * per frame.
 */
@Composable
private fun HikeLineDrawing(sketch: HikeLineSketch, modifier: Modifier = Modifier) {
    Spacer(
        modifier = modifier.drawWithCache {
            val side = min(size.width, size.height)
            val left = (size.width - side) / 2f
            val top = (size.height - side) / 2f
            fun place(x: Double, y: Double) = Offset(left + x.toFloat() * side, top + y.toFloat() * side)

            val path = Path()
            for (run in sketch.runs) {
                val first = place(run.first().x, run.first().y)
                path.moveTo(first.x, first.y)
                for (index in 1 until run.size) {
                    val next = place(run[index].x, run[index].y)
                    path.lineTo(next.x, next.y)
                }
            }
            val stroke = Stroke(
                width = TileLineWidth.toPx(),
                cap = StrokeCap.Round,
                join = StrokeJoin.Round
            )
            val start = sketch.start?.let { place(it.x, it.y) }
            val startRadius = TileStartDotSize.toPx() / 2f
            onDrawBehind {
                drawPath(path = path, color = TileContentColor, style = stroke)
                if (start != null) drawCircle(color = TileContentColor, radius = startRadius, center = start)
            }
        }
    )
}
