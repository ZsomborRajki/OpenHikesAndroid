package app.openhikes.shell

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.openhikes.R
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.MapAttribution
import app.openhikes.core.model.MapAttributionCredit
import app.openhikes.core.ui.testing.OpenHikesTestTags

private val AttributionTouchTarget = 48.dp
private val AttributionInnerPaddingHorizontal = 10.dp
private val AttributionInnerPaddingVertical = 4.dp
private val AttributionPillElevation = 2.dp
private val AttributionDialogIconSize = 18.dp
private val AttributionDialogSpacing = 8.dp
private val AttributionDialogEdgeFade = 32.dp

/**
 * Tappable pill crediting the visible map's data sources, required on every map style.
 *
 * Drawn slim, the way map credits usually are, so it costs little map; the tap target around it
 * is still a full 48dp, with the pill resting on its bottom edge beside the other bottom chrome.
 */
@Composable
internal fun AttributionPill(compactText: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val accessibilityText = stringResource(R.string.map_attribution_button_description, compactText)
    val interactionSource = remember { MutableInteractionSource() }
    Box(
        contentAlignment = Alignment.BottomStart,
        modifier = modifier
            .defaultMinSize(minHeight = AttributionTouchTarget)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onClick
            )
            .semantics { contentDescription = accessibilityText }
            .testTag(OpenHikesTestTags.MAP_ATTRIBUTION)
    ) {
        // The ripple sits on the content, which the Surface clips to its shape. Clipping the
        // Surface itself would also cut away the shadow it draws outside that shape.
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            shadowElevation = AttributionPillElevation
        ) {
            // Credits are Latin names and links: keep them reading left to right, with the ©
            // first, inside a right-to-left layout too.
            Text(
                text = compactText,
                style = MaterialTheme.typography.labelSmall.copy(textDirection = TextDirection.Ltr),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .indication(interactionSource, ripple())
                    .padding(
                        horizontal = AttributionInnerPaddingHorizontal,
                        vertical = AttributionInnerPaddingVertical
                    )
            )
        }
    }
}

/**
 * Every credit the visible map and its overlays need, each with its full text and link.
 *
 * The credits scroll between the title and Close: in a short window at a large text size (an
 * 800×400dp landscape phone at 200%, say) the dialog cannot show them all at once, and a credit
 * that only fits off-screen must still be readable and tappable. Close stays put below them, and
 * an edge with more credits beyond it fades out, so the list never looks finished when it is not.
 */
@Composable
internal fun MapAttributionDialog(attribution: MapAttribution, onDismiss: () -> Unit, onOpenUrl: (String) -> Unit) {
    val containerColor = AlertDialogDefaults.containerColor
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(OpenHikesTestTags.MAP_ATTRIBUTION_DIALOG),
        containerColor = containerColor,
        title = { Text(text = stringResource(R.string.map_attribution_dialog_title)) },
        text = {
            val scrollState = rememberScrollState()
            Column(
                verticalArrangement = Arrangement.spacedBy(AttributionDialogSpacing),
                modifier = Modifier
                    .fadeScrolledEdges(scrollState, surfaceColor = containerColor)
                    .verticalScroll(scrollState)
            ) {
                attribution.credits.forEachIndexed { index, credit ->
                    if (index > 0) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                    AttributionCreditRow(credit = credit, onOpenUrl = onOpenUrl)
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier
                    .defaultMinSize(minHeight = AttributionTouchTarget)
                    .testTag(OpenHikesTestTags.MAP_ATTRIBUTION_CLOSE)
            ) {
                Text(text = stringResource(R.string.map_attribution_dialog_close))
            }
        }
    )
}

/**
 * Fades out the top or bottom edge of a scrolling list while there is more to scroll to that way.
 * Read in the draw phase, so scrolling redraws the fade without recomposing the credits.
 *
 * The fade is a gradient into [surfaceColor] (the dialog's own container) painted over the
 * credits, not a mask on an off-screen layer: text drawn into a transparent layer is
 * anti-aliased differently from text drawn straight onto the dialog, and that rounding differs
 * between rendering hosts, so the list would no longer match the title and Close beside it. The
 * fade only draws, so touches still reach the credits beneath it.
 */
private fun Modifier.fadeScrolledEdges(scrollState: ScrollState, surfaceColor: Color): Modifier =
    drawWithContent {
        drawContent()
        val fade = AttributionDialogEdgeFade.toPx().coerceAtMost(size.height / 2f)
        val clear = surfaceColor.copy(alpha = 0f)
        if (scrollState.canScrollBackward) {
            drawRect(
                brush = Brush.verticalGradient(0f to surfaceColor, 1f to clear, endY = fade),
                size = Size(size.width, fade)
            )
        }
        if (scrollState.canScrollForward) {
            drawRect(
                brush = Brush.verticalGradient(
                    0f to clear,
                    1f to surfaceColor,
                    startY = size.height - fade,
                    endY = size.height
                ),
                topLeft = Offset(0f, size.height - fade),
                size = Size(size.width, fade)
            )
        }
    }

@Composable
private fun AttributionCreditRow(credit: MapAttributionCredit, onOpenUrl: (String) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = AttributionTouchTarget)
            .clickable(role = Role.Button) { onOpenUrl(credit.url) }
            .semantics(mergeDescendants = true) {}
            .testTag(OpenHikesTestTags.MAP_ATTRIBUTION_CREDIT),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AttributionDialogSpacing)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = credit.plainText,
                style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Ltr),
                color = MaterialTheme.colorScheme.onSurface
            )
            // The link wraps rather than trailing off, so the whole address stays readable.
            Text(
                text = credit.url,
                style = MaterialTheme.typography.labelSmall.copy(textDirection = TextDirection.Ltr),
                color = MaterialTheme.colorScheme.primary
            )
        }
        Icon(
            painter = painterResource(OpenHikesIcons.OpenInNew),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(AttributionDialogIconSize)
        )
    }
}
