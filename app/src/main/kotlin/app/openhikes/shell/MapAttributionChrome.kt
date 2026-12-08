package app.openhikes.shell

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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
            Text(
                text = compactText,
                style = MaterialTheme.typography.labelSmall,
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

@Composable
internal fun MapAttributionDialog(attribution: MapAttribution, onDismiss: () -> Unit, onOpenUrl: (String) -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(OpenHikesTestTags.MAP_ATTRIBUTION_DIALOG),
        title = { Text(text = stringResource(R.string.map_attribution_dialog_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(AttributionDialogSpacing)) {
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
                modifier = Modifier.defaultMinSize(minHeight = AttributionTouchTarget)
            ) {
                Text(text = stringResource(R.string.map_attribution_dialog_close))
            }
        }
    )
}

@Composable
private fun AttributionCreditRow(credit: MapAttributionCredit, onOpenUrl: (String) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = AttributionTouchTarget)
            .clickable(role = Role.Button) { onOpenUrl(credit.url) }
            .semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = credit.plainText,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = credit.url,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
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
