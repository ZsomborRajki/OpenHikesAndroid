package app.openhikes.core.ui.components

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.FirstRunTip
import app.openhikes.core.ui.R
import app.openhikes.core.ui.testing.OpenHikesTestTags

private val TipCardCornerRadius = 20.dp
private val TipCardBorderWidth = 1.dp
private val TipCardStartPadding = 14.dp
private val TipCardEndPadding = 4.dp
private val TipCardVerticalPadding = 12.dp
private val TipBadgeToTextGap = 12.dp
private val TipTextToCloseGap = 4.dp
private val TipTextVerticalGap = 2.dp
private val TipTextTopPadding = 1.dp
private val TipIconBadgeSize = 40.dp
private val TipIconSize = 20.dp
private val TipCloseTouchTarget = 48.dp
private val TipCloseIconSize = 18.dp
private val TipPointerBase = 16.dp
private val TipPointerDepth = 8.dp
private val TipPointerOverlap = 1.5.dp
private val TipInlineElevation = 0.dp
private val TipMapElevation = 4.dp
private val TipEndPointerTopPadding = 24.dp

/** Minimum top padding keeping an end pointer below the card's rounded corner. */
val FirstRunTipEndPointerMinTopPadding: Dp = TipCardCornerRadius

/** Half of the pointer triangle base height, used to align the pointer center with a control. */
val FirstRunTipEndPointerHalfBase: Dp = TipPointerBase / 2

/** Default vertical distance from the card's top edge to the center of an end pointer. */
val FirstRunTipEndPointerDefaultCenterOffset: Dp = TipEndPointerTopPadding + FirstRunTipEndPointerHalfBase

/**
 * Presentation metadata tying each [FirstRunTip] to its localized copy and the exact Material
 * Symbol drawn by the control it explains.
 */
@Immutable
data class FirstRunTipPresentation(
    @param:StringRes val titleRes: Int,
    @param:StringRes val messageRes: Int,
    @param:DrawableRes val iconRes: Int,
    val usesRecordAccent: Boolean = false
) {
    companion object {
        fun forTip(tip: FirstRunTip): FirstRunTipPresentation = when (tip) {
            FirstRunTip.RECORD_HIKE -> FirstRunTipPresentation(
                titleRes = R.string.first_run_tip_record_hike_title,
                messageRes = R.string.first_run_tip_record_hike_message,
                iconRes = OpenHikesIcons.Record,
                usesRecordAccent = true
            )
            FirstRunTip.MAKE_TRAIL -> FirstRunTipPresentation(
                titleRes = R.string.first_run_tip_make_trail_title,
                messageRes = R.string.first_run_tip_make_trail_message,
                iconRes = OpenHikesIcons.Route
            )
            FirstRunTip.COMMUNITY_TAB -> FirstRunTipPresentation(
                titleRes = R.string.first_run_tip_community_tab_title,
                messageRes = R.string.first_run_tip_community_tab_message,
                iconRes = OpenHikesIcons.Hiking
            )
            FirstRunTip.SEARCH_THIS_AREA -> FirstRunTipPresentation(
                titleRes = R.string.first_run_tip_search_this_area_title,
                messageRes = R.string.first_run_tip_search_this_area_message,
                iconRes = OpenHikesIcons.Search
            )
            FirstRunTip.ADD_PLACE -> FirstRunTipPresentation(
                titleRes = R.string.first_run_tip_add_place_title,
                messageRes = R.string.first_run_tip_add_place_message,
                iconRes = OpenHikesIcons.AddLocation
            )
            FirstRunTip.PLACES_NEARBY -> FirstRunTipPresentation(
                titleRes = R.string.first_run_tip_places_nearby_title,
                messageRes = R.string.first_run_tip_places_nearby_message,
                iconRes = OpenHikesIcons.PoiViewpoint
            )
            FirstRunTip.OFFLINE_MAPS -> FirstRunTipPresentation(
                titleRes = R.string.first_run_tip_offline_maps_title,
                messageRes = R.string.first_run_tip_offline_maps_message,
                iconRes = OpenHikesIcons.Download
            )
            FirstRunTip.MAKER_MAP_STOPS -> FirstRunTipPresentation(
                titleRes = R.string.first_run_tip_maker_stops_title,
                messageRes = R.string.first_run_tip_maker_stops_message,
                iconRes = OpenHikesIcons.TouchApp
            )
            FirstRunTip.MAKER_ROUTE_CHOICE -> FirstRunTipPresentation(
                titleRes = R.string.first_run_tip_maker_route_choice_title,
                messageRes = R.string.first_run_tip_maker_route_choice_message,
                iconRes = OpenHikesIcons.AltRoute
            )
        }
    }
}

/**
 * Visual surface treatment distinguishing sheet-inline tips from floating map tip cards.
 */
enum class FirstRunTipStyle {
    INLINE,
    MAP_OVERLAY
}

/**
 * Optional directional pointer edge connecting a floating map tip card to its target control.
 */
enum class TipPointerEdge {
    NONE,
    TOP,

    /** Pointer on the trailing edge, measured down from the card's top edge. */
    END,

    /**
     * Pointer on the trailing edge, measured up from the card's bottom edge. Used when the card
     * rests on the same baseline as its target, so the pointer stays aligned however tall the
     * copy grows with font scale.
     */
    END_BOTTOM
}

/**
 * Material 3 Expressive contextual first-run tip card shared across map overlays and inline sheet
 * slots. Never uses blur/glass or modal popovers so underlying controls and dialogs remain
 * unobstructed.
 */
@Composable
fun FirstRunTipCard(
    tip: FirstRunTip,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    style: FirstRunTipStyle = FirstRunTipStyle.INLINE,
    pointerEdge: TipPointerEdge = TipPointerEdge.NONE,
    endPointerTopPadding: Dp = TipEndPointerTopPadding,
    endPointerBottomPadding: Dp = TipEndPointerTopPadding,
    cardTestTag: String = OpenHikesTestTags.firstRunTip(tip.stableId)
) {
    val presentation = FirstRunTipPresentation.forTip(tip)
    val containerColor = MaterialTheme.colorScheme.surfaceContainerHighest
    val borderColor = MaterialTheme.colorScheme.outlineVariant
    val shadowElevation: Dp = if (style == FirstRunTipStyle.MAP_OVERLAY) TipMapElevation else TipInlineElevation
    val absorbMapTaps = style == FirstRunTipStyle.MAP_OVERLAY
    val renderSurface: @Composable (Modifier) -> Unit = { surfaceModifier ->
        TipCardSurface(
            tip = tip,
            presentation = presentation,
            containerColor = containerColor,
            borderColor = borderColor,
            shadowElevation = shadowElevation,
            absorbMapTaps = absorbMapTaps,
            cardTestTag = cardTestTag,
            onDismiss = onDismiss,
            modifier = surfaceModifier
        )
    }

    when (pointerEdge) {
        TipPointerEdge.NONE -> renderSurface(modifier)
        TipPointerEdge.TOP -> TopPointerTipLayout(
            containerColor = containerColor,
            borderColor = borderColor,
            modifier = modifier,
            card = { renderSurface(Modifier) }
        )
        TipPointerEdge.END -> EndPointerTipLayout(
            containerColor = containerColor,
            borderColor = borderColor,
            pointerEdgePadding = endPointerTopPadding.coerceAtLeast(TipCardCornerRadius),
            anchorToBottom = false,
            modifier = modifier,
            card = { renderSurface(Modifier.weight(1f, fill = false)) }
        )
        TipPointerEdge.END_BOTTOM -> EndPointerTipLayout(
            containerColor = containerColor,
            borderColor = borderColor,
            pointerEdgePadding = endPointerBottomPadding.coerceAtLeast(TipCardCornerRadius),
            anchorToBottom = true,
            modifier = modifier,
            card = { renderSurface(Modifier.weight(1f, fill = false)) }
        )
    }
}

@Composable
private fun TopPointerTipLayout(
    containerColor: Color,
    borderColor: Color,
    modifier: Modifier = Modifier,
    card: @Composable () -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
    ) {
        TopPointerTriangle(
            fillColor = containerColor,
            borderColor = borderColor,
            modifier = Modifier
                .offset(y = TipPointerOverlap)
                .zIndex(1f)
        )
        card()
    }
}

@Composable
private fun EndPointerTipLayout(
    containerColor: Color,
    borderColor: Color,
    pointerEdgePadding: Dp,
    anchorToBottom: Boolean,
    modifier: Modifier = Modifier,
    card: @Composable RowScope.() -> Unit
) {
    Row(
        verticalAlignment = if (anchorToBottom) Alignment.Bottom else Alignment.Top,
        modifier = modifier
    ) {
        card()
        EndPointerTriangle(
            fillColor = containerColor,
            borderColor = borderColor,
            modifier = Modifier
                .padding(
                    top = if (anchorToBottom) 0.dp else pointerEdgePadding,
                    bottom = if (anchorToBottom) pointerEdgePadding else 0.dp
                )
                .offset(x = -TipPointerOverlap)
                .zIndex(1f)
        )
    }
}

@Composable
private fun TipCardSurface(
    tip: FirstRunTip,
    presentation: FirstRunTipPresentation,
    containerColor: Color,
    borderColor: Color,
    shadowElevation: Dp,
    absorbMapTaps: Boolean,
    cardTestTag: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val tapConsumingModifier = if (absorbMapTaps) {
        Modifier.pointerInput(tip) { detectTapGestures { } }
    } else {
        Modifier
    }
    Surface(
        shape = RoundedCornerShape(TipCardCornerRadius),
        color = containerColor,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(TipCardBorderWidth, borderColor),
        shadowElevation = shadowElevation,
        modifier = modifier
            .then(tapConsumingModifier)
            .testTag(cardTestTag)
    ) {
        Row(
            verticalAlignment = Alignment.Top,
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    start = TipCardStartPadding,
                    end = TipCardEndPadding,
                    top = TipCardVerticalPadding,
                    bottom = TipCardVerticalPadding
                )
        ) {
            TipLeadingBadge(
                iconRes = presentation.iconRes,
                usesRecordAccent = presentation.usesRecordAccent
            )
            Spacer(modifier = Modifier.width(TipBadgeToTextGap))
            TipTextBlock(
                titleRes = presentation.titleRes,
                messageRes = presentation.messageRes,
                modifier = Modifier.weight(1f)
            )
            Spacer(modifier = Modifier.width(TipTextToCloseGap))
            TipCloseButton(
                tipId = tip.stableId,
                onDismiss = onDismiss
            )
        }
    }
}

@Composable
private fun TipTextBlock(@StringRes titleRes: Int, @StringRes messageRes: Int, modifier: Modifier = Modifier) {
    Column(
        verticalArrangement = Arrangement.spacedBy(TipTextVerticalGap),
        modifier = modifier
            .padding(top = TipTextTopPadding)
            .semantics(mergeDescendants = true) {}
    ) {
        Text(
            text = stringResource(titleRes),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface
        )
        Text(
            text = stringResource(messageRes),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun TipCloseButton(tipId: String, onDismiss: () -> Unit) {
    IconButton(
        onClick = onDismiss,
        modifier = Modifier
            .defaultMinSize(minWidth = TipCloseTouchTarget, minHeight = TipCloseTouchTarget)
            .testTag(OpenHikesTestTags.firstRunTipClose(tipId))
    ) {
        Icon(
            painter = painterResource(OpenHikesIcons.Close),
            contentDescription = stringResource(R.string.first_run_tip_close_description),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(TipCloseIconSize)
        )
    }
}

@Composable
private fun TipLeadingBadge(@DrawableRes iconRes: Int, usesRecordAccent: Boolean) {
    val badgeContainer = if (usesRecordAccent) {
        MaterialTheme.colorScheme.errorContainer
    } else {
        MaterialTheme.colorScheme.primaryContainer
    }
    val iconTint = if (usesRecordAccent) {
        MaterialTheme.colorScheme.error
    } else {
        MaterialTheme.colorScheme.onPrimaryContainer
    }
    Surface(
        shape = CircleShape,
        color = badgeContainer,
        modifier = Modifier.size(TipIconBadgeSize)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(TipIconSize)
            )
        }
    }
}

@Composable
private fun TopPointerTriangle(fillColor: Color, borderColor: Color, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier.size(width = TipPointerBase, height = TipPointerDepth)) {
        val path = Path().apply {
            moveTo(size.width / 2f, 0f)
            lineTo(size.width, size.height)
            lineTo(0f, size.height)
            close()
        }
        drawPath(path = path, color = fillColor)
        drawLine(
            color = borderColor,
            start = androidx.compose.ui.geometry.Offset(0f, size.height),
            end = androidx.compose.ui.geometry.Offset(size.width / 2f, 0f),
            strokeWidth = TipCardBorderWidth.toPx()
        )
        drawLine(
            color = borderColor,
            start = androidx.compose.ui.geometry.Offset(size.width / 2f, 0f),
            end = androidx.compose.ui.geometry.Offset(size.width, size.height),
            strokeWidth = TipCardBorderWidth.toPx()
        )
    }
}

@Composable
private fun EndPointerTriangle(fillColor: Color, borderColor: Color, modifier: Modifier = Modifier) {
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Canvas(modifier = modifier.size(width = TipPointerDepth, height = TipPointerBase)) {
        val tipX = if (isRtl) 0f else size.width
        val baseX = if (isRtl) size.width else 0f
        val path = Path().apply {
            moveTo(baseX, 0f)
            lineTo(tipX, size.height / 2f)
            lineTo(baseX, size.height)
            close()
        }
        drawPath(path = path, color = fillColor)
        drawLine(
            color = borderColor,
            start = androidx.compose.ui.geometry.Offset(baseX, 0f),
            end = androidx.compose.ui.geometry.Offset(tipX, size.height / 2f),
            strokeWidth = TipCardBorderWidth.toPx()
        )
        drawLine(
            color = borderColor,
            start = androidx.compose.ui.geometry.Offset(tipX, size.height / 2f),
            end = androidx.compose.ui.geometry.Offset(baseX, size.height),
            strokeWidth = TipCardBorderWidth.toPx()
        )
    }
}
