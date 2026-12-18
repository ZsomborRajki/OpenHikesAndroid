package app.openhikes.feature.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.ui.testing.OpenHikesTestTags

private val LinkMinHeight = 52.dp
private val RowHorizontalPadding = 16.dp
private val RowVerticalPadding = 12.dp
private val IconSize = 20.dp

/**
 * *OpenHikes Pro*: the way to the paywall for a hiker who has not subscribed, and to Google Play's
 * page for the subscription for one who has. Drawn whatever Play says and whatever keys the build
 * has, so a subscriber reinstalling can always reach Restore Purchases, and Pro can always be found.
 */
@Composable
internal fun SettingsProSection(isSubscribed: Boolean, onOpenPro: () -> Unit) {
    val title = stringResource(R.string.settings_pro_title)
    val subscribed = stringResource(R.string.settings_pro_subscribed)
    val hint = stringResource(
        if (isSubscribed) R.string.settings_pro_manage_hint else R.string.settings_pro_paywall_hint
    )
    SettingsSection(title = stringResource(R.string.settings_section_subscription)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = LinkMinHeight)
                .clickable(role = Role.Button, onClick = onOpenPro)
                .semantics(mergeDescendants = true) {
                    contentDescription = if (isSubscribed) "$title, $subscribed. $hint" else "$title. $hint"
                }
                .padding(horizontal = RowHorizontalPadding, vertical = RowVerticalPadding)
                .testTag(OpenHikesTestTags.SETTINGS_PRO_ROW),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                painter = painterResource(OpenHikesIcons.Landscape),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(IconSize)
            )
            // "Subscribed" sits under the title, so at large text neither squeezes the other.
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                if (isSubscribed) {
                    Text(
                        text = subscribed,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Icon(
                painter = painterResource(if (isSubscribed) OpenHikesIcons.OpenInNew else OpenHikesIcons.ChevronRight),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(IconSize)
            )
        }
    }
}

/** A subscriber's OpenHikes Pro row opens Google Play's subscription page; anyone else's, the paywall. */
internal fun openPro(isSubscribed: Boolean, manageUrl: String, uriHandler: UriHandler, onOpenPaywall: () -> Unit) {
    if (isSubscribed) {
        runCatching { uriHandler.openUri(manageUrl) }
    } else {
        onOpenPaywall()
    }
}
