package app.openhikes.shell

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle

/**
 * Puts up Android's notification question when [HikeNotificationsViewModel] says so. Checked when a
 * hike starts or goes on, and each time the app comes back to the front, as it does when Android's
 * dialog closes and when the hiker returns from Android's settings.
 */
@Composable
internal fun HikeNotificationsHost(viewModel: HikeNotificationsViewModel) {
    val hikeRunning by viewModel.hikeRunning.collectAsStateWithLifecycle()
    val activity = LocalActivity.current ?: return
    val lifecycleOwner = LocalLifecycleOwner.current
    val question = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { answers ->
        when (answers[Manifest.permission.POST_NOTIFICATIONS]) {
            true -> Unit
            false -> viewModel.onDeclined()
            // Android answers nothing at all for a question it withdrew, which is no refusal.
            null -> viewModel.onWithdrawn()
        }
    }
    LaunchedEffect(hikeRunning, activity, lifecycleOwner, viewModel) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val permission = Manifest.permission.POST_NOTIFICATIONS
            if (ContextCompat.checkSelfPermission(activity, permission) == PackageManager.PERMISSION_GRANTED) {
                viewModel.onAllowed()
            } else if (
                viewModel.shouldAsk(ActivityCompat.shouldShowRequestPermissionRationale(activity, permission))
            ) {
                question.launch(arrayOf(permission))
            }
        }
    }
}
