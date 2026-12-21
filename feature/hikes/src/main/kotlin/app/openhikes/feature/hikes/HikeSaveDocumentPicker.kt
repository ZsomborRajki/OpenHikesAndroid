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
import androidx.compose.runtime.rememberUpdatedState

@Composable
internal fun HikeSaveDocumentPicker(
    request: HikeSaveRequest?,
    claimLaunch: (String) -> Boolean,
    onResult: (String, String?) -> Unit,
    onLaunchFailed: (String) -> Unit
) {
    val pending = request ?: return
    val registry = checkNotNull(LocalActivityResultRegistryOwner.current).activityResultRegistry
    val latestResult by rememberUpdatedState(onResult)
    DisposableEffect(registry, pending.id) {
        val launcher = registry.registerHikeSave(
            request = pending,
            claimLaunch = claimLaunch,
            onResult = { id, uri -> latestResult(id, uri) },
            onLaunchFailed = onLaunchFailed
        )
        onDispose { launcher.unregister() }
    }
}

/**
 * Registers on every entry with the same key for the same request, including a request whose
 * result already awaits delivery. Each retry has its own key, even within the same format.
 */
internal fun ActivityResultRegistry.registerHikeSave(
    request: HikeSaveRequest,
    claimLaunch: (String) -> Boolean,
    onResult: (String, String?) -> Unit,
    onLaunchFailed: (String) -> Unit
): ActivityResultLauncher<String> {
    val launcher = register(
        "hike-save-${request.format.name}-${request.id}",
        ActivityResultContracts.CreateDocument(request.format.mimeType)
    ) { uri: Uri? -> onResult(request.id, uri?.toString()) }
    if (claimLaunch(request.id)) {
        try {
            launcher.launch(request.fileName)
        } catch (_: ActivityNotFoundException) {
            onLaunchFailed(request.id)
        } catch (_: SecurityException) {
            onLaunchFailed(request.id)
        }
    }
    return launcher
}
