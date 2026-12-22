package app.openhikes.core.ui.components

import android.content.Context
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.IntrinsicMeasurable
import androidx.compose.ui.layout.IntrinsicMeasureScope
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasurePolicy
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.TrailPlaceRow
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.ui.R
import app.openhikes.core.ui.format.HikeMetricsFormatter
import java.net.URLEncoder
import java.util.Locale

private val BadgeDefaultSize = 44.dp
private val BadgeIconSize = 22.dp
private val RowIconSize = 22.dp
private val RowSpacing = 12.dp
private val RowTextSpacing = 2.dp

private val CampColor = Color(0xFF2E7D32)
private val CautionColor = Color(0xFFD97706)
private val JunctionColor = Color(0xFF5C6BC0)
private val ParkingColor = Color(0xFF1565C0)
private val ShelterColor = Color(0xFF8D4E2B)
private val SummitColor = Color(0xFF455A64)
private val ViewpointColor = Color(0xFF00796B)
private val WaterColor = Color(0xFF0288D1)
private val DefaultPinColor = Color(0xFF1B6E43)

@DrawableRes
fun TrailPlaceSymbol?.iconRes(): Int = when (this) {
    TrailPlaceSymbol.CAMP -> OpenHikesIcons.PoiCamp
    TrailPlaceSymbol.CAUTION -> OpenHikesIcons.Warning
    TrailPlaceSymbol.JUNCTION -> OpenHikesIcons.PoiJunction
    TrailPlaceSymbol.PARKING -> OpenHikesIcons.PoiParking
    TrailPlaceSymbol.SHELTER -> OpenHikesIcons.PoiShelter
    TrailPlaceSymbol.SUMMIT -> OpenHikesIcons.Landscape
    TrailPlaceSymbol.VIEWPOINT -> OpenHikesIcons.PoiViewpoint
    TrailPlaceSymbol.WATER -> OpenHikesIcons.PoiWater
    null -> OpenHikesIcons.Place
}

fun TrailPlaceSymbol?.tintColor(): Color = when (this) {
    TrailPlaceSymbol.CAMP -> CampColor
    TrailPlaceSymbol.CAUTION -> CautionColor
    TrailPlaceSymbol.JUNCTION -> JunctionColor
    TrailPlaceSymbol.PARKING -> ParkingColor
    TrailPlaceSymbol.SHELTER -> ShelterColor
    TrailPlaceSymbol.SUMMIT -> SummitColor
    TrailPlaceSymbol.VIEWPOINT -> ViewpointColor
    TrailPlaceSymbol.WATER -> WaterColor
    null -> DefaultPinColor
}

@StringRes
fun TrailPlaceSymbol.labelRes(): Int = when (this) {
    TrailPlaceSymbol.CAMP -> R.string.place_kind_camp
    TrailPlaceSymbol.CAUTION -> R.string.place_kind_caution
    TrailPlaceSymbol.JUNCTION -> R.string.place_kind_junction
    TrailPlaceSymbol.PARKING -> R.string.place_kind_parking
    TrailPlaceSymbol.SHELTER -> R.string.place_kind_shelter
    TrailPlaceSymbol.SUMMIT -> R.string.place_kind_summit
    TrailPlaceSymbol.VIEWPOINT -> R.string.place_kind_viewpoint
    TrailPlaceSymbol.WATER -> R.string.place_kind_water
}

@StringRes
fun TrailPlaceSymbol.chipLabelRes(): Int = when (this) {
    TrailPlaceSymbol.CAMP -> R.string.place_chip_camp
    TrailPlaceSymbol.PARKING -> R.string.place_chip_parking
    TrailPlaceSymbol.SHELTER -> R.string.place_chip_shelter
    TrailPlaceSymbol.SUMMIT -> R.string.place_chip_summit
    TrailPlaceSymbol.VIEWPOINT -> R.string.place_chip_viewpoint
    TrailPlaceSymbol.WATER -> R.string.place_chip_water
    TrailPlaceSymbol.CAUTION,
    TrailPlaceSymbol.JUNCTION -> labelRes()
}

fun TrailPlaceSymbol?.unnamedDisplayName(context: Context): String =
    context.getString(this?.labelRes() ?: R.string.place_unnamed_fallback)

/**
 * What a place of this kind is called: its own [name], or its kind in the hiker's language when it
 * has none. The one rule for a place's row, its screen, and its map pin, so they always agree.
 */
fun TrailPlaceSymbol?.displayName(name: String, context: Context): String =
    name.trim().ifEmpty { unnamedDisplayName(context) }

fun TrailPoint.displayName(context: Context): String = symbolKind.displayName(name, context)

@Composable
fun TrailPoint.rememberDisplayName(): String {
    val context = LocalContext.current
    return displayName(context)
}

/**
 * Links to a place for the share flows; its text is [app.openhikes.core.ui.format.CoordinateFormatter]'s.
 */
object TrailPlaceCoordinates {
    fun geoUri(coordinate: GeoCoordinate, title: String): String {
        val lat = String.format(Locale.US, "%.6f", coordinate.latitude)
        val lon = String.format(Locale.US, "%.6f", coordinate.longitude)
        val encodedTitle = URLEncoder.encode(title, Charsets.UTF_8.name())
        return "geo:$lat,$lon?q=$lat,$lon($encodedTitle)"
    }
}

/**
 * Circular colored category badge heading a place screen or card.
 */
@Composable
fun TrailPlaceBadge(
    symbol: TrailPlaceSymbol?,
    modifier: Modifier = Modifier,
    size: Dp = BadgeDefaultSize,
    iconSize: Dp = BadgeIconSize,
    alpha: Float = 1f
) {
    Surface(
        shape = CircleShape,
        color = symbol.tintColor().copy(alpha = alpha),
        contentColor = Color.White,
        modifier = modifier.size(size)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                painter = painterResource(symbol.iconRes()),
                contentDescription = null,
                modifier = Modifier.size(iconSize)
            )
        }
    }
}

/**
 * Shared row body for a [TrailPlaceRow] used by hike detail, recording, Places Around Trail,
 * and Places Nearby lists.
 *
 * The distance sits beside the name while the name keeps most of the row. Once the distance
 * would leave the name less than [MIN_NAME_SHARE] of the room after the icon (large text, where
 * the distance grows with the name), or less than the text's longest word (a long compound
 * name such as *Wanderparkplatz*), the distance moves under the text and the name takes the
 * row's whole width, so it breaks between words instead of inside one. The name is never cut:
 * the row is how a hiker tells places apart. A single word wider than the whole row (a compound
 * name at 200% in the side panel) breaks where the line runs out, with no hyphen: a name is in
 * its place's language, not the app's, so the app language's hyphenation would split it in the
 * wrong place (English rules give `Aussicht-spunkt`) and add a hyphen a reader could take for
 * part of the name (`Hans-Ertl-Weg`).
 */
@Composable
fun TrailPlaceRowContent(
    row: TrailPlaceRow,
    distanceUnit: DistanceUnit,
    modifier: Modifier = Modifier,
    trailingDistanceMeters: Double? = row.anchor?.distanceAlongRouteMeters,
    noteMaxLines: Int = 2
) {
    val place = row.place
    val title = place.rememberDisplayName()
    val offTrailText = row.offRouteMeters?.takeIf { !row.isOnTheLine }?.let { meters ->
        stringResource(
            R.string.place_off_trail_distance,
            HikeMetricsFormatter.formatDistance(meters, distanceUnit)
        )
    }
    val iconTint = if (place.symbolKind == TrailPlaceSymbol.CAUTION) {
        CautionColor
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }

    Layout(
        content = {
            Icon(
                painter = painterResource(place.symbolKind.iconRes()),
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(RowIconSize)
            )
            TrailPlaceRowTextColumn(
                title = title,
                offTrailText = offTrailText,
                note = place.note,
                noteMaxLines = noteMaxLines
            )
            if (trailingDistanceMeters != null) {
                Text(
                    text = HikeMetricsFormatter.formatDistance(trailingDistanceMeters, distanceUnit),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
            }
        },
        measurePolicy = TrailPlaceRowMeasurePolicy,
        modifier = modifier
    )
}

/** Least share of the room after the icon the name keeps before the distance moves under it. */
private const val MIN_NAME_SHARE = 2f / 3f

/**
 * Lays out the icon, the text column, and the optional distance as a centered row, or with the
 * distance under the text once beside it would squeeze the name (see [TrailPlaceRowContent]).
 * Side by side it places everything exactly as a `Row` with `spacedBy(RowSpacing)`, a weighted
 * text column, and `CenterVertically` would.
 *
 * Its intrinsic sizes follow the same choice, so a parent that asks for them (`IntrinsicSize`, a
 * lazy list's item sizing) gets the height the row will really have. The default intrinsics a
 * `Layout` derives from [measure] would not: they hand back a child as wide as the constraints
 * allow, which would leave the name no room at all.
 */
private object TrailPlaceRowMeasurePolicy : MeasurePolicy {
    override fun MeasureScope.measure(measurables: List<Measurable>, constraints: Constraints): MeasureResult {
        val spacing = RowSpacing.roundToPx()
        val textGap = RowTextSpacing.roundToPx()
        val icon = measurables[0].measure(Constraints())
        val textColumn = measurables[1]
        val textStart = icon.width + spacing
        val bounded = constraints.hasBoundedWidth
        val afterIcon = if (bounded) (constraints.maxWidth - textStart).coerceAtLeast(0) else Constraints.Infinity
        val distance = measurables.getOrNull(2)?.measure(Constraints(maxWidth = afterIcon))

        val stacked = distance != null && bounded && isStacked(afterIcon, distance.width, spacing, textColumn)
        val columnWidth = when {
            !bounded -> textColumn.maxIntrinsicWidth(Constraints.Infinity)
            stacked || distance == null -> afterIcon
            else -> besideWidth(afterIcon, distance.width, spacing)
        }
        val text = textColumn.measure(
            Constraints(minWidth = columnWidth, maxWidth = columnWidth, maxHeight = constraints.maxHeight)
        )
        val textBlockHeight = if (stacked) text.height + textGap + distance.height else text.height
        val contentHeight = maxOf(icon.height, textBlockHeight, if (stacked) 0 else distance?.height ?: 0)
        val height = contentHeight.coerceIn(constraints.minHeight, constraints.maxHeight)
        val width = if (bounded) {
            constraints.maxWidth
        } else {
            textStart + text.width + (distance?.let { spacing + it.width } ?: 0)
        }.coerceAtLeast(constraints.minWidth)

        return layout(width, height) {
            val center = Alignment.CenterVertically
            icon.placeRelative(0, center.align(icon.height, height))
            if (stacked) {
                val top = center.align(textBlockHeight, height)
                text.placeRelative(textStart, top)
                distance.placeRelative(textStart, top + text.height + textGap)
            } else {
                text.placeRelative(textStart, center.align(text.height, height))
                distance?.placeRelative(textStart + text.width + spacing, center.align(distance.height, height))
            }
        }
    }

    /** Narrowest the row gets: the distance under the name, which then breaks at every chance. */
    override fun IntrinsicMeasureScope.minIntrinsicWidth(measurables: List<IntrinsicMeasurable>, height: Int): Int {
        val textWidth = maxOf(
            measurables[1].minIntrinsicWidth(Constraints.Infinity),
            measurables.getOrNull(2)?.maxIntrinsicWidth(Constraints.Infinity) ?: 0
        )
        return measurables[0].maxIntrinsicWidth(Constraints.Infinity) + RowSpacing.roundToPx() + textWidth
    }

    /** Widest the row wants: everything on one line, side by side. */
    override fun IntrinsicMeasureScope.maxIntrinsicWidth(measurables: List<IntrinsicMeasurable>, height: Int): Int {
        val spacing = RowSpacing.roundToPx()
        val distance = measurables.getOrNull(2)?.let { spacing + it.maxIntrinsicWidth(Constraints.Infinity) } ?: 0
        return measurables[0].maxIntrinsicWidth(Constraints.Infinity) + spacing +
            measurables[1].maxIntrinsicWidth(Constraints.Infinity) + distance
    }

    override fun IntrinsicMeasureScope.minIntrinsicHeight(measurables: List<IntrinsicMeasurable>, width: Int): Int =
        heightAt(measurables, width) { child, childWidth -> child.minIntrinsicHeight(childWidth) }

    override fun IntrinsicMeasureScope.maxIntrinsicHeight(measurables: List<IntrinsicMeasurable>, width: Int): Int =
        heightAt(measurables, width) { child, childWidth -> child.maxIntrinsicHeight(childWidth) }

    /** The height [measure] gives the row at [width], with each child's height from [childHeight]. */
    private inline fun IntrinsicMeasureScope.heightAt(
        measurables: List<IntrinsicMeasurable>,
        width: Int,
        childHeight: (IntrinsicMeasurable, Int) -> Int
    ): Int {
        val spacing = RowSpacing.roundToPx()
        val icon = measurables[0]
        val iconWidth = icon.maxIntrinsicWidth(Constraints.Infinity)
        val iconHeight = childHeight(icon, iconWidth)
        val textColumn = measurables[1]
        val distance = measurables.getOrNull(2)
        val afterIcon = (width - iconWidth - spacing).coerceAtLeast(0)
        val distanceWidth = distance?.maxIntrinsicWidth(Constraints.Infinity)?.coerceAtMost(afterIcon) ?: 0
        val distanceHeight = distance?.let { childHeight(it, distanceWidth) } ?: 0
        val textHeight = when {
            // Unbounded, the row lays everything out on one line, side by side.
            width == Constraints.Infinity -> childHeight(textColumn, textColumn.maxIntrinsicWidth(Constraints.Infinity))
            distance == null -> childHeight(textColumn, afterIcon)
            isStacked(afterIcon, distanceWidth, spacing, textColumn) ->
                childHeight(textColumn, afterIcon) + RowTextSpacing.roundToPx() + distanceHeight
            else -> childHeight(textColumn, besideWidth(afterIcon, distanceWidth, spacing))
        }
        return maxOf(iconHeight, textHeight, distanceHeight)
    }
}

/** Room the name keeps when the distance sits beside it. */
private fun besideWidth(afterIcon: Int, distanceWidth: Int, spacing: Int): Int =
    (afterIcon - spacing - distanceWidth).coerceAtLeast(0)

/**
 * Whether the distance beside the name would leave it less than [MIN_NAME_SHARE] of [afterIcon], or
 * less than its longest unbreakable run of text: a word in scripts that space their words, a single
 * character in Chinese and Japanese, which break between characters.
 */
private fun isStacked(afterIcon: Int, distanceWidth: Int, spacing: Int, textColumn: IntrinsicMeasurable): Boolean {
    val beside = besideWidth(afterIcon, distanceWidth, spacing)
    return beside < afterIcon * MIN_NAME_SHARE || beside < textColumn.minIntrinsicWidth(Constraints.Infinity)
}

@Composable
private fun TrailPlaceRowTextColumn(
    title: String,
    offTrailText: String?,
    note: String,
    noteMaxLines: Int,
    modifier: Modifier = Modifier
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(RowTextSpacing),
        modifier = modifier
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface
        )
        if (offTrailText != null) {
            Text(
                text = offTrailText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (note.isNotBlank()) {
            Text(
                text = note,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = noteMaxLines,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
