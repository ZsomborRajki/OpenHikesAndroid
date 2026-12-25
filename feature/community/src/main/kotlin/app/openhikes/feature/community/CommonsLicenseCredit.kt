package app.openhikes.feature.community

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.openhikes.core.model.CommonsPhotoCredit
import app.openhikes.core.ui.components.ScrollingAlertDialog
import app.openhikes.core.ui.testing.OpenHikesTestTags

private val CreditTouchTarget = 48.dp
private const val CREDIT_SCRIM_ALPHA = 0.72f

/**
 * A Commons photo's credit as a pill over its picture, on the detail card and in a group, which
 * opens [CommonsLicenseDialog].
 */
@Composable
internal fun CommonsLicenseCreditPill(
    credit: CommonsPhotoCredit,
    maxLines: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val label = CommunityFormatters.formatCreditLine(LocalContext.current, credit)
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = Color.Black.copy(alpha = CREDIT_SCRIM_ALPHA),
        contentColor = Color.White,
        modifier = modifier
            .defaultMinSize(minHeight = CreditTouchTarget)
            .testTag(OpenHikesTestTags.PHOTO_LICENSE_CREDIT)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                maxLines = maxLines,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/** A Commons photo's author and license, with links to its Commons page and the license. */
@Composable
internal fun CommonsLicenseDialog(credit: CommonsPhotoCredit, onOpenUrl: (String) -> Unit, onDismiss: () -> Unit) {
    ScrollingAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(R.string.community_photo_license_dialog_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                credit.author?.takeIf(String::isNotBlank)?.let { author ->
                    Text(
                        text = stringResource(R.string.community_photo_license_author, author),
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
                Text(
                    text = stringResource(R.string.community_photo_license_name, credit.license.name),
                    style = MaterialTheme.typography.bodyMedium
                )
                TextButton(
                    onClick = { onOpenUrl(credit.license.sourceUrl) },
                    modifier = Modifier.defaultMinSize(minHeight = CreditTouchTarget)
                ) {
                    Text(text = stringResource(R.string.community_photo_view_on_commons))
                }
                credit.license.url?.takeIf(String::isNotBlank)?.let { licenseUrl ->
                    TextButton(
                        onClick = { onOpenUrl(licenseUrl) },
                        modifier = Modifier.defaultMinSize(minHeight = CreditTouchTarget)
                    ) {
                        Text(text = stringResource(R.string.community_photo_view_license, credit.license.name))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.defaultMinSize(minHeight = CreditTouchTarget)
            ) {
                Text(text = stringResource(R.string.community_photo_close))
            }
        }
    )
}
