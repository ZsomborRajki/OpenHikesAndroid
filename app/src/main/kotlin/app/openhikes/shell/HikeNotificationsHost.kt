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
 * Puts up Android's notification question when [HikeNotificationsViewModel] says so. Checked again
 * each time the app comes back to the front with a hike running, as it does when Android's dialog
 * closes and when the hiker returns from Android's settings.
 */
@Composable
internal fun HikeNotificationsHost(viewModel: HikeNotificationsViewModel) {
    val hikeRunning by viewModel.hikeRunning.collectAsStateWithLifecycle()
    val activity = LocalActivity.current ?: return
    val lifecycleOwner = LocalLifecycleOwner.current
    val question = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { answers ->
        // A question Android withdrew answers nothing at all, which is no refusal.
        if (answers[Manifest.permission.POST_NOTIFICATIONS] == false) viewModel.onDeclined()
    }
    LaunchedEffect(hikeRunning, activity, lifecycleOwner, viewModel) {
        if (!hikeRunning) return@LaunchedEffect
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val asks = viewModel.shouldAsk(
                allowed = ContextCompat.checkSelfPermission(
                    activity,
                    Manifest.permission.POST_NOTIFICATIONS
                ) == PackageManager.PERMISSION_GRANTED,
                refusedBefore = ActivityCompat.shouldShowRequestPermissionRationale(
                    activity,
                    Manifest.permission.POST_NOTIFICATIONS
                )
            )
            if (asks) question.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
        }
    }
}
