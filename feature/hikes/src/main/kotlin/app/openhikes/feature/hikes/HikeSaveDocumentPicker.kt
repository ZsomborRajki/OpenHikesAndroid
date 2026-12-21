package app.openhikes.feature.hikes

import android.content.ActivityNotFoundException
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
internal fun HikeSaveDocumentPicker(viewModel: HikeDetailViewModel) {
    val request by viewModel.saveRequest.collectAsStateWithLifecycle()
    val pending = request ?: return
    val registry = checkNotNull(LocalActivityResultRegistryOwner.current).activityResultRegistry
    DisposableEffect(registry, viewModel, pending.id) {
        val launcher = registry.registerHikeSave(pending, viewModel)
        onDispose { launcher.unregister() }
    }
}

/**
 * Registers on every entry with the same key for the same request, including a request whose
 * result already awaits delivery. Each retry has its own key, even within the same format.
 */
internal fun ActivityResultRegistry.registerHikeSave(
    request: HikeSaveRequest,
    viewModel: HikeDetailViewModel
): ActivityResultLauncher<String> {
    val launcher = register(
        "hike-save-${request.format.name}-${request.id}",
        ActivityResultContracts.CreateDocument(request.format.mimeType)
    ) { uri: Uri? -> viewModel.onSaveDocumentResult(request.id, uri?.toString()) }
    if (viewModel.claimSaveDocumentLaunch(request.id)) {
        try {
            launcher.launch(request.fileName)
        } catch (_: ActivityNotFoundException) {
            viewModel.onSaveDocumentLaunchFailed(request.id)
        } catch (_: SecurityException) {
            viewModel.onSaveDocumentLaunchFailed(request.id)
        }
    }
    return launcher
}
