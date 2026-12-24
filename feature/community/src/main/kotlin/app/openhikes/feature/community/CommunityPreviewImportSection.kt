package app.openhikes.feature.community

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onVisibilityChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.ui.R as UiR
import app.openhikes.core.ui.components.LibraryUnavailableNotice
import app.openhikes.core.ui.components.NeutralButton
import app.openhikes.core.ui.components.announced
import app.openhikes.core.ui.testing.OpenHikesTestTags

private val ImportTouchTarget = 48.dp
private val ImportSpinnerSize = 18.dp
private val ImportSpinnerStroke = 2.dp

@Composable
internal fun CommunityPreviewImportSection(
    isSaved: Boolean,
    isImporting: Boolean,
    importError: Boolean,
    failedPhotoCount: Int,
    isRetryingPhotos: Boolean,
    onImport: () -> Unit,
    onRetryFailedPhotos: () -> Unit,
    modifier: Modifier = Modifier,
    photoRetryFailed: Boolean = false,
    onSaveResultSeen: () -> Unit = {},
    isLibraryUnavailable: Boolean = false
) {
    // This section is the end of a long page: what it says of a save is seen once it is on screen.
    val saysSaveResult = Modifier.onVisibilityChanged { isVisible -> if (isVisible) onSaveResultSeen() }
    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier.fillMaxWidth()
    ) {
        CommunityImportPrimaryButton(
            isSaved = isSaved,
            isImporting = isImporting,
            enabled = !isLibraryUnavailable,
            onImport = onImport
        )
        if (isLibraryUnavailable) LibraryUnavailableNotice()
        if (isSaved && failedPhotoCount == 0) {
            Text(
                text = stringResource(R.string.community_preview_already_in_list),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (importError) {
            Text(
                text = stringResource(R.string.community_preview_import_failed),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = saysSaveResult
            )
        }
        if (failedPhotoCount > 0) {
            CommunityImportFailedPhotosNotice(
                failedPhotoCount = failedPhotoCount,
                isRetryingPhotos = isRetryingPhotos,
                photoRetryFailed = photoRetryFailed,
                onRetryFailedPhotos = onRetryFailedPhotos,
                modifier = saysSaveResult
            )
        }
    }
}

@Composable
private fun CommunityImportPrimaryButton(
    isSaved: Boolean,
    isImporting: Boolean,
    enabled: Boolean,
    onImport: () -> Unit
) {
    Button(
        onClick = onImport,
        enabled = enabled && !isImporting,
        modifier = Modifier
            .fillMaxWidth()
            .testTag(OpenHikesTestTags.COMMUNITY_IMPORT_BUTTON)
    ) {
        if (isImporting) {
            CircularProgressIndicator(
                strokeWidth = ImportSpinnerStroke,
                color = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.size(ImportSpinnerSize)
            )
            Spacer(modifier = Modifier.width(ButtonDefaults.IconSpacing))
            Text(text = stringResource(R.string.community_preview_adding))
        } else {
            Icon(
                painter = painterResource(if (isSaved) OpenHikesIcons.CheckCircle else OpenHikesIcons.Add),
                contentDescription = null,
                modifier = Modifier.size(ButtonDefaults.IconSize)
            )
            Spacer(modifier = Modifier.width(ButtonDefaults.IconSpacing))
            Text(
                text = stringResource(
                    if (isSaved) {
                        R.string.community_preview_open_in_my_hikes
                    } else {
                        R.string.community_preview_add_to_my_hikes
                    }
                )
            )
        }
    }
}

@Composable
private fun CommunityImportFailedPhotosNotice(
    failedPhotoCount: Int,
    isRetryingPhotos: Boolean,
    photoRetryFailed: Boolean,
    onRetryFailedPhotos: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = modifier) {
        Text(
            text = pluralStringResource(
                R.plurals.community_preview_photos_failed,
                failedPhotoCount,
                failedPhotoCount
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error
        )
        if (photoRetryFailed) {
            Text(
                text = stringResource(UiR.string.community_photos_retry_failed),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.announced()
            )
        }
        NeutralButton(
            onClick = onRetryFailedPhotos,
            enabled = !isRetryingPhotos,
            modifier = Modifier.testTag(OpenHikesTestTags.COMMUNITY_IMPORT_RETRY_PHOTOS)
        ) {
            Text(text = stringResource(R.string.community_try_again))
        }
    }
}

@Composable
internal fun CommunityOsmAttributionFooter(
    osmRelationUrl: String?,
    onOpenUrl: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(2.dp),
        modifier = modifier
            .fillMaxWidth()
            .testTag(OpenHikesTestTags.COMMUNITY_OSM_ATTRIBUTION)
    ) {
        Text(
            text = stringResource(R.string.community_preview_osm_attribution),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (osmRelationUrl != null) {
            TextButton(
                onClick = { onOpenUrl(osmRelationUrl) },
                contentPadding = PaddingValues(horizontal = 0.dp, vertical = 4.dp),
                modifier = Modifier.defaultMinSize(minHeight = ImportTouchTarget)
            ) {
                Text(text = stringResource(R.string.community_preview_osm_link))
            }
        }
    }
}
